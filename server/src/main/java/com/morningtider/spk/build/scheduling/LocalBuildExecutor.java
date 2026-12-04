package com.morningtider.spk.build.scheduling;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.LocalBuildFile;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;

/**
 * 用独立线程从本机平台队列执行构建，构建工具通过私有文件和标准输入交换数据。
 */
@Component
@ConditionalOnProperty(name = "platform.local-build.enabled",
    havingValue = "true")
public class LocalBuildExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(LocalBuildExecutor.class);
    private static final Set<String> BUILD_ENVIRONMENT = Set.of("PATH",
        "HOME",
        "LANG",
        "LC_ALL",
        "DOCKER_HOST",
        "DOCKER_CONFIG",
        "XDG_RUNTIME_DIR",
        "SSL_CERT_FILE",
        "SSL_CERT_DIR",
        "SPK_GIT_HTTPS_PROXY",
        "SPK_GIT_CA_FILE",
        "SPK_WORKER_DEPENDENCY_ROOT",
        "SPK_WORKER_MIRROR_DIRECTORY",
        "SPK_WORKER_MIN_FREE_BYTES");

    @Resource
    private BuildTaskService tasks;

    @Resource
    private ObjectMapper objectMapper;

    @Value("${platform.local-build.tools-directory}")
    private Path toolsDirectory;

    @Value("${platform.local-build.state-directory}")
    private Path stateDirectory;

    @Value("${platform.local-build.python}")
    private String python;

    private final ScheduledExecutorService executor =
        Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().name("spk-local-build").daemon().factory());

    private final ScheduledExecutorService heartbeatExecutor =
        Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
                .name("spk-local-build-heartbeat")
                .daemon()
                .factory());

    /** 启动后台构建轮询，与平台其他调度任务使用不同线程。 */
    @PostConstruct
    public void start() throws IOException {
        Files.createDirectories(stateDirectory);
        executor.scheduleWithFixedDelay(this::runOnce, 0, 15, TimeUnit.SECONDS);
    }

    /** 停止调度并唤醒正在等待本机构建的线程。 */
    @PreDestroy
    public void stop() {
        executor.shutdownNow();
        heartbeatExecutor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
        }
    }

    private void runOnce() {
        try {
            if (tasks.hasQueued()) {
                Path exchange = Files.createTempDirectory(stateDirectory.toAbsolutePath(),
                    "result-");
                try {
                    runAvailableBuild(exchange);
                } finally {
                    FileSystemUtils.deleteRecursively(exchange);
                }
            }
        } catch (InterruptedException interruption) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            LOG.warn("本机构建执行失败（{}）",
                failure instanceof BuildException build
                    ? build.getErrorCode()
                    : failure.getClass().getSimpleName());
        }
    }

    private void runAvailableBuild(Path exchange) throws Exception {
        ProcessBuilder command = new ProcessBuilder(python,
            toolsDirectory
                .toAbsolutePath()
                .resolve("build-worker.py")
                .toString(),
            "--local",
            exchange.toString());
        Map<String, String> environment = command.environment();
        environment.keySet().retainAll(BUILD_ENVIRONMENT);
        environment.put("TMPDIR", stateDirectory.toAbsolutePath().toString());
        command
            .redirectOutput(ProcessBuilder.Redirect.INHERIT)
            .redirectErrorStream(true);
        Process helper = command.start();
        try {
            Integer schema = readySchema(helper, exchange);
            if (schema == null) {
                LOG.warn("本机构建环境预检未完成，构建任务留在队列中");
                return;
            }
            boolean pipeline = schema == 2;
            BuildClaimDto claim = tasks.claim(pipeline,
                pipeline,
                pipeline ? schema : 1,
                pipeline,
                true,
                true,
                pipeline);
            if (claim != null) {
                runClaimedBuild(helper, exchange, claim);
            }
        } finally {
            try {
                // 无任务时用 EOF 让工具释放本地锁。
                helper.getOutputStream().close();
                if (helper.isAlive()) {
                    helper.waitFor(2, TimeUnit.SECONDS);
                }
            } finally {
                if (helper.isAlive()) {
                    terminate(helper);
                }
            }
        }
    }

    private Integer readySchema(Process helper, Path exchange)
        throws IOException, InterruptedException
    {
        Path ready = exchange.resolve("ready");
        for (int attempt = 0; attempt < 250; attempt++) {
            if (Files.isRegularFile(ready, LinkOption.NOFOLLOW_LINKS)) {
                return switch (Files.readString(ready)) {
                    case "2" -> 2;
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

    private void runClaimedBuild(Process helper,
        Path exchange,
        BuildClaimDto claim) throws Exception {
        String task = claim.task().id();
        String lease = claim.leaseId();
        ScheduledFuture<?> renewal = heartbeatExecutor.scheduleWithFixedDelay(() -> {
                try {
                    tasks.heartbeat(task, lease);
                } catch (BuildException failure) {
                    if (BuildErrorCode.BUILD_LEASE_LOST.getCode().equals(failure.getErrorCode())) {
                        terminate(helper);
                    }
                } catch (RuntimeException failure) {
                    LOG.warn("本机构建租约续期失败，任务 {}", task);
                }
            },
            25,
            25,
            TimeUnit.SECONDS);
        try {
            GitRepositoryAccessDto access;
            try {
                access = tasks.gitAccess(task, lease);
            } catch (RuntimeException failure) {
                fail(claim, "fetch-source");
                return;
            }
            try (OutputStream input = helper.getOutputStream()) {
                objectMapper.writeValue(input,
                    new LocalBuildInput(claim.task(),
                        claim.pipeline(),
                        claim.packageVersion(),
                        access));
            } catch (IOException failure) {
                fail(claim, "build-spk");
                return;
            }
            if (!helper.waitFor(19, TimeUnit.MINUTES)) {
                terminate(helper);
                fail(claim, "build-spk");
                return;
            }
            Path report = exchange.resolve("result.json");
            if (helper.exitValue() != 0 ||
                !Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)) {
                fail(claim, "build-spk");
                return;
            }
            LocalBuildResult result;
            MultipartFile log;
            MultipartFile artifact;
            try {
                result = objectMapper.readValue(report.toFile(),
                    LocalBuildResult.class);
                log = file(exchange.resolve("build.log"));
                artifact =
                    result.failureStage() == null
                        ? file(exchange.resolve("package.spk"))
                        : null;
            } catch (IOException failure) {
                fail(claim, "build-spk");
                return;
            }
            if (artifact == null && result.failureStage() == null) {
                fail(claim, "build-spk");
                return;
            }
            try {
                tasks.finish(task,
                    lease,
                    result.recipeSha256(),
                    result.failureStage(),
                    result.phaseTrace(),
                    result.actualImageId(),
                    result.actualImagePlatform(),
                    log,
                    artifact);
            } catch (ArtifactException rejection) {
                LOG.info("本机构建产物未入库，任务 {}，错误 {}",
                    task,
                    rejection.getErrorCode());
                tasks.finish(task,
                    lease,
                    null,
                    "upload-spk",
                    result.phaseTrace(),
                    result.actualImageId(),
                    result.actualImagePlatform(),
                    log,
                    null);
            }
        } finally {
            renewal.cancel(false);
            if (helper.isAlive()) {
                terminate(helper);
            }
        }
    }

    private void fail(BuildClaimDto claim, String stage) throws Exception {
        List<String> phases = "fetch-source".equals(stage)
            ? List.of("claimed:0", "fetch-source:0")
            : List.of("claimed:0", "fetch-source:0", "build-spk:0");
        tasks.finish(claim.task().id(),
            claim.leaseId(),
            null,
            stage,
            phases,
            null,
            null,
            null,
            null);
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

    private record LocalBuildInput(BuildTaskDto task,
        BuildPipelineDto pipeline,
        String packageVersion,
        GitRepositoryAccessDto access) {}

    private record LocalBuildResult(String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform) {}
}
