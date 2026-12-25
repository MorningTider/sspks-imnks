package com.morningtider.spk.build.toolchain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 公开目录只允许平台选定的仓库。项目只能提供版本约束，不能提供请求地址、脚本或重定向目标。
 */
@Component
public class TrustedToolImages {

    private static final int LIMIT = 8 * 1024 * 1024;
    private static final Pattern RELEASE = Pattern.compile("([0-9]{1,8}[.][0-9]{1,8}(?:[.][0-9]{1,8})?)(?:-((?:slim-)?(?:bookworm|trixie|bullseye)(?:-slim)?|slim|noble|jammy))?");
    private static final Pattern JAVA = Pattern.compile("([0-9]{1,8}[.][0-9]{1,8}[.][0-9]{1,8})-(?:eclipse-temurin-|jdk)([0-9]{1,3})(?:-(?:noble|jammy|bookworm|trixie))?");
    private static final Pattern PREFIX = Pattern.compile("^(?:[=v]+)?([0-9]{1,8}(?:[.][0-9]{1,8}){0,3})(?:[.][xX*])?$");
    private static final Map<String, String> REPOSITORIES = Map.ofEntries(Map.entry("npm", "node"),
        Map.entry("pnpm", "node"),
        Map.entry("yarn", "node"),
        Map.entry("python", "python"),
        Map.entry("pip", "python"),
        Map.entry("go", "golang"),
        Map.entry("maven", "maven"),
        Map.entry("gradle", "gradle"),
        Map.entry("cargo", "rust"));

    private record CacheEntry(long expires, JsonNode data) {}

    private final Map<String, CacheEntry> cache = new LinkedHashMap<>();

    @Resource
    private ObjectMapper mapper;

    @Value("${SPK_TOOLCHAIN_HTTPS_PROXY:${SPK_BUILD_DEPENDENCY_HTTPS_PROXY:}}")
    private String proxy;

    /** 只使用确实存在对应架构条目的 Linux 镜像清单摘要。 */
    record Candidate(String image, String tag, Map<String, String> versions) {}

    static String tool(String template) {
        return switch (template) {
            case "go" -> "go";
            case "cargo" -> "rust";
            default -> REPOSITORIES.getOrDefault(template, template);
        };
    }

    static String repository(String template) {
        String repo = REPOSITORIES.get(template);
        return repo == null ? null : "docker.io/library/" + repo;
    }

    private static String prefix(List<ToolRequirement> rules, String tool) {
        for (ToolRequirement rule : rules) {
            if (!tool.equals(rule.tool())) continue;
            Matcher match = PREFIX.matcher(rule.constraint());
            if (match.matches()) return match.group(1);
        }
        return "";
    }

    List<Candidate> releases(String template,
        String platform,
        List<ToolRequirement> rules) {
        String repo = REPOSITORIES.get(template);
        if (repo == null) return List.of();
        String primary = tool(template);
        String filter = prefix(rules, primary);
        if (Set.of("maven", "gradle").contains(template) &&
            !prefix(rules, "jdk").isEmpty()) {
            filter =
                ("maven".equals(template) ? "eclipse-temurin-" : "jdk") +
                prefix(rules, "jdk").split("[.]")[0];
        }
        String url =
            "https://hub.docker.com/v2/repositories/library/" +
            repo +
            "/tags?page_size=100&name=" +
            filter;
        for (int page = 1; page <= 5; page++) {
            JsonNode response = read(url + "&page=" + page);
            if (!response.path("results").isArray()) throw unavailable();
            List<Candidate> choices = new ArrayList<>();
            for (JsonNode tag : response.path("results")) {
                Candidate option = parse(template, platform, tag);
                if (option != null &&
                    rules
                        .stream()
                        .allMatch(r ->
                                !option.versions().containsKey(r.tool()) ||
                                ToolVersions.matches(option.versions().get(r.tool()),
                                    r.constraint()))) choices.add(option);
            }
            if (!choices.isEmpty() || !response.path("next").isTextual()) return choices;
        }
        return List.of();
    }

    static Candidate parse(String template, String platform, JsonNode row) {
        String name = row.path("name").asText("");
        if (name.length() > 100 ||
            !"active".equals(row.path("tag_status").asText("active"))) return null;
        boolean java = Set.of("maven", "gradle").contains(template);
        Matcher match = (java ? JAVA : RELEASE).matcher(name);
        if (!match.matches()) return null;
        String version = match.group(1);
        if (version
                .chars()
                .filter(c -> c == '.')
                .count() < 2 &&
            !"go".equals(template)) return null;
        for (JsonNode image : row.path("images")) {
            String digest = image.path("digest").asText("");
            if (!"linux".equals(image.path("os").asText()) ||
                !platform.equals("linux/" + image.path("architecture").asText()) ||
                !digest.matches("sha256:[0-9a-f]{64}")) continue;
            Map<String, String> versions = new LinkedHashMap<>();
            versions.put(tool(template), version);
            if (java) versions.put("jdk", match.group(2));
            if ("cargo".equals(template)) versions.put("cargo", version);
            return new Candidate(repository(template) + "@" + digest,
                name,
                Map.copyOf(versions));
        }
        return null;
    }

    record Manager(String version, String sha512, boolean nativeBinary) {}

    /** npm 工具从同一发行索引选择版本，附带的 Node.js 要求也必须满足。 */
    Manager nodeManager(String name,
        List<ToolRequirement> rules,
        String node,
        String platform) {
        if (!Set.of("npm", "pnpm", "yarn").contains(name)) throw unavailable();
        JsonNode versions = read("https://registry.npmjs.org/" + name).path("versions");
        String best = null;
        for (Map.Entry<String, JsonNode> entry : versions.properties()) {
            String value = entry.getKey();
            JsonNode release = entry.getValue();
            if (!value.matches("[0-9]{1,8}[.][0-9]{1,8}[.][0-9]{1,8}") ||
                release.hasNonNull("deprecated") ||
                !release
                    .path("dist")
                    .path("integrity")
                    .asText("")
                    .matches("sha512-[A-Za-z0-9+/]{86}==") ||
                !ToolVersions.matches(node,
                    release.path("engines").path("node").asText("*")) ||
                !rules
                    .stream()
                    .allMatch(rule ->
                            !name.equals(rule.tool()) ||
                            ToolVersions.matches(value, rule.constraint()))) continue;
            if (best == null || ToolVersions.compare(value, best) > 0) best =
                value;
        }
        if (best == null) return null;
        JsonNode release = versions.path(best);
        String arch = platform.equals("linux/arm64") ? "arm64" : "x64";
        String binary = "@pnpm/exe.linux-" + arch;
        boolean nativeBinary =
            "pnpm".equals(name) &&
            release.path("optionalDependencies").has(binary);
        if (nativeBinary) {
            if (!best.equals(release.path("optionalDependencies").path(binary).asText())) throw unavailable();
            release = read("https://registry.npmjs.org/@pnpm%2fexe.linux-" +
                    arch +
                    "/" +
                    best);
            if (!binary.equals(release.path("name").asText()) ||
                !best.equals(release.path("version").asText())) throw unavailable();
        }
        String integrity = release.path("dist").path("integrity").asText();
        if (!integrity.matches("sha512-[A-Za-z0-9+/]{86}==")) throw unavailable();
        return new Manager(best,
            HexFormat.of().formatHex(Base64.getDecoder().decode(integrity.substring(7))),
            nativeBinary);
    }

    JsonNode read(String endpoint) {
        long now = System.nanoTime();
        synchronized (cache) {
            CacheEntry entry = cache.get(endpoint);
            if (entry != null && entry.expires() > now) return entry.data();
        }
        HttpsURLConnection connection = null;
        try {
            Proxy route = Proxy.NO_PROXY;
            if (proxy != null && !proxy.isBlank()) {
                URI uri = URI.create(proxy);
                if (!"http".equals(uri.getScheme()) ||
                    uri.getHost() == null ||
                    uri.getUserInfo() != null ||
                    uri.getPort() <= 0) throw unavailable();
                route = new Proxy(Proxy.Type.HTTP,
                    InetSocketAddress.createUnresolved(uri.getHost(),
                        uri.getPort()));
            }
            connection = (HttpsURLConnection) URI.create(endpoint)
                .toURL()
                .openConnection(route);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept",
                endpoint.startsWith("https://registry.npmjs.org/")
                    ? "application/vnd.npm.install-v1+json"
                    : "application/json");
            if (connection.getResponseCode() != 200 ||
                connection.getContentLengthLong() > LIMIT) throw unavailable();
            try (InputStream stream = connection.getInputStream()) {
                byte[] bytes = stream.readNBytes(LIMIT + 1);
                if (bytes.length > LIMIT) throw unavailable();
                JsonNode data = mapper.readTree(bytes);
                if (data == null || !data.isObject()) throw unavailable();
                synchronized (cache) {
                    cache.remove(endpoint);
                    if (cache.size() >= 24) cache.remove(cache.keySet().iterator().next());
                    cache.put(endpoint,
                        new CacheEntry(now + TimeUnit.MINUTES.toNanos(15), data));
                }
                return data;
            }
        } catch (IOException | IllegalArgumentException error) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_CATALOG, error);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static BuildException unavailable() {
        return new BuildException(BuildErrorCode.TOOLCHAIN_CATALOG);
    }
}
