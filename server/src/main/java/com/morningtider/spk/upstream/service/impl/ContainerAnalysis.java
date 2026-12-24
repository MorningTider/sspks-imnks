package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.Container;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.NativeLaunch;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 只读取限长的 Git 普通文件。禁止插值、包含文件和自定义 YAML 类型。
 */
final class ContainerAnalysis {

    private static final Pattern FROM = Pattern.compile("(?i)FROM\\s+(?:--platform=\\S+\\s+)?(\\S+)(?:\\s+AS\\s+([a-z0-9_-]{1,64}))?\\s*");
    private static final Pattern VARIABLE = Pattern.compile("(?:^|\\s)([A-Za-z_][A-Za-z0-9_]{0,127})(?==)");
    private static final Pattern PORT = Pattern.compile("(?:(?:[0-9]+[.]){3}[0-9]+:)?(?:(\\d{1,5}):)?(\\d{1,5})(?:/(tcp|udp))?");
    private static final Set<String> BUILD_KEYS = Set.of("context",
        "dockerfile",
        "args",
        "additional_contexts",
        "target");
    private static final Set<String> SERVICE_KEYS = Set.of("image",
        "build",
        "ports",
        "expose",
        "volumes",
        "environment",
        "depends_on",
        "command",
        "entrypoint",
        "restart",
        "healthcheck",
        "networks",
        "platform",
        "working_dir",
        "user",
        "labels",
        "init",
        "stop_grace_period",
        "read_only");
    private String compatibleDigest;
    private String adaptationDigest;
    private final Set<String> ports = new LinkedHashSet<>();
    private final Set<String> volumes = new LinkedHashSet<>();
    private final Set<String> variables = new LinkedHashSet<>();
    private final Set<String> checks = new LinkedHashSet<>();

    /** 汇总各个文件，单个文件格式错误时保留其余分析结果。 */
    static List<Container> inspect(Map<String, String> manifests,
        List<String> builds,
        List<String> compose,
        List<String> unknowns) {
        return inspect(manifests, builds, compose, unknowns, Map.of());
    }

    static List<Container> inspect(Map<String, String> manifests,
        List<String> builds,
        List<String> compose,
        List<String> unknowns,
        Map<String, String> parameters) {
        List<Container> results = new ArrayList<>();
        if (builds.size() + compose.size() > 32) unknowns.add("本次只分析前 32 个容器文件，请核对其余目录。");
        for (String file : Stream.concat(builds.stream(), compose.stream())
            .distinct()
            .limit(32)
            .toList()) {
            String source = manifests.get(file);
            if (source == null ||
                source.getBytes(StandardCharsets.UTF_8).length > 65536 ||
                source.contains("\uFFFD")) {
                unknowns.add(file + " 未读取，请检查文件编码、大小或扫描上限。");
                continue;
            }
            String hash = digest(source);
            String compatible = contract(source, builds.contains(file));
            if (builds.contains(file)) {
                ContainerAnalysis analysis = new ContainerAnalysis();
                analysis.compatibleDigest = compatible;
                analysis.adaptationDigest = shape(source, true);
                results.add(analysis.docker(file, hash, source));
                continue;
            }
            try {
                source = ComposeInputs.defaults(source, parameters);
                LoaderOptions options = new LoaderOptions();
                options.setAllowDuplicateKeys(false);
                options.setMaxAliasesForCollections(0);
                options.setNestingDepthLimit(24);
                options.setCodePointLimit(65536);
                Object value = new Yaml(new SafeConstructor(options)).load(source);
                if (!(value instanceof Map<?, ?> root) ||
                    !(root.get("services") instanceof Map<?, ?> services) ||
                    services.isEmpty() ||
                    services.size() > 16) throw new IllegalArgumentException();
                List<Container> group = new ArrayList<>();
                String shape = shape(source, false);
                for (Map.Entry<?, ?> entry : services.entrySet()) {
                    if (!(entry.getKey() instanceof String name) ||
                        !name.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,62}") ||
                        !(entry.getValue() instanceof Map<?, ?> definition)) throw new IllegalArgumentException();
                    ContainerAnalysis analysis = new ContainerAnalysis();
                    analysis.compatibleDigest = compatible;
                    analysis.adaptationDigest = shape;
                    if (!Set.of("name",
                            "version",
                            "services",
                            "networks",
                            "volumes").containsAll(root.keySet()) ||
                        source.contains("$")) analysis.checks.add("含扩展字段或变量替换，需准备独立运行清单");
                    if (root.get("volumes") instanceof Map<?, ?> named &&
                        named
                            .values()
                            .stream()
                            .anyMatch(v ->
                                    v != null &&
                                    (!(v instanceof Map<?, ?> config) ||
                                        !config.isEmpty()))) analysis.checks.add("请核对外部卷或卷驱动");
                    group.add(analysis.service(file, hash, name, definition));
                }
                results.addAll(group);
            } catch (RuntimeException invalid) {
                unknowns.add(file +
                        " 无法安全解析，请检查 YAML 结构、重复键、别名或服务数量（最多 16 个）。");
            }
        }
        return List.copyOf(results);
    }

    /** 与隔离客户端使用同一规范。保留入口、挂载、构建上下文和镜像摘要。 */
    static String contract(String text, boolean docker) {
        if (text.contains("<<") ||
            text.contains("`") ||
            text.contains("\\\n") ||
            text.contains("\\\r")) return "";
        List<String> lines = new ArrayList<>();
        for (String line : text.replace("\r\n", "\n").split("\n")) {
            if (line.matches("[ \\t]*(?:#(?:[ \\t]+[^=]*)?)?")) continue;
            lines.add(docker
                    ? line.replaceFirst("^(ARG[ \\t]+(?:[A-Z0-9_]+_)?VERSION=)v?[0-9]+(?:\\.[0-9]+){1,3}$",
                          "$1@release")
                    : line.replaceFirst("^([ \\t]+image:[ \\t]+[a-z0-9][a-zA-Z0-9_./:-]*:v?[0-9]+\\.[0-9]+\\.)[0-9]+$",
                          "$1@patch"));
        }
        return digest(String.join("\n", lines));
    }

    /** 自动接入只放开显式入口、端口和包内路径。保留镜像来源、卷来源和其他指令。 */
    private static String shape(String text, boolean docker) {
        if (contract(text, docker).isEmpty()) return "";
        List<String> result = new ArrayList<>();
        for (String line : text.replace("\r\n", "\n").split("\n")) {
            if (docker) {
                // 仅接受同一基础镜像、同一主次版本及变体的数字补丁更新。
                line = line.replaceFirst("^(FROM [a-zA-Z0-9_./-]+:v?[0-9]+[.][0-9]+[.])[0-9]+((?:-[a-zA-Z0-9_.-]+)?(?: AS [a-zA-Z0-9_-]+)?)$",
                    "$1@patch$2");
                if (line.matches("(?i)(CMD|ENTRYPOINT|EXPOSE|WORKDIR|VOLUME)\\s+.*")) {
                    line = line.split("\\s+", 2)[0].toUpperCase(Locale.ROOT);
                } else if (line.matches("ENV (PORT=[0-9]+|DATA_DIR=/[a-zA-Z0-9_./-]+)")) {
                    line = line.split("=", 2)[0];
                } else if (line.matches("COPY (?:\\./)?[a-zA-Z0-9_][a-zA-Z0-9_./-]* [a-zA-Z0-9_./-]+")) {
                    line = "COPY @local";
                }
            } else {
                line = line
                    .replaceFirst("^(\\s*-\\s*[\"']?)[0-9]{1,5}:[0-9]{1,5}([\"']?)$",
                        "$1@tcp$2")
                    .replaceFirst("^(\\s*(?:-\\s+)?(?:target|published):\\s*[\"']?)[0-9]{1,5}([\"']?)$",
                        "$1@port$2")
                    .replaceFirst("^(\\s*-\\s*[\"']?(?:\\./)?[a-zA-Z0-9_][a-zA-Z0-9_./-]*:)/[a-zA-Z0-9_./-]+((?::(?:ro|rw))?[\"']?)$",
                        "$1@target$2")
                    .replaceFirst("^(\\s*(?:context|dockerfile):\\s*)(?:\\./)?[a-zA-Z0-9_][a-zA-Z0-9_./-]*$",
                        "$1@local")
                    .replaceFirst("^(\\s*image:\\s*[a-zA-Z0-9_./-]+:v?[0-9]+\\.)[0-9]+\\.[0-9]+$",
                        "$1@minor");
            }
            result.add(line);
        }
        return contract(String.join("\n", result), docker);
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private Container docker(String file, String hash, String source) {
        NativeEntrypoint launch = new NativeEntrypoint();
        String image = "";
        String entry = "";
        String cmd = "";
        List<String> exports = new ArrayList<>();
        for (String line : source
            .replaceAll("\\\\\\r?\\n", " ")
            .lines()
            .map(String::strip)
            .toList()) {
            Matcher from = FROM.matcher(line);
            if (from.matches()) {
                launch = new NativeEntrypoint();
                image = image(from.group(1));
                if ("scratch".equalsIgnoreCase(image) && from.group(2) != null) exports.add(from.group(2));
                ports.clear();
                volumes.clear();
                variables.clear();
                entry = "";
                cmd = "";
                continue;
            }
            String[] pair = line.split("\\s+", 2);
            if (pair.length != 2) continue;
            String instruction = pair[0].toUpperCase(Locale.ROOT);
            launch.instruction(instruction, pair[1]);
            switch (instruction) {
                case "EXPOSE" -> Arrays.stream(pair[1].split("\\s+")).forEach(this::port);
                case "VOLUME" -> Arrays.stream(pair[1].split("[\\[\\]\",\\s]+")).forEach(this::volume);
                case "ENV" -> {
                    Matcher env = VARIABLE.matcher(pair[1].replaceAll("\"[^\"]*\"|'[^']*'", ""));
                    while (env.find()) variables.add(env.group(1));
                    variable(pair[1].split("\\s+", 2)[0]);
                }
                case "ENTRYPOINT" -> entry = executable(pair[1]);
                case "CMD" -> cmd = executable(pair[1]);
                default -> {
                }
            }
        }
        if (image.isEmpty()) checks.add("未识别固定的最终基础镜像，请核对 FROM");
        NativeLaunch plan =
            source.contains("<<") || source.contains("`")
                ? null
                : launch.derive(image, volumes, ports);
        if (plan == null &&
            exports.size() != 1 &&
            !"scratch".equalsIgnoreCase(image)) checks.add("请指定导出阶段或提取应用目录，避免打包整个镜像文件系统");
        return new Container(file,
            hash,
            compatibleDigest,
            plan == null || adaptationDigest.isEmpty()
                ? ""
                : digest(adaptationDigest +
                          "|" +
                          plan.runtime() +
                          "|" +
                          plan.environment() +
                          "|" +
                          plan
                              .arguments()
                              .toString()
                              .replaceAll("--port[= ][0-9]+", "--port") +
                          "|" +
                          ports.size()),
            "",
            image,
            ".",
            file,
            exports.size() == 1 ? exports.getFirst() : "",
            entry.isEmpty() ? cmd : entry,
            limited(ports),
            limited(volumes),
            limited(variables),
            List.of(),
            limited(checks),
            List.of(),
            List.of(),
            plan);
    }

    private Container service(String file,
        String hash,
        String name,
        Map<?, ?> service) {
        if (!SERVICE_KEYS.containsAll(service.keySet())) checks.add("含额外运行配置，请检查权限、挂载和外部文件");
        String image = image(service.get("image"));
        String context = "";
        String dockerfile = "";
        String target = "";
        List<String> arguments = List.of();
        Set<String> mounts = new LinkedHashSet<>();
        if (service.containsKey("build")) {
            Object build = service.get("build");
            if (build instanceof Map<?, ?> details) {
                if (!BUILD_KEYS.containsAll(details.keySet())) checks.add("含未支持的构建字段，请单独配置构建");
                if (details.containsKey("additional_contexts") &&
                    !ComposeInputs.additional(details.get("additional_contexts"))) checks.add("附加上下文需使用项目子目录、完整 Git 提交或固定镜像摘要");
                if (details.containsKey("args")) arguments =
                    ComposeInputs.arguments(details.get("args"), checks);
                context = details.containsKey("context")
                    ? context(details.get("context"))
                    : ".";
                dockerfile = details.containsKey("dockerfile")
                    ? path(details.get("dockerfile"))
                    : "Dockerfile";
                if (details.containsKey("target")) {
                    target = String.valueOf(details.get("target"));
                    if (!target.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")) {
                        checks.add("构建阶段无效");
                        target = "";
                    }
                }
            } else {
                context = context(build);
                dockerfile = "Dockerfile";
            }
            if (context.isEmpty() || dockerfile.isEmpty()) checks.add("构建路径必须位于清单目录内");
        } else if (image.isEmpty()) checks.add("缺少固定的服务镜像");
        if (service.containsKey("platform") &&
            !"linux/amd64".equals(service.get("platform")) &&
            !"linux/arm64".equals(service.get("platform"))) checks.add("目标平台需要 linux/amd64 或 linux/arm64");
        items(service.get("ports")).forEach(this::port);
        items(service.get("expose")).forEach(this::port);
        for (Object item : items(service.get("volumes"))) {
            if (item instanceof Map<?, ?> mount) {
                if ("bind".equals(mount.get("type")) &&
                    mount.get("source") instanceof String path &&
                    ComposeInputs.dataPath(path) &&
                    Set.of("type", "source", "target", "read_only").containsAll(mount.keySet())) mounts.add(path);
                else if (!"volume".equals(mount.get("type"))) checks.add("挂载需转换为命名卷");
                volume(String.valueOf(mount.get("target")));
            } else {
                String[] parts = String.valueOf(item).split(":");
                if (parts.length > 1 &&
                    ComposeInputs.dataPath(parts[0]) &&
                    (parts.length == 2 ||
                        (parts.length == 3 &&
                            Set.of("ro", "rw").contains(parts[2])))) mounts.add(parts[0]);
                else if (parts.length > 1 &&
                    !parts[0].matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*")) checks.add("挂载需转换为命名卷");
                volume(parts.length > 1 ? parts[1] : parts[0]);
            }
        }
        items(service.get("environment")).forEach(this::variable);
        if (variables.stream().anyMatch(ComposeInputs::sensitive)) {
            checks.add("检测到敏感变量名，请从分发清单移除凭证并改为安装时配置");
        }
        if ((service.get("environment") instanceof Map<?, ?> env &&
                env.containsValue(null)) ||
            (service.get("environment") instanceof List<?> names &&
                names
                    .stream()
                    .anyMatch(key -> !String.valueOf(key).contains("=")))) {
            checks.add("存在从宿主环境读取的变量，请提供独立运行配置");
        }
        List<String> dependencies = items(service.get("depends_on"))
            .stream()
            .map(String::valueOf)
            .filter(s -> s.matches("[A-Za-z0-9_.-]{1,63}"))
            .limit(16)
            .toList();
        String entry = executable(service.containsKey("entrypoint")
                ? service.get("entrypoint")
                : service.get("command"));
        return new Container(file,
            hash,
            compatibleDigest,
            adaptationDigest,
            name,
            image,
            context,
            dockerfile,
            target,
            entry,
            limited(ports),
            limited(volumes),
            limited(variables),
            dependencies,
            limited(checks),
            arguments,
            limited(mounts),
            null);
    }

    private static String image(Object value) {
        return value instanceof String name &&
            name.matches("[a-zA-Z0-9][a-zA-Z0-9_./:-]{0,220}(?:@sha256:[a-f0-9]{64})?")
            ? name
            : "";
    }

    private static String context(Object value) {
        return value instanceof String text && ComposeInputs.git(text)
            ? text
            : path(value);
    }

    private static String path(Object value) {
        if (!(value instanceof String text) || text.length() > 256) return "";
        String relative = text.replaceFirst("^\\./", "");
        return relative.matches("\\.|[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*/?")
            ? relative
            : "";
    }

    private static String executable(Object value) {
        if (value == null) return "";
        String first = value
            .toString()
            .replaceFirst("^[\\[\\s\"']+", "")
            .split("[\\s,\"'\\]]", 2)[0];
        return first.matches("[./A-Za-z0-9_][./A-Za-z0-9_-]{0,120}")
            ? first
            : "";
    }

    private void variable(Object key) {
        String name = String.valueOf(key).split("=", 2)[0];
        if (name.matches("[A-Za-z_][A-Za-z0-9_]{0,127}")) variables.add(name);
    }

    private void volume(String path) {
        if (path.matches("/[a-zA-Z0-9_./-]{1,160}")) volumes.add(path);
    }

    private void port(Object value) {
        String text = String.valueOf(value);
        if (value instanceof Map<?, ?> fields) {
            text =
                (fields.containsKey("published")
                    ? fields.get("published") + ":"
                    : "") +
                fields.get("target") +
                (fields.containsKey("protocol")
                    ? "/" + fields.get("protocol")
                    : "");
        }
        Matcher matcher = PORT.matcher(text);
        if (!matcher.matches()) return;
        int target = Integer.parseInt(matcher.group(2));
        int published =
            matcher.group(1) == null ? 0 : Integer.parseInt(matcher.group(1));
        if (target > 0 && target <= 65535 && published <= 65535) ports.add((published > 0 ? published + ":" : "") +
                target +
                ("udp".equals(matcher.group(3)) ? "/udp" : ""));
    }

    private static Collection<?> items(Object value) {
        if (value instanceof Map<?, ?> fields) return fields.keySet();
        return value instanceof List<?> list ? list : List.of();
    }

    private static List<String> limited(Set<String> values) {
        return values.stream().limit(32).toList();
    }
}
