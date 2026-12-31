package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.toolchain.LanguageRules;
import com.morningtider.spk.build.toolchain.ToolRequirement;
import com.morningtider.spk.build.toolchain.ToolVersions;
import com.morningtider.spk.build.toolchain.ToolchainDefinitions;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.OnboardingMatch;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisReportDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.entity.UpstreamAnalysisReportDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamAnalysisReportMapper;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowNodeTemplateService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * 按已检测的提交生成静态分析报告。
 */
@Service
@Slf4j
public class UpstreamAnalysisServiceImpl implements UpstreamAnalysisService {

    private static final Pattern PYTHON_REQUIREMENT = Pattern.compile("^([a-zA-Z0-9][a-zA-Z0-9._-]{0,127})(?=\\s*(?:\\[|[<>=!~;@#]|$))");
    private static final int MAX_BUILD_LOCATIONS = 24;
    private static final List<String> NODE_BUILD_SCRIPTS = List.of("compile",
        "build:prod",
        "build:production",
        "build:release",
        "build:dist",
        "build:web",
        "build:client",
        "build:server",
        "build:lib",
        "build:esm",
        "build:cjs");

    @Resource
    private LanguageRules languageRules;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private UpstreamProjectMapper projectMapper;

    @Resource
    private GitCredentialService gitCredentials;

    @Resource
    private UpstreamWorkflowNodeTemplateService nodeTemplates;

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private UpstreamAnalysisReportMapper reports;

    @Override
    public UpstreamAnalysisDto analyze(String projectId, String commitSha) {
        UpstreamCheckDto observed = currentCandidate(projectId, commitSha);
        long attemptedAt = Instant.now().toEpochMilli();
        UpstreamAnalysisDto result;
        try {
            result = inspect(projectId, observed, Map.of());
        } catch (UpstreamException failure) {
            if (!UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED.getCode().equals(failure.getErrorCode())) {
                log.warn("上游分析失败，项目 {}，提交 {}，错误码 {}",
                    projectId,
                    commitSha,
                    failure.getErrorCode());
                try {
                    reports.save(new UpstreamAnalysisReportDo(projectId,
                            observed.repository(),
                            commitSha,
                            observed.credentialId(),
                            null,
                            null,
                            attemptedAt,
                            failure.getErrorCode(),
                            failure.getMessage()));
                } catch (DataAccessException storage) {
                    failure.addSuppressed(storage);
                    log.warn("仓库分析失败摘要未写入，项目 {}", projectId);
                }
            }
            throw failure;
        }
        try {
            reports.save(new UpstreamAnalysisReportDo(projectId,
                    observed.repository(),
                    commitSha,
                    observed.credentialId(),
                    objectMapper.writeValueAsString(result),
                    Instant.now().toString(),
                    attemptedAt,
                    null,
                    null));
        } catch (JsonProcessingException | DataAccessException storage) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ANALYSIS_STORAGE,
                storage);
        }
        return result;
    }

    @Override
    public UpstreamAnalysisReportDto latest(String projectId,
        String commitSha) {
        UpstreamCheckDto observed = currentCandidate(projectId, commitSha);
        try {
            UpstreamAnalysisReportDo report = reports.find(projectId);
            if (report == null ||
                !commitSha.equals(report.commitSha()) ||
                !observed.repository().equals(report.repository()) ||
                !Objects.equals(observed.credentialId(), report.credentialId())) {
                return null;
            }
            UpstreamAnalysisDto details =
                report.reportJson() == null
                    ? null
                    : objectMapper.readValue(report.reportJson(),
                          UpstreamAnalysisDto.class);
            return new UpstreamAnalysisReportDto(details,
                report.analyzedAt(),
                report.attemptedAt(),
                report.errorCode(),
                report.errorMessage());
        } catch (JsonProcessingException | DataAccessException storage) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ANALYSIS_STORAGE,
                storage);
        }
    }

    private UpstreamCheckDto currentCandidate(String projectId,
        String commitSha) {
        UpstreamCheckDto observed = projects.latestCheck(projectId);
        if (observed == null ||
            commitSha == null ||
            !commitSha.equals(observed.candidate().commitSha())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        return observed;
    }

    @Override
    public UpstreamAnalysisDto preview(String projectId,
        String commitSha,
        List<String> parameters) {
        return inspect(projectId,
            currentCandidate(projectId, commitSha),
            ComposeInputs.parameters(parameters));
    }

    private UpstreamAnalysisDto inspect(String projectId,
        UpstreamCheckDto observed,
        Map<String, String> parameters) {
        String commitSha = observed.candidate().commitSha();
        HttpsGitVersionLookup.BuildFiles files = git.buildFiles(observed.repository(),
            commitSha,
            observed.credentialId() == null
                ? null
                : gitCredentials.resolve(observed.credentialId(),
                      observed.repository()));
        UpstreamCheckDto current = projects.latestCheck(projectId);
        if (current == null ||
            !observed.candidate().equals(current.candidate()) ||
            !observed.repository().equals(current.repository()) ||
            !Objects.equals(observed.credentialId(), current.credentialId())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        List<String> evidence = files.names();
        List<UpstreamAnalysisDto.BuildLocation> buildLocations = buildLocations(files);
        List<String> templates = buildLocations
            .stream()
            .filter(location -> ".".equals(location.workDirectory()))
            .findFirst()
            .map(UpstreamAnalysisDto.BuildLocation::templates)
            .orElse(List.of());
        List<String> containerBuildFiles = Stream.concat(evidence.stream(),
            files.nestedNames().stream())
            .filter(name ->
                    name.equals("Containerfile") ||
                    name.equals("Dockerfile") ||
                    name.endsWith("/Dockerfile") ||
                    name.endsWith("/Containerfile"))
            .distinct()
            .toList();
        List<String> composeFiles = Stream.concat(evidence.stream(),
            files.nestedNames().stream())
            .filter(name ->
                HttpsGitVersionLookup.COMPOSE_FILES.contains(name.substring(name.lastIndexOf('/') + 1)))
            .distinct()
            .toList();
        List<String> unknowns = new ArrayList<>();
        boolean containersAllowed = "CONTAINER_ALLOWED".equals(projectMapper.deploymentPolicy(projectId));
        List<UpstreamAnalysisDto.Container> containers =
            ContainerAnalysis.inspect(files.manifests(),
                containerBuildFiles,
                composeFiles,
                unknowns,
                parameters);
        boolean incompleteScan =
            !unknowns.isEmpty() ||
            files.nestedScanTruncated() ||
            buildLocations.size() > MAX_BUILD_LOCATIONS;
        for (UpstreamAnalysisDto.BuildLocation location : buildLocations) {
            for (String tool : ToolVersions.conflicts(location.tools())) {
                String declarations = String.join("、",
                    location
                        .tools()
                        .stream()
                        .filter(item -> item.tool().equals(tool))
                        .map(item -> item.evidence() + " " + item.constraint())
                        .toList());
                unknowns.add(location.workDirectory() +
                        " · " +
                        tool +
                        " 版本要求冲突（" +
                        declarations +
                        "）");
            }
        }
        if (!composeFiles.isEmpty() && !containersAllowed) unknowns.add("当前项目要求原生运行，Compose 只提供分析线索。");
        List<OnboardingMatch> matches =
            incompleteScan || files.regularPaths().isEmpty()
                ? List.of()
                : nodeTemplates.onboardingMatches(files.regularPaths());
        if (matches.isEmpty() &&
            composeFiles.isEmpty() &&
            buildLocations.stream().noneMatch(l -> !l.templates().isEmpty())) {
            unknowns.add("未识别到可直接匹配的构建模板，请核对项目工作目录和打包方式。");
        }
        if (files.nestedScanTruncated() ||
            buildLocations.size() > MAX_BUILD_LOCATIONS) {
            unknowns.add("仓库文件或可用构建目录达到分析上限，请人工核对其余目录。");
        }
        if (files.gitlinkCount() > 0) {
            unknowns.add("已扫描的目录中发现 " +
                    files.gitlinkCount() +
                    " 个 Git 子模块。平台不会自动拉取子模块。若构建依赖这些源码，请按主仓库锁定的提交补充依赖归档，并确认解压路径。");
        }
        if (evidence.contains("package.json") &&
            !templates.contains("npm") &&
            !templates.contains("pnpm") &&
            !templates.contains("yarn")) {
            unknowns.add("未找到 npm、pnpm 或 Yarn 锁文件，请确认包管理器和离线依赖。");
        }
        if (buildLocations.size() > 1 ||
            buildLocations
                .stream()
                .anyMatch(location -> location.templates().size() > 1)) {
            unknowns.add("发现多个构建入口，请核对建议采用的工作目录和执行器。");
        }
        if (templates.contains("pip")) unknowns.add("仅有依赖清单，需要配置应用入口和产物路径，并提供离线依赖。");
        if (templates.contains("buildkit")) unknowns.add("请确认 Dockerfile 的导出阶段和输出目录，并选择已授权的隔离 BuildKit 环境。");
        if (templates.contains("cargo") && !evidence.contains("Cargo.lock")) unknowns.add("缺少 Cargo.lock，无法按固定依赖离线构建。");
        if (templates.contains("go") &&
            !evidence.contains("go.sum") &&
            needsGoChecksum(files.manifests().get("go.mod"))) unknowns.add("未发现 go.sum，请确认是否需要第三方依赖。");
        if (!composeFiles.isEmpty()) {
            unknowns.add("若选择容器部署，请核对 Container Manager 依赖、固定镜像及持久卷。");
        }
        unknowns.add("人工确认固定构建镜像、构建命令和产物路径。");
        unknowns.add("人工确认 DSM 运行时、启停入口、持久化目录和再分发权限。");
        return new UpstreamAnalysisDto(commitSha,
            evidence,
            templates,
            buildLocations.stream().limit(MAX_BUILD_LOCATIONS).toList(),
            !containerBuildFiles.isEmpty() || !composeFiles.isEmpty(),
            containerBuildFiles,
            composeFiles,
            containersAllowed,
            containers,
            evidence.contains(".spk/build.sh"),
            nodeDependencies(files.manifests().get("package.json")),
            mavenDependencies(files.manifests().get("pom.xml")),
            pythonDependencies(files.manifests(), "", evidence, templates),
            unknowns,
            incompleteScan,
            files.gitlinkCount(),
            matches);
    }

    List<UpstreamAnalysisDto.BuildLocation> buildLocations(HttpsGitVersionLookup.BuildFiles files) {
        Map<String, List<String>> byDirectory = new LinkedHashMap<>();
        byDirectory.put(".", new ArrayList<>(files.names()));
        for (String name : files.nestedNames()) {
            int separator = name.lastIndexOf('/');
            byDirectory
                .computeIfAbsent(name.substring(0, separator), ignored ->
                    new ArrayList<>())
                .add(name.substring(separator + 1));
        }
        Map<String, LanguageRules.Rule> preferences =
            languageRules == null ? Map.of() : languageRules.current();
        if (!preferences.isEmpty()) {
            List<String> patterns = preferences
                .values()
                .stream()
                .filter(LanguageRules.Rule::enabled)
                .flatMap(rule -> rule.markers().stream())
                .flatMap(List::stream)
                .distinct()
                .toList();
            for (String path : new TreeSet<>(files.regularPaths())) {
                int slash = path.lastIndexOf('/');
                String file = path.substring(slash + 1);
                if (!patterns
                        .stream()
                        .anyMatch(marker ->
                                marker.equals(file) ||
                                (marker.startsWith("*.") &&
                                    file.endsWith(marker.substring(1))))) continue;
                String directory = slash < 0 ? "." : path.substring(0, slash);
                if (slash >= 0 &&
                    !directory.matches("[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+){0,7}")) continue;
                List<String> names = byDirectory.computeIfAbsent(directory,
                    ignored -> new ArrayList<>());
                if (!names.contains(file)) names.add(file);
            }
        }
        List<UpstreamAnalysisDto.BuildLocation> locations = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byDirectory.entrySet()) {
            List<String> candidates = templates(entry.getValue(), preferences);
            LanguageRules.Rule npmRule = preferences.get("npm");
            boolean defaultNpm =
                npmRule == null ||
                (npmRule.enabled() && npmRule.markers().isEmpty());
            if (!candidates.isEmpty() ||
                entry.getValue().contains("package.json")) {
                locations.add(describe(entry.getKey(),
                        candidates,
                        entry.getValue(),
                        files.manifests(),
                        defaultNpm));
            }
            if (locations.size() > MAX_BUILD_LOCATIONS) {
                break;
            }
        }
        return locations.size() > MAX_BUILD_LOCATIONS
            ? locations
            : NativeSourcePlans.plan(locations, files, objectMapper);
    }

    private UpstreamAnalysisDto.BuildLocation describe(String folder,
        List<String> templates,
        List<String> files,
        Map<String, String> manifests,
        boolean defaultNpm) {
        String packageMode = null;
        String prefix = ".".equals(folder) ? "" : folder + "/";
        TreeSet<String> dependencies = new TreeSet<>(nodeDependencies(manifests.get(prefix + "package.json")));
        dependencies.addAll(mavenDependencies(manifests.get(prefix + "pom.xml")));
        dependencies.addAll(pythonDependencies(manifests, prefix, files, templates));
        TreeSet<String> entries = new TreeSet<>();
        TreeSet<String> outputs = new TreeSet<>();
        List<String> checks = new ArrayList<>();
        if (files
                .stream()
                .filter(name -> name.endsWith(".csproj"))
                .count() > 1) checks.add("同一目录有多个 .NET 项目，请指定构建目标");
        if (files.contains("package.json")) {
            boolean unlocked = files
                .stream()
                .noneMatch(List.of("pnpm-lock.yaml",
                        "package-lock.json",
                        "npm-shrinkwrap.json",
                        "yarn.lock")::contains);
            try {
                JsonNode node = readPackage(manifests.getOrDefault(prefix + "package.json", ""));
                if (node == null || !node.isObject()) checks.add("无法读取 package.json");
                else {
                    String manager = ToolDeclarations.packageManager(node);
                    if (unlocked &&
                        defaultNpm &&
                        !templates.contains("npm") &&
                        runtimePackage(node, files)) templates.add("npm");
                    if (unlocked && !templates.contains("npm")) checks.add("缺少当前目录的锁文件，请检查工作区根目录");
                    if (!manager.isEmpty()) {
                        templates.removeIf(template ->
                                ToolDeclarations.NODE_MANAGERS.contains(template) && !template.equals(manager));
                        if (!templates.contains(manager)) checks.add("packageManager 与当前目录锁文件不匹配");
                    } else if (node.has("packageManager")) {
                        checks.add("无法识别 packageManager，请核对包管理器和版本");
                    } else if (templates
                            .stream()
                            .filter(ToolDeclarations.NODE_MANAGERS::contains)
                            .count() > 1) {
                        checks.add("发现多种包管理器的锁文件，请用 packageManager 指定所用工具或移除旧锁文件");
                    }
                    if (node.path("scripts").path("start").isTextual()) entries.add("scripts.start");
                    addPath(entries, node.path("main").asText(""));
                    addPath(outputs,
                        node.path("directories").path("lib").asText(""));
                    if (node.path("files").isArray()) for (JsonNode file : node.path("files"))
                        addPath(outputs, file.asText(""));
                    // 单入口、单产物且可直接运行的旧 build 步骤保留 dist，避免重锁改动已审批的交付目录。
                    if (entries.size() > 1 ||
                        outputs.size() > 1 ||
                        !presentScript(node.path("scripts").path("build")) ||
                        NativeSourcePlans.standaloneNodeEntry(node) == null) {
                        packageMode = nodeMode(node, files, templates);
                    }
                    if (packageMode == null) checkBuildScript(node.path("scripts"),
                        checks);
                }
            } catch (JsonProcessingException error) {
                checks.add("package.json 格式错误");
            }
        }
        if (files.contains("pyproject.toml")) {
            TomlParseResult parsed = Toml.parse(manifests.getOrDefault(prefix + "pyproject.toml", ""));
            if (parsed.get("project.scripts") instanceof TomlTable scripts) scripts.keySet().forEach(key -> addPath(entries, key));
            if (parsed.hasErrors()) checks.add("pyproject.toml 格式错误");
        }
        if (files.contains("Cargo.toml")) {
            TomlParseResult cargo = Toml.parse(manifests.getOrDefault(prefix + "Cargo.toml", ""));
            if (cargo.get("dependencies") instanceof TomlTable deps) deps.keySet().forEach(key -> addPath(dependencies, key));
            if (cargo.get("bin") instanceof TomlArray bins) for (int i = 0;
                i < bins.size();
                i++) {
                if (bins.get(i) instanceof TomlTable table &&
                    table.get("name") instanceof String name &&
                    name.matches("[A-Za-z0-9_-]{1,80}")) addPath(outputs, "target/release/" + name);
            }
            if (!files.contains("Cargo.lock")) checks.add("缺少 Cargo.lock");
            if (cargo.hasErrors()) checks.add("Cargo.toml 格式错误");
            if (cargo.contains("workspace")) checks.add("Cargo 工作区需要确认目标程序");
        }
        if (files.contains("CMakeLists.txt")) {
            installedExecutable(manifests.getOrDefault(prefix + "CMakeLists.txt", "")).ifPresent(outputs::add);
        }
        if (files.contains("go.mod")) {
            if (goMain(manifests.get(prefix + "main.go"))) entries.add("func main()");
            manifests
                .getOrDefault(prefix + "go.mod", "")
                .lines()
                .map(String::strip)
                .map(line -> line.replaceFirst("^require\\s+", ""))
                .filter(line -> line.matches("[A-Za-z0-9._/-]+\\s+v[0-9].*"))
                .map(line -> line.split("\\s+")[0])
                .forEach(name -> addPath(dependencies, name));
            if (!files.contains("go.sum") &&
                needsGoChecksum(manifests.get(prefix + "go.mod"))) checks.add("缺少 go.sum，请核对外部依赖");
        }
        for (String name : List.of("Dockerfile", "Containerfile")) {
            if (!files.contains(name)) continue;
            if (!manifests.containsKey(prefix + name)) checks.add("未读取 " + name + "，请核对文件大小和扫描上限");
            manifests
                .getOrDefault(prefix + name, "")
                .lines()
                .map(String::strip)
                .filter(line ->
                    line.matches("(?i)FROM\\s+[^ ]+\\s+AS\\s+[A-Za-z0-9_-]{1,64}"))
                .forEach(line ->
                    entries.add("stage/" + line.substring(line.lastIndexOf(' ') + 1)));
        }
        if (templates.equals(List.of("composer"))) {
            try {
                JsonNode project = readPackage(manifests.getOrDefault(prefix + "composer.json", ""));
                TreeSet<String> paths = new TreeSet<>();
                if (project != null &&
                    outputs.isEmpty() &&
                    composerPaths(project, paths)) {
                    packageMode = "PHP_LIBRARY";
                    outputs.addAll(paths);
                } else checks.add("请确认 Composer 应用源码及运行资源目录");
            } catch (JsonProcessingException malformed) {
                checks.add("composer.json 格式错误");
            }
        }
        if (packageMode == null && (entries.size() > 1 || outputs.size() > 1)) checks.add("有多个入口或输出，请核对选择");
        List<ToolRequirement> tools = ToolDeclarations.inspect(objectMapper,
            folder,
            templates,
            files,
            manifests,
            checks);
        return new UpstreamAnalysisDto.BuildLocation(folder,
            templates,
            dependencies.stream().limit(64).toList(),
            entries.stream().limit(12).toList(),
            outputs.stream().limit(12).toList(),
            checks,
            tools,
            null,
            packageMode);
    }

    private static boolean runtimePackage(JsonNode node, List<String> files) {
        if (files
                .stream()
                .anyMatch(List.of("pnpm-workspace.yaml",
                        "pnpm-lock.yaml",
                        "yarn.lock",
                        "bun.lock",
                        "bun.lockb")::contains) ||
            !node.path("files").isArray() ||
            node.path("files").isEmpty() ||
            !node.path("name").isTextual() ||
            !node
                .path("version")
                .asText()
                .matches("[0-9]+[.][0-9]+[.][0-9]+") ||
            (node.has("packageManager") &&
                !"npm".equals(ToolDeclarations.packageManager(node)))) return false;
        for (String key : List.of("workspaces",
            "overrides",
            "peerDependencies",
            "optionalDependencies",
            "bundledDependencies",
            "bundleDependencies",
            "cpu",
            "os",
            "libc"))
            if (node.has(key)) return false;
        for (String name : List.of("build",
            "compile",
            "prepare",
            "prepack",
            "install",
            "preinstall",
            "postinstall",
            "sspks:package"))
            if (node.path("scripts").has(name)) return false;
        for (JsonNode path : node.path("files"))
            if (!path.isTextual() ||
                !path.asText().matches("[A-Za-z0-9_][A-Za-z0-9_./-]{0,159}") ||
                path.asText().contains("..") ||
                path.asText().contains("//")) return false;
        return true;
    }

    /** 运行包、应用和库只选取公开声明的常规入口。脚本文本不进入步骤。 */
    private static String nodeMode(JsonNode node,
        List<String> files,
        List<String> templates) {
        if (templates
                .stream()
                .filter(ToolDeclarations.NODE_MANAGERS::contains)
                .count() != 1) return null;
        if (templates.contains("npm") && runtimePackage(node, files)) return "NODE_PACKAGE";
        if (!templates.contains("npm") && !templates.contains("pnpm")) return null;
        JsonNode scripts = node.path("scripts");
        boolean build = presentScript(scripts.path("build"));
        if (scripts.has("sspks:app") || node.has("workspaces")) return null;
        String start = scripts.path("start").asText("");
        if (build != presentScript(scripts.path("compile")) &&
            start.matches("node (?:[.]/)?(?:(?:build|dist)/[a-zA-Z0-9_/-]+[.][cm]?js|--run [a-zA-Z0-9:_-]+)") &&
            (start.contains("--run ")
                ? scripts
                      .path(start.substring("node --run ".length()))
                      .asText("")
                      .matches("node (?:--import=[a-zA-Z0-9_-]+ )?(?:[.]/)?[a-zA-Z0-9_/-]+[.][cm]?js")
                : node.path("files").isArray())) return "NODE_APP";
        if (build &&
            node
                .path("main")
                .asText("")
                .matches("(?:[.]/)?lib/[a-zA-Z0-9_./-]+[.][cm]?js") &&
            node.path("files").isArray()) {
            for (JsonNode entry : node.path("files"))
                if (entry.asText().matches("lib/?")) return "NODE_LIBRARY";
        }
        return null;
    }

    /** 仅识别明确声明的库目录或单文件类，拒绝整仓拷贝。 */
    private static boolean composerPaths(JsonNode manifest,
        TreeSet<String> outputs) {
        JsonNode autoload = manifest.path("autoload");
        if (!manifest.path("type").asText("library").equals("library") ||
            !autoload.isObject() ||
            autoload.size() != 1) return false;
        JsonNode psr = autoload.has("psr-4")
            ? autoload.path("psr-4")
            : autoload.path("psr-0");
        if (!psr.isObject() || psr.isEmpty() || psr.size() > 12) return false;
        for (String name : psr
            .properties()
            .stream()
            .map(Map.Entry::getKey)
            .toList()) {
            if (!psr.get(name).isTextual()) return false;
            String path = psr.get(name).textValue().replaceFirst("/$", "");
            if (path.isEmpty() &&
                autoload.has("psr-0") &&
                name.matches("[a-zA-Z][a-zA-Z0-9]{0,90}")) path = name + ".php";
            if (!path.matches("[a-zA-Z0-9_][a-zA-Z0-9_-]{0,90}([.]php)?") ||
                List.of("vendor", "app").contains(path)) return false;
            outputs.add(path);
        }
        return true;
    }

    // 只推断常规、无条件的独立入口。遇到多行注释或原始字符串时不猜测其内外边界。
    static boolean goMain(String source) {
        if (source == null) return false;
        boolean mainPackage = false;
        for (String value : source.lines().toList()) {
            String line = value.strip();
            if (line.startsWith("//go:build") || line.startsWith("// +build")) return false;
            if (line.isEmpty() || line.startsWith("//")) continue;
            if (line.contains("/*") || line.contains("`")) return false;
            if (!mainPackage) {
                if (!line.matches("package\\s+main\\s*(?://.*)?")) return false;
                mainPackage = true;
            } else if (line.matches("func\\s+main\\s*\\(\\s*\\)\\s*\\{.*")) return true;
        }
        return false;
    }

    // 只识别唯一且显式安装的可执行文件，含条件、变量目标和子目录的构建交给用户确认。
    private static Optional<String> installedExecutable(String source) {
        String name = null;
        String path = null;
        Pattern command = Pattern.compile("(?i)add_executable\\s*\\(\\s*([a-z0-9_][a-z0-9_-]{0,79})\\s+[a-z0-9_./ +_-]+\\)");
        Pattern install = Pattern.compile("(?i)install\\s*\\(\\s*TARGETS\\s+([a-z0-9_][a-z0-9_-]{0,79})\\s+(?:RUNTIME\\s+)?DESTINATION\\s+(bin|sbin)\\s*\\)");
        if (source.contains("#[") || source.contains("[[")) return Optional.empty();
        for (String raw : source.lines().toList()) {
            String line = raw.split("#", 2)[0].strip();
            if (line.isEmpty()) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.matches("(?:add_subdirectory|include|if|foreach|macro|function)\\s*\\(.*") ||
                lower.contains("output_name") ||
                lower.contains("executable_suffix")) return Optional.empty();
            if (lower.startsWith("add_executable")) {
                Matcher match = command.matcher(line);
                if (name != null || !match.matches()) return Optional.empty();
                name = match.group(1);
            }
            if (lower.startsWith("install")) {
                Matcher match = install.matcher(line);
                if (path != null ||
                    !match.matches() ||
                    !match.group(1).equals(name)) return Optional.empty();
                path = "dist/" + match.group(2) + "/" + name;
            }
        }
        return Optional.ofNullable(path);
    }

    private static boolean needsGoChecksum(String module) {
        return (module == null ||
            module.isBlank() ||
            module
                .lines()
                .map(String::stripLeading)
                .anyMatch(line -> line.matches("(?:require|replace)\\s.*")));
    }

    private static void addPath(TreeSet<String> values, String path) {
        if (path.matches("[A-Za-z0-9_@][A-Za-z0-9_@./-]{0,159}") &&
            !path.contains("..") &&
            !path.contains("//")) values.add(path);
    }

    static List<String> templates(List<String> files) {
        return templates(files, Map.of());
    }

    private static List<String> templates(List<String> files,
        Map<String, LanguageRules.Rule> preferences) {
        List<String> templates = new ArrayList<>();
        ToolchainDefinitions.BUILTINS.forEach((name, definition) -> {
            LanguageRules.Rule rule = preferences.get(name);
            if (rule != null && !rule.enabled()) return;
            List<List<String>> markers =
                rule != null && !rule.markers().isEmpty()
                    ? rule.markers()
                    : definition.markers();
            if (ToolchainDefinitions.matches(files, markers)) templates.add(name);
        });
        if (templates.contains("python")) templates.remove("pip");
        if (files.contains("Dockerfile") || files.contains("Containerfile")) templates.add("buildkit");
        preferences.forEach((name, rule) -> {
            if (rule.enabled() &&
                ToolchainDefinitions.managed(name) &&
                ToolchainDefinitions.matches(files, rule.markers())) templates.add(name);
        });
        return templates;
    }

    /** 只提示常见脚本名称，保留待确认状态，不把命令或自定义名称带入配方。 */
    private static void checkBuildScript(JsonNode scripts,
        List<String> checks) {
        if (presentScript(scripts.path("build"))) return;
        List<String> candidates = NODE_BUILD_SCRIPTS.stream()
            .filter(name -> presentScript(scripts.path(name)))
            .limit(4)
            .toList();
        checks.add(candidates.isEmpty()
                ? "缺少 build 脚本"
                : "缺少 build 脚本。候选脚本 " +
                      String.join("、", candidates) +
                      "。请核对脚本内容和产物路径后在构建步骤中手动指定。");
    }

    private static boolean presentScript(JsonNode command) {
        return command.isTextual() && !command.textValue().isBlank();
    }

    private JsonNode readPackage(String manifest) throws JsonProcessingException {
        return objectMapper.readTree(manifest.startsWith("\uFEFF") ? manifest.substring(1) : manifest);
    }

    private List<String> nodeDependencies(String manifest) {
        if (manifest == null) {
            return List.of();
        }
        try {
            JsonNode root = readPackage(manifest);
            if (root == null) {
                return List.of();
            }
            TreeSet<String> dependencies = new TreeSet<>();
            for (String section : List.of("dependencies",
                "optionalDependencies",
                "peerDependencies")) {
                root.path(section)
                    .fieldNames()
                    .forEachRemaining(name -> {
                        if (name.matches("(?:@[a-z0-9._-]+/)?[a-z0-9][a-z0-9._-]{0,150}") &&
                            name.length() <= 160) {
                            dependencies.add(name);
                        }
                    });
            }
            return dependencies.stream().limit(64).toList();
        } catch (IOException exception) {
            return List.of();
        }
    }

    private List<String> mavenDependencies(String manifest) {
        if (manifest == null) {
            return List.of();
        }
        TreeSet<String> dependencies = new TreeSet<>();
        try {
            Element project = parsePom(manifest);
            if (!"project".equals(project.getLocalName())) {
                return List.of();
            }
            NodeList items = project.getElementsByTagNameNS("*", "dependency");
            for (int i = 0; i < items.getLength(); i++) {
                Element dependency = (Element) items.item(i);
                if (!"dependencies".equals(dependency.getParentNode().getLocalName()) ||
                    dependency.getParentNode().getParentNode() != project) {
                    continue;
                }
                String group = directText(dependency, "groupId");
                String artifact = directText(dependency, "artifactId");
                if (group.matches("[a-zA-Z0-9_.-]{1,120}") &&
                    artifact.matches("[a-zA-Z0-9_.-]{1,120}")) {
                    dependencies.add(group + ":" + artifact);
                }
            }
        } catch (IOException
            | SAXException
            | ParserConfigurationException exception) {
            return List.of();
        }
        return dependencies.stream().limit(64).toList();
    }

    static Element parsePom(String manifest)
        throws IOException, SAXException, ParserConfigurationException
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",
            true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        DocumentBuilder parser = factory.newDocumentBuilder();
        parser.setErrorHandler(new DefaultHandler());
        return parser
            .parse(new InputSource(new StringReader(manifest)))
            .getDocumentElement();
    }

    static String directText(Element element, String name) {
        for (Node child = element.getFirstChild();
            child != null;
            child = child.getNextSibling()) {
            if (name.equals(child.getLocalName())) {
                return child.getTextContent().strip();
            }
        }
        return "";
    }

    private List<String> pythonDependencies(Map<String, String> manifests,
        String prefix,
        List<String> files,
        List<String> templates) {
        // Python 优先用 uv 锁，pip 优先用带摘要的 requirements.lock。
        // 锁文件超出读取上限时不拿旧清单冒充实际依赖。
        boolean useUv =
            templates.contains("python") && files.contains("uv.lock");
        String filename = files.contains("requirements.lock")
            ? "requirements.lock"
            : "requirements.txt";
        String requirements = useUv ? null : manifests.get(prefix + filename);
        String pyproject = manifests.get(prefix + "pyproject.toml");
        Stream<String> entries =
            requirements == null ? Stream.empty() : requirements.lines();
        if (pyproject != null) {
            TomlParseResult parsed = Toml.parse(pyproject);
            if (!parsed.hasErrors()) {
                entries = Stream.concat(entries,
                    dependencyEntries(parsed.get("project.dependencies")));
                if (parsed.get("project.optional-dependencies") instanceof
                        TomlTable optional) {
                    entries = Stream.concat(entries,
                        optional
                            .keySet()
                            .stream()
                            .flatMap(key ->
                                dependencyEntries(optional.get(List.of(key)))));
                }
                if (parsed.get("tool.poetry.dependencies") instanceof
                        TomlTable poetry) {
                    entries = Stream.concat(entries,
                        poetry
                            .keySet()
                            .stream()
                            .filter(name -> !"python".equalsIgnoreCase(name)));
                }
            }
        }
        return entries
            .map(String::strip)
            .map(PYTHON_REQUIREMENT::matcher)
            .filter(matcher -> matcher.find())
            .map(matcher -> matcher.group(1))
            .distinct()
            .sorted()
            .limit(64)
            .toList();
    }

    private Stream<String> dependencyEntries(Object value) {
        if (value instanceof TomlArray array) {
            return array
                .toList()
                .stream()
                .filter(String.class::isInstance)
                .map(String.class::cast);
        }
        return Stream.empty();
    }
}
