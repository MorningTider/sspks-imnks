package com.morningtider.spk.build.scheduling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.component.UpgradeDeclarations;
import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.build.component.BuildEnvironmentMonitor;
import com.morningtider.spk.build.component.WorkerRoutePolicy;
import com.morningtider.spk.build.dto.BuildCapacity;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Check;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.ProcessSample;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.Resources;
import com.morningtider.spk.build.dto.BuildEnvironmentDto.State;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildImageDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildReleaseAssetDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Content;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildScriptFileService;
import com.morningtider.spk.build.support.BuildUpgradeEnvironment;
import com.morningtider.spk.build.support.LocalBuildFile;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy.ExecutionBudget;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;

/**
 * 调用 Python 构建工具，处理预检、进程生命周期与私有交换目录。
 */
@Component
@ConditionalOnProperty(name = "platform.local-build.enabled",
    havingValue = "true")
public class PythonBuildExecutor implements BuildExecutor {

    private static final Set<String> BUILD_ENVIRONMENT = Set.of("PATH",
        "HOME",
        "LANG",
        "LC_ALL",
        "DOCKER_HOST",
        "DOCKER_CONFIG",
        "XDG_RUNTIME_DIR",
        "SSL_CERT_FILE",
        "SSL_CERT_DIR",
        "SPK_AUTO_VERIFY_CATALOG",
        "SPK_GIT_HTTPS_PROXY",
        "SPK_GIT_CA_FILE",
        "SPK_WORKER_TARGET_PLATFORM",
        "SPK_WORKER_HOST_ID",
        "SPK_TOOLCHAIN_PUBLIC_ENABLED",
        "SPK_TOOLCHAIN_HTTPS_PROXY",
        "SPK_APPROVED_PROXIES",
        "SPK_DEPENDENCY_REPOSITORIES",
        "SPK_DEPENDENCY_AUTH_DIRECTORY",
        "SPK_TOOLCHAIN_MIRRORS",
        "SPK_TOOLCHAIN_MIRROR_FALLBACKS",
        "SPK_NETWORK_CATALOG_DIR",
        "SPK_BUILD_IMAGE_REGISTRIES",
        "SPK_WORKER_DEPENDENCY_ROOT",
        "SPK_WORKER_RESOURCE_ROOT",
        "SPK_WORKER_DOWNLOAD_HOSTS",
        "SPK_BUILD_DEPENDENCY_ARCHIVES",
        "SPK_UPGRADE_DATA_ROOT",
        "SPK_BUILD_IMAGE_ARCHIVES",
        "SPK_WORKER_MIRROR_DIRECTORY",
        "SPK_BUILDKIT_IMAGE",
        "SPK_BUILDKIT_NETWORK",
        "SPK_BUILDKIT_PROXY",
        "SPK_BUILD_TIMEOUT_SECONDS",
        "SPK_BUILDKIT_CLIENT_MEMORY_GIB",
        "SPK_BUILDKIT_SNAPSHOTTER",
        "SPK_BUILDKIT_MEMORY_GIB",
        "SPK_BUILDKIT_CONFIG",
        "SPK_WORKER_MIN_FREE_BYTES",
        "SPK_WORKER_DOCKER_USAGE",
        "SPK_WORKER_MIN_AVAILABLE_MEMORY_BYTES");

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private BuildScriptFileService scriptFiles;

    @Resource
    private WorkerRoutePolicy workerRoutes;

    @Resource
    private UpgradeDeclarations bindingCatalog;

    @Resource
    private BuildEnvironmentMonitor environmentMonitor;

    @Value("${platform.local-build.tools-directory}")
    private Path toolsDirectory;

    @Value("${platform.local-build.state-directory}")
    private Path stateDirectory;

    @Value("${platform.local-build.python}")
    private String python;

    @Value("${spring.datasource.url}")
    private String datasource;

    @Value("${platform.storage}")
    private Path storage;

    @Value("${SPK_ACCEPTANCE_CONFIG:}")
    private String configDirectory;

    /**
     * 创建与构建工具共用的私有状态目录。
     *
     * @throws IOException 创建目录失败
     */
    @PostConstruct
    public void initialize() throws IOException {
        Files.createDirectories(stateDirectory);
    }

    static boolean hasMarker(Path path) throws IOException {
        return (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
            Files.size(path) == 1 &&
            "1".equals(Files.readString(path)));
    }

    @Override
    public Session prepare() throws IOException, InterruptedException {
        Path exchange;
        try {
            exchange = Files.createTempDirectory(stateDirectory.toAbsolutePath(),
                "result-");
        } catch (IOException failure) {
            recordEnvironment(null, State.WORKSPACE_UNAVAILABLE);
            throw failure;
        }
        Process helper = null;
        boolean ready = false;
        try {
            try {
                helper = startTool(exchange);
            } catch (IOException failure) {
                recordEnvironment(null, State.BUILD_TOOLS_UNAVAILABLE);
                throw failure;
            }
            Integer schema = readySchema(helper, exchange);
            recordEnvironment(exchange,
                schema == null ? State.NO_RESPONSE : State.READY);
            if (schema == null) {
                return null;
            }
            Path marker = exchange.resolve("managed-acceptance");
            String fingerprint =
                Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(marker) == 129
                    ? Files.readString(marker)
                    : null;
            if (!bindingCatalog.compatible(fingerprint)) {
                recordEnvironment(exchange, State.BUILD_TOOLS_UNAVAILABLE);
                return null;
            }
            Path sourceMarker = exchange.resolve("dependency-sources");
            String sourceCatalog =
                Files.isRegularFile(sourceMarker, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(sourceMarker) == 64
                    ? Files.readString(sourceMarker)
                    : null;
            boolean dependencyCatalog = hasMarker(exchange.resolve("dependency-catalog"));
            boolean dependencyCatalogV2 =
                dependencyCatalog &&
                hasMarker(exchange.resolve("dependency-catalog-v2"));
            boolean pythonWheels = hasMarker(exchange.resolve("python-wheels"));
            Path pnpm = exchange.resolve("buildkit-pnpm-revisions");
            String pnpmRevisions =
                Files.isRegularFile(pnpm, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(pnpm) <= WorkerRoutePolicy.MAX_PNPM_REVISION_BYTES
                    ? Files.readString(pnpm)
                    : "";
            Path limits = exchange.resolve("capacity.json");
            BuildCapacity capacity = Files.isRegularFile(limits,
                LinkOption.NOFOLLOW_LINKS)
                ? objectMapper.readValue(limits.toFile(), BuildCapacity.class)
                : BuildCapacity.LEGACY;
            ready = true;
            return new PythonBuildSession(helper,
                exchange,
                schema,
                capacity,
                objectMapper,
                scriptFiles,
                workerRoutes,
                sourceCatalog,
                pythonWheels,
                dependencyCatalog,
                dependencyCatalogV2,
                pnpmRevisions);
        } finally {
            if (!ready) {
                try {
                    if (helper != null) {
                        terminate(helper);
                    }
                } finally {
                    FileSystemUtils.deleteRecursively(exchange);
                }
            }
        }
    }

    private void recordEnvironment(Path exchange, State fallback) {
        if (exchange != null) {
            Path report = exchange.resolve("preflight.json");
            if (Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Check check = objectMapper.readValue(report.toFile(),
                        Check.class);
                    if (check != null && check.valid()) {
                        environmentMonitor.report("local",
                            check,
                            readProcessSample(exchange));
                        return;
                    }
                } catch (IOException ignored) {
                    // 已读取的 ready 标记仍可用于旧工具协议。
                }
            }
        }
        environmentMonitor.report("local",
            new Check(fallback, null, null, null, null));
    }

    private Process startTool(Path exchange) throws IOException {
        ProcessBuilder command = new ProcessBuilder(python,
            toolsDirectory
                .toAbsolutePath()
                .resolve("build-worker.py")
                .toString(),
            "--local",
            exchange.toString());
        Map<String, String> environment = command.environment();
        environment.keySet().retainAll(BUILD_ENVIRONMENT);
        BuildUpgradeEnvironment.configure(environment,
            storage,
            datasource,
            configDirectory);
        environment.put("TMPDIR", stateDirectory.toAbsolutePath().toString());
        command
            .redirectOutput(ProcessBuilder.Redirect.INHERIT)
            .redirectErrorStream(true);
        return command.start();
    }

    private Integer readySchema(Process helper, Path exchange)
        throws IOException, InterruptedException
    {
        Path ready = exchange.resolve("ready");
        for (int attempt = 0; attempt < 250; attempt++) {
            if (Files.isRegularFile(ready, LinkOption.NOFOLLOW_LINKS)) {
                return switch (Files.readString(ready)) {
                    case "2" -> 2;
                    case "3" -> 3;
                    case "4" -> 4;
                    case "5" -> 5;
                    case "6" -> 6;
                    case "7" -> 7;
                    case "8" -> 8;
                    case "9" -> 9;
                    case "10" -> 10;
                    case "11" -> 11;
                    case "12" -> 12;
                    case "13" -> 13;
                    case "14" -> 14;
                    case "15" -> 15;
                    case "16" -> 16;
                    case "17" -> 17;
                    case "18" -> 18;
                    case "19" -> BuildPipelineDto.SCRIPT_TOOLS;
                    case "20" -> BuildPipelineDto.BUILDKIT_TOOLS;
                    case "21" -> BuildPipelineDto.AUTO_VERIFY;
                    case "22" -> BuildPipelineDto.AUTO_VERIFY_BUILDKIT;
                    case "0" -> 0;
                    default -> throw new IOException("本机构建预检格式无效");
                };
            }
            if (helper.waitFor(100, TimeUnit.MILLISECONDS)) {
                break;
            }
        }
        return null;
    }

    /**
     * 将刚发布的采样原子移走，避免心跳反复使用旧读数。观测失败不打断续租。
     */
    private static String consumeSample(Path exchange, String name, int limit) {
        Path report = exchange.resolve(name + ".json");
        Path consumed = exchange.resolve("." + name + "-read");
        if (!Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            Files.move(report,
                consumed,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
            if (Files.isRegularFile(consumed, LinkOption.NOFOLLOW_LINKS) &&
                Files.size(consumed) <= limit) {
                return Files.readString(consumed);
            }
        } catch (IOException ignored) {
            return null;
        }
        return null;
    }

    static Resources readResources(Path exchange) {
        try {
            return Resources.parse(consumeSample(exchange, "resources", 2048));
        } catch (BuildException ignored) {
            return null;
        }
    }

    static ProcessSample readProcessSample(Path exchange) {
        return ProcessSample.parse(consumeSample(exchange, "process", 256));
    }

    private record PythonBuildSession(Process helper,
        Path exchange,
        int schemaVersion,
        BuildCapacity capacity,
        ObjectMapper objectMapper,
        BuildScriptFileService scriptFiles,
        WorkerRoutePolicy workerRoutes,
        String dependencySourcesSha256,
        boolean pythonWheels,
        boolean dependencyCatalog,
        boolean dependencyCatalogV2,
        String buildkitPnpmRevisions) implements Session {
        private ResourceFetchSettings checked(ResourceFetchSettings fetch) {
            return fetch == null || fetch.network() == null
                ? fetch
                : workerRoutes.checked(fetch);
        }

        @Override
        public Result execute(BuildClaimDto claim,
            GitRepositoryAccessDto access) throws InterruptedException {
            try {
                DependencySources sources = claim.dependencySources();
                if (sources != null &&
                    (!sources.catalog().equals(dependencySourcesSha256) ||
                        (sources.managedCatalog() != null &&
                            !dependencyCatalog))) {
                    throw new IOException("请同步平台与 Worker 依赖源目录");
                }
                if (claim.scriptFiles() != null &&
                    !claim.scriptFiles().inputs().isEmpty()) {
                    Path directory = Files.createDirectory(exchange.resolve("script-inputs"));
                    for (String name : claim.scriptFiles().inputs()) {
                        Content file = scriptFiles.input(claim.task().id(),
                            claim.leaseId(),
                            name);
                        Files.write(directory.resolve(name), file.bytes());
                    }
                }
                try (OutputStream input = helper.getOutputStream()) {
                    objectMapper.writeValue(input,
                        new LocalBuildInput(claim.task(),
                            claim.pipeline(),
                            claim.packageVersion(),
                            claim.packageIcon(),
                            claim.nativePackageRequired(),
                            access,
                            claim.script(),
                            claim.scriptFiles(),
                            claim.scriptValues(),
                            claim.sourceArchive(),
                            claim.applicationOnly(),
                            claim.applicationArchive(),
                            claim.releaseAssets(),
                            claim.gitFetchSettings(),
                            checked(claim.resourceFetchSettings()),
                            claim.executionBudget(),
                            claim.managedAcceptance(),
                            claim.dependencySources(),
                            claim.environmentPlan()));
                }
                if (!helper.waitFor(claim.executionBudget().buildSeconds() + 300L,
                        TimeUnit.SECONDS)) {
                    terminate(helper);
                    return null;
                }
                Path report = exchange.resolve("result.json");
                if (helper.exitValue() != 0 ||
                    !Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)) {
                    return null;
                }
                ToolReport result = objectMapper.readValue(report.toFile(),
                    ToolReport.class);
                MultipartFile log = file(exchange.resolve("build-stage-report.json"));
                if (log == null) {
                    log = file(exchange.resolve("build-stage-logs.json"));
                }
                if (log == null) {
                    log = file(exchange.resolve("build.log"));
                }
                MultipartFile artifact =
                    result.failureStage() == null
                        ? file(exchange.resolve(claim.script() == null
                                      ? claim.applicationOnly()
                                          ? "application.tar.gz"
                                          : "package.spk"
                                      : "script-output.bin"))
                        : null;
                MultipartFile archive = file(exchange.resolve("build-output.log.gz"));
                if (artifact == null &&
                    result.failureStage() == null &&
                    !result.cancelled() &&
                    !result.scriptSucceeded()) {
                    return null;
                }
                return new Result(result.recipeSha256(),
                    result.failureStage(),
                    result.phaseTrace(),
                    result.actualImageId(),
                    result.actualImagePlatform(),
                    log,
                    archive,
                    artifact,
                    result.scriptSucceeded(),
                    file(exchange.resolve("script-values-output.json")));
            } catch (IOException failure) {
                return null;
            }
        }

        @Override
        public boolean scriptTasks() {
            return Files.isRegularFile(exchange.resolve("script-tasks"),
                LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public boolean scriptFileTransfers() {
            return Files.isRegularFile(exchange.resolve("script-file-transfers"),
                LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public boolean scriptValueTransfers() {
            return Files.isRegularFile(exchange.resolve("script-value-transfers"),
                LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public boolean offlineImages() {
            return Files.isRegularFile(exchange.resolve("offline-images"),
                LinkOption.NOFOLLOW_LINKS);
        }

        @Override
        public Resources currentResources() {
            return readResources(exchange);
        }

        @Override
        public ProcessSample currentProcessSample() {
            return readProcessSample(exchange);
        }

        @Override
        public String currentPhase() {
            Path report = exchange.resolve("progress");
            try {
                if (Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS) &&
                    Files.size(report) <= 24) {
                    return Files.readString(report);
                }
            } catch (IOException ignored) {
                return null;
            }
            return null;
        }

        @Override
        public BuildImageDto.Outcome prepareImage(BuildImageDto.Claim image) throws InterruptedException {
            try {
                try (OutputStream input = helper.getOutputStream()) {
                    objectMapper.writeValue(input,
                        new ImageInput(image.image(),
                            checked(image.resourceFetchSettings())));
                }
                if (helper.waitFor(5, TimeUnit.MINUTES) &&
                    helper.exitValue() == 0) {
                    return objectMapper.readValue(exchange.resolve("image-result.json").toFile(),
                        BuildImageDto.Outcome.class);
                }
            } catch (IOException failure) {
                return new BuildImageDto.Outcome(null, "WORKER_ERROR");
            }
            return new BuildImageDto.Outcome(null, "WORKER_ERROR");
        }

        @Override
        public void cancel() {
            helper.destroy();
        }

        @Override
        public void close() throws IOException, InterruptedException {
            try {
                // 无任务时用 EOF 让工具释放本地锁。
                helper.getOutputStream().close();
                if (helper.isAlive()) {
                    helper.waitFor(2, TimeUnit.SECONDS);
                }
            } finally {
                try {
                    if (helper.isAlive()) {
                        terminate(helper);
                    }
                } finally {
                    FileSystemUtils.deleteRecursively(exchange);
                }
            }
        }
    }

    private static MultipartFile file(Path path) throws IOException {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            ? new LocalBuildFile(path, Files.size(path))
            : null;
    }

    private static void terminate(Process helper) {
        List<ProcessHandle> children = helper.descendants().toList();
        children.reversed().forEach(ProcessHandle::destroy);
        helper.destroy();
        try {
            helper.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
        } finally {
            children
                .reversed()
                .stream()
                .filter(ProcessHandle::isAlive)
                .forEach(ProcessHandle::destroyForcibly);
            if (helper.isAlive()) {
                helper.destroyForcibly();
            }
        }
    }

    private record ImageInput(String prepareImage,
        ResourceFetchSettings resourceFetchSettings) {}

    private record LocalBuildInput(BuildTaskDto task,
        BuildPipelineDto pipeline,
        String packageVersion,
        String packageIcon,
        boolean nativePackageRequired,
        GitRepositoryAccessDto access,
        BuildScriptDto script,
        BuildScriptFilesDto scriptFiles,
        BuildScriptValuesDto scriptValues,
        String sourceArchive,
        boolean applicationOnly,
        String applicationArchive,
        List<BuildReleaseAssetDto> releaseAssets,
        GitFetchSettings gitFetchSettings,
        ResourceFetchSettings resourceFetchSettings,
        ExecutionBudget executionBudget,
        ManagedAcceptance managedAcceptance,
        DependencySources dependencySources,
        BuildEnvironmentPlan environmentPlan) {}

    private record ToolReport(String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        boolean cancelled,
        boolean scriptSucceeded) {}
}
