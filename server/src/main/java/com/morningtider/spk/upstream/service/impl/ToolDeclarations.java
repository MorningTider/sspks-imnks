package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.toolchain.ToolRequirement;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.ParserConfigurationException;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/** 只读取固定提交声明，不运行构建文件，也不输出脚本、仓库地址或变量的内容。 */
final class ToolDeclarations {

    private static final Pattern SAFE = Pattern.compile("[vV0-9xX.*!=~|^,<> ()\\[\\]\\-]{1,180}");
    private static final Pattern MANAGER = Pattern.compile("(npm|pnpm|yarn)@([^+]+)(?:\\+sha(?:224|256|384|512)\\.[a-fA-F0-9]+)?");
    private static final Set<String> TOOLS = Set.of("node",
        "npm",
        "pnpm",
        "yarn",
        "python",
        "pip",
        "uv",
        "poetry",
        "jdk",
        "maven",
        "gradle",
        "go",
        "rust",
        "cargo",
        "gcc",
        "clang",
        "cmake",
        "dotnet",
        "php",
        "composer");
    private final Set<ToolRequirement> requirements = new LinkedHashSet<>();
    private final Map<String, TomlParseResult> parsed = new HashMap<>();
    private final ObjectMapper mapper;
    private final String prefix;
    private final Map<String, String> manifests;

    private ToolDeclarations(ObjectMapper mapper,
        String folder,
        Map<String, String> manifests) {
        this.mapper = mapper;
        this.prefix = folder.equals(".") ? "" : folder + "/";
        this.manifests = manifests;
    }

    /** 版本文件按最近祖先目录继承，应用清单只读取当前目录。 */
    static List<ToolRequirement> inspect(ObjectMapper mapper,
        String folder,
        List<String> templates,
        List<String> files,
        Map<String, String> manifests) {
        ToolDeclarations parser = new ToolDeclarations(mapper,
            folder,
            manifests);
        parser.parse(files);
        for (String template : templates) {
            List<String> defaults = switch (template) {
                case "npm", "pnpm", "yarn" -> List.of("node", template);
                case "python", "pip" -> List.of("python", "pip");
                case "maven", "gradle" -> List.of("jdk", template);
                case "go", "cmake", "dotnet" -> List.of(template);
                case "cargo" -> List.of("rust", "cargo");
                case "composer" -> List.of("php", "composer");
                default -> List.of();
            };
            for (String tool : defaults) {
                if (parser.requirements
                        .stream()
                        .noneMatch(item -> item.tool().equals(tool))) {
                    parser.add(tool, "*", template);
                }
            }
        }
        List<ToolRequirement> detected = List.copyOf(parser.requirements);
        Set<ToolRequirement> relevant = new LinkedHashSet<>();
        for (String template : templates)
            relevant.addAll(ToolRequirement.forTemplate(template, detected));
        if (files.contains("package.json")) detected
            .stream()
            .filter(item ->
                List.of("node", "npm", "pnpm", "yarn").contains(item.tool()))
            .forEach(relevant::add);
        return List.copyOf(relevant);
    }

    private void add(String tool, String expression, String evidence) {
        if (expression == null || !TOOLS.contains(tool)) return;
        String value = expression.strip();
        if (tool.equals("jdk") && value.matches("1\\.[0-9]+")) value =
            value.substring(2);
        if (!SAFE.matcher(value).matches()) value = "?";
        requirements.add(new ToolRequirement(tool, value, evidence));
    }

    private String nearest(String file) {
        String directory = prefix;
        while (!directory.isEmpty()) {
            if (manifests.containsKey(directory + file)) return (directory + file);
            directory = directory.substring(0,
                directory.lastIndexOf('/', directory.length() - 2) + 1);
        }
        return file;
    }

    private void parse(List<String> files) {
        for (String file : List.of(".nvmrc",
            ".node-version",
            ".python-version",
            ".java-version",
            ".go-version")) {
            String path = nearest(file);
            String text = manifests.get(path);
            if (text != null) {
                String tool = switch (file) {
                    case ".nvmrc", ".node-version" -> "node";
                    case ".python-version" -> "python";
                    case ".java-version" -> "jdk";
                    default -> "go";
                };
                add(tool, text.strip().replaceFirst(" +#.*$", ""), path);
            }
        }
        String pins = nearest(".tool-versions");
        Set<String> pinned = new LinkedHashSet<>();
        for (String line : manifests.getOrDefault(pins, "").lines().toList()) {
            String[] parts = line.split("#", 2)[0].strip().split("\\s+", 2);
            if (parts.length != 2) continue;
            String tool = switch (parts[0]) {
                case "java" -> "jdk";
                case "nodejs" -> "node";
                case "golang" -> "go";
                case "dotnet-core" -> "dotnet";
                default -> parts[0];
            };
            if (TOOLS.contains(tool)) {
                String version = tool.equals("jdk")
                    ? parts[1].replaceFirst("^[A-Za-z]+-(?=[0-9])", "")
                    : parts[1];
                add(tool, pinned.add(tool) ? version : "?", pins);
            }
        }
        if (files.contains("package.json")) node();
        if (files.contains("go.mod")) {
            String file = prefix + "go.mod";
            String source = manifests.getOrDefault(file, "");
            capture("go", file, source, "(?m)^[ \\t]*go[ \\t]+(\\S+)", ">=");
            capture("go",
                file,
                source,
                "(?m)^[ \\t]*toolchain[ \\t]+go(\\S+)",
                "");
        }
        if (files.contains("pyproject.toml")) {
            String file = prefix + "pyproject.toml";
            toml(file, "python", "project.requires-python", "");
            toml(file, "python", "tool.poetry.dependencies.python", "");
            toml(file, "uv", "tool.uv.required-version", "");
            toml(file, "poetry", "tool.poetry.requires-poetry", "");
        }
        if (files.contains("poetry.lock")) add("poetry",
            "*",
            prefix + "poetry.lock");
        if (files.contains("Cargo.toml")) {
            toml(prefix + "Cargo.toml", "rust", "package.rust-version", ">=");
            toml(nearest("rust-toolchain.toml"),
                "rust",
                "toolchain.channel",
                "");
            String plain = nearest("rust-toolchain");
            add("rust", manifests.get(plain), plain);
        }
        if (files.contains("pom.xml")) maven();
        for (String file : List.of("build.gradle", "build.gradle.kts")) {
            if (files.contains(file)) gradle(prefix + file);
        }
        if (files.contains("CMakeLists.txt")) {
            String file = prefix + "CMakeLists.txt";
            String source = manifests
                .getOrDefault(file, "")
                .replaceAll("(?m)#.*$", "");
            capture("cmake",
                file,
                source,
                "(?i)cmake_minimum_required\\s*\\(\\s*VERSION\\s+([0-9]{1,8}(?:\\.[0-9]{1,8}){0,3})(?=\\s|\\.\\.\\.|\\))",
                ">=");
        }
        if (files.contains("composer.json")) {
            String file = prefix + "composer.json";
            JsonNode root = json(file, "composer");
            add("php",
                root.at("/require/php").asText(null),
                file + " require.php");
            add("php",
                root.at("/config/platform/php").asText(null),
                file + " config.platform.php");
            add("composer",
                root.at("/require/composer~1composer").asText(null),
                file);
        }
        String sdk = nearest("global.json");
        if (manifests.containsKey(sdk) &&
            (files.contains("global.json") ||
                files.stream().anyMatch(name -> name.endsWith(".csproj")))) {
            add("dotnet",
                json(sdk, "dotnet").at("/sdk/version").asText(null),
                sdk + " sdk.version");
        }
        if (requirements
                .stream()
                .noneMatch(item -> item.tool().equals("dotnet"))) {
            for (String file : files) {
                if (file.endsWith(".csproj")) targetFramework(prefix + file);
            }
        }
    }

    /** 未指定 SDK 时，为单一目标框架匹配同系列 SDK，以使用随镜像提供的离线引用包。 */
    private void targetFramework(String file) {
        try {
            Element root = UpstreamAnalysisServiceImpl.parsePom(manifestText(file));
            for (Node child = root.getFirstChild();
                child != null;
                child = child.getNextSibling()) {
                if (!(child instanceof Element group) ||
                    !"PropertyGroup".equals(group.getLocalName())) continue;
                String value = UpstreamAnalysisServiceImpl.directText(group,
                    "TargetFramework");
                if (value.matches("net[0-9]{1,8}[.][0-9]{1,8}")) add("dotnet",
                    value.substring(3),
                    file + " TargetFramework");
            }
        } catch (IOException
            | SAXException
            | ParserConfigurationException ignored) {
            add("dotnet", "?", file);
        }
    }

    static String packageManager(JsonNode manifest) {
        Matcher manager = MANAGER.matcher(manifest.path("packageManager").asText());
        return manager.matches() ? manager.group(1) : "";
    }

    private void node() {
        String file = prefix + "package.json";
        JsonNode manifest = json(file, "node");
        for (String section : List.of("engines", "volta")) {
            for (String tool : List.of("node", "npm", "pnpm", "yarn")) {
                add(tool,
                    manifest.path(section).path(tool).asText(null),
                    file + " " + section + "." + tool);
            }
        }
        if (manifest.has("packageManager")) {
            Matcher manager = MANAGER.matcher(manifest.path("packageManager").asText());
            if (manager.matches()) add(manager.group(1),
                manager.group(2),
                file + " packageManager");
            else add("node", "?", file + " packageManager");
        }
    }

    /** 仅在解析清单时跳过 UTF-8 字节序标记，保留提交中的原始内容。 */
    private String manifestText(String file) {
        String text = manifests.getOrDefault(file, "");
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private JsonNode json(String file, String tool) {
        try {
            JsonNode result = mapper.readTree(manifestText(file));
            if (result != null && result.isObject()) return result;
        } catch (IOException ignored) {
            // 只向报告写入来源，不透出原始 JSON。
        }
        add(tool, "?", file);
        return mapper.createObjectNode();
    }

    private void toml(String file, String tool, String key, String operator) {
        if (!manifests.containsKey(file)) return;
        TomlParseResult result = parsed.computeIfAbsent(file, name ->
            Toml.parse(manifests.get(name)));
        if (result.hasErrors()) add(tool, "?", file);
        else if (result.get(key) instanceof String value) add(tool,
            operator + value,
            file + " " + key);
    }

    private void maven() {
        String file = prefix + "pom.xml";
        try {
            Element root = UpstreamAnalysisServiceImpl.parsePom(manifests.getOrDefault(file, ""));
            if (!"project".equals(root.getLocalName())) add("jdk", "?", file);
            Element properties = directChild(root, "properties");
            if (properties != null) {
                for (String key : List.of("java.version",
                    "jdk.version",
                    "maven.compiler.release",
                    "maven.compiler.source",
                    "maven.compiler.target",
                    "maven.version")) {
                    String version = UpstreamAnalysisServiceImpl.directText(properties,
                        key);
                    if (!version.isEmpty()) add(key.equals("maven.version") ? "maven" : "jdk",
                        resolveProperty(version, properties),
                        file + " " + key);
                }
            }
            Element plugins = directChild(directChild(root, "build"),
                "plugins");
            if (plugins != null) {
                for (Node child = plugins.getFirstChild();
                    child != null;
                    child = child.getNextSibling()) {
                    if (!(child instanceof Element plugin) ||
                        !"plugin".equals(plugin.getLocalName()) ||
                        !"maven-compiler-plugin".equals(UpstreamAnalysisServiceImpl.directText(plugin,
                                "artifactId"))) continue;
                    Element configuration = directChild(plugin,
                        "configuration");
                    if (configuration == null) continue;
                    for (String field : List.of("release",
                        "source",
                        "target")) {
                        String version = UpstreamAnalysisServiceImpl.directText(configuration,
                            field);
                        if (!version.isEmpty()) add("jdk",
                            resolveProperty(version, properties),
                            file + " maven-compiler-plugin." + field);
                    }
                }
            }
        } catch (IOException
            | SAXException
            | ParserConfigurationException ignored) {
            add("jdk", "?", file);
        }
        wrapper("maven",
            ".mvn/wrapper/maven-wrapper.properties",
            "apache-maven");
    }

    private static Element directChild(Element parent, String name) {
        if (parent == null) return null;
        for (Node child = parent.getFirstChild();
            child != null;
            child = child.getNextSibling()) {
            if (child instanceof Element element &&
                name.equals(child.getLocalName())) return element;
        }
        return null;
    }

    private static String resolveProperty(String value, Element properties) {
        if (properties == null || !value.matches("\\$\\{[a-zA-Z0-9_.-]+}")) return value;
        return UpstreamAnalysisServiceImpl.directText(properties,
            value.substring(2, value.length() - 1));
    }

    private void gradle(String file) {
        String source = manifests
            .getOrDefault(file, "")
            .replaceAll("(?m)//.*$", "")
            .replaceAll("(?s)/\\*.*?\\*/", "");
        capture("jdk",
            file,
            source,
            "(?:JavaLanguageVersion\\.of|jvmToolchain)\\s*\\(\\s*([0-9]+)\\s*\\)",
            "");
        capture("jdk",
            file,
            source,
            "sourceCompatibility\\s*(?:=\\s*)?(?:JavaVersion\\.VERSION_|[\"'])?([0-9._]+)",
            "");
        wrapper("gradle", "gradle/wrapper/gradle-wrapper.properties", "gradle");
    }

    private void wrapper(String tool, String location, String distribution) {
        String path = nearest(location);
        if (!manifests.containsKey(path)) return;
        Matcher version = Pattern.compile("(?m)^distributionUrl=[^\\r\\n]*/" +
                distribution +
                "-([0-9.]+)-(?:bin|all)\\.zip\\s*$").matcher(manifests.get(path));
        String selected = version.find() ? version.group(1) : "?";
        add(tool, version.find() ? "?" : selected, path);
    }

    private void capture(String tool,
        String file,
        String source,
        String pattern,
        String operator) {
        Matcher matcher = Pattern.compile(pattern).matcher(source);
        if (matcher.find()) {
            String value = matcher.group(1).replace('_', '.');
            add(tool, matcher.find() ? "?" : operator + value, file);
        }
    }
}
