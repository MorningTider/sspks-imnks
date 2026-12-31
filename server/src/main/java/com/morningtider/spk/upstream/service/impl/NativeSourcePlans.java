package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.BuildLocation;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.SourcePlan;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 只根据固定提交中已读取的普通文件声明组合步骤。计划不携带项目脚本或源文件正文。
 */
final class NativeSourcePlans {

    private static final String SEGMENT = "[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}";
    private static final Pattern NODE = Pattern.compile("node[ \\t]+(?:[.]/)?((?:dist|build)/(?:" +
            SEGMENT +
            "/){0,5}" +
            SEGMENT +
            "[.](?:js|mjs|cjs))");
    private static final Pattern EMBED = Pattern.compile("//go:embed[ \\t]+(?:all:)?((?:" + SEGMENT + "/){1,6}dist)(?:/[*])?");
    private static final Pattern COMMAND = Pattern.compile("cmd/" + SEGMENT + "/main[.]go");

    private NativeSourcePlans() {}

    /** 只为没有同级 main.go、且仅有一个常规 cmd 目标的模块多读一个入口。 */
    static String goSource(String prefix, Set<String> paths) {
        String main = prefix + "main.go";
        if (paths.contains(main)) return main;
        List<String> commands = paths
            .stream()
            .filter(path ->
                    path.startsWith(prefix) &&
                    COMMAND.matcher(path.substring(prefix.length())).matches())
            .limit(2)
            .toList();
        return commands.size() == 1 ? commands.getFirst() : null;
    }

    static List<BuildLocation> plan(List<BuildLocation> locations,
        HttpsGitVersionLookup.BuildFiles files,
        ObjectMapper mapper) {
        if (files.nestedScanTruncated() || files.gitlinkCount() != 0) return locations;
        List<BuildLocation> result = new ArrayList<>();
        for (BuildLocation location : locations) {
            SourcePlan plan = locate(location, locations, files, mapper);
            result.add(plan == null
                    ? location
                    : new BuildLocation(location.workDirectory(),
                          location.templates(),
                          location.dependencies(),
                          location.entries(),
                          location.outputs(),
                          location.checks(),
                          location.tools(),
                          plan,
                          location.packageMode()));
        }
        return result;
    }

    private static SourcePlan locate(BuildLocation location,
        List<BuildLocation> all,
        HttpsGitVersionLookup.BuildFiles files,
        ObjectMapper mapper) {
        if (!location.checks().isEmpty() || location.templates().size() != 1) return null;
        String prefix = ".".equals(location.workDirectory())
            ? ""
            : location.workDirectory() + "/";
        String template = location.templates().getFirst();
        if (ToolDeclarations.NODE_MANAGERS.contains(template)) {
            return node(files.manifests().get(prefix + "package.json"),
                mapper,
                location.packageMode());
        }
        if (!"go".equals(template)) return null;
        String file = goSource(prefix, files.regularPaths());
        if (file == null) return null;
        String code = files.manifests().get(file);
        if (!UpstreamAnalysisServiceImpl.goMain(code)) return null;
        String dir = file.substring(prefix.length(),
            file.length() - "main.go".length());
        String target = dir.isEmpty()
            ? "."
            : dir.substring(0, dir.length() - 1);
        if (!code.contains("//go:embed")) return new SourcePlan(target,
            null,
            null,
            null);
        // embed 相对声明它的包，不能从 cmd 跳到父目录或覆盖已有资源。
        if (all.size() != 2 ||
            code
                .lines()
                .anyMatch(line ->
                        !line.strip().startsWith("//") &&
                        (line.contains("/*") || line.contains("`")))) return null;
        List<String> patterns = code
            .lines()
            .map(String::strip)
            .filter(line -> line.startsWith("//go:embed"))
            .limit(2)
            .toList();
        if (patterns.size() != 1) return null;
        Matcher assets = EMBED.matcher(patterns.getFirst());
        if (!assets.matches()) return null;
        String output = dir + assets.group(1);
        String root =
            prefix + output.substring(0, output.length() - "/dist".length());
        BuildLocation web = all
            .stream()
            .filter(item -> root.equals(item.workDirectory()))
            .findFirst()
            .orElse(null);
        if (web == null ||
            web.templates().size() != 1 ||
            !web.checks().isEmpty() ||
            !ToolDeclarations.NODE_MANAGERS.contains(web.templates().getFirst()) ||
            web.entries().contains("scripts.start") ||
            files
                .regularPaths()
                .stream()
                .anyMatch(p ->
                        p.equals(prefix + output) ||
                        p.startsWith(prefix + output + "/"))) return null;
        return new SourcePlan(target, null, root, output);
    }

    private static SourcePlan node(String manifest,
        ObjectMapper mapper,
        String mode) {
        if (manifest == null) return null;
        try {
            JsonNode pkg = mapper.readTree(manifest.startsWith("\uFEFF") ? manifest.substring(1) : manifest);
            if (mode == null) {
                String entry = standaloneNodeEntry(pkg);
                return entry == null
                    ? null
                    : new SourcePlan(null, entry, null, null);
            }
            if (!"NODE_APP".equals(mode) || !pkg.path("files").isArray()) return null;
            String entry = nodeEntry(pkg);
            if (entry == null || entry.length() > 176) return null;
            for (JsonNode file : pkg.path("files")) {
                String name = file.asText("").replaceFirst("/$", "");
                if (entry.equals(name) || entry.startsWith(name + "/")) return new SourcePlan(null, "app/" + entry, null, null);
            }
            return null;
        } catch (JsonProcessingException invalid) {
            return null;
        }
    }

    /** 首次分析和重锁共用旧 dist 规则，归档内没有 package.json 或外部运行依赖。 */
    static String standaloneNodeEntry(JsonNode pkg) {
        String entry = nodeEntry(pkg);
        if (entry == null || !entry.startsWith("dist/")) return null;
        for (String key : List.of("dependencies",
            "optionalDependencies",
            "peerDependencies",
            "imports")) {
            if (pkg.has(key) &&
                (!pkg.get(key).isObject() || !pkg.get(key).isEmpty())) return null;
        }
        if ("module".equals(pkg.path("type").asText()) && entry.endsWith(".js")) return null;
        return entry;
    }

    private static String nodeEntry(JsonNode pkg) {
        JsonNode scripts = pkg.path("scripts");
        if (!scripts.path("start").isTextual() ||
            scripts.has("prestart") ||
            scripts.has("poststart")) return null;
        Matcher start = NODE.matcher(scripts.get("start").textValue());
        return start.matches() && start.group(1).length() <= 180
            ? start.group(1)
            : null;
    }
}
