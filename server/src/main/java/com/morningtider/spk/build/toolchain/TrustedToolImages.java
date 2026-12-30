package com.morningtider.spk.build.toolchain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.platform.component.NetworkRoutes;
import com.morningtider.spk.platform.dto.ToolMetadata;
import com.morningtider.spk.platform.dto.ToolMetadata.Endpoint;
import com.morningtider.spk.platform.service.DependencySourcesService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 公开目录只允许平台选定的仓库。项目只能提供版本约束，不能提供请求地址、脚本或重定向目标。
 */
@Component
public class TrustedToolImages {

    private static final int LIMIT = 8 * 1024 * 1024;
    private static final Pattern STABLE = Pattern.compile("[0-9]{1,8}(?:[.][0-9]{1,8}){2}");
    private static final Pattern PHP = Pattern.compile("([0-9]{1,8}(?:[.][0-9]{1,8}){2})-cli(?:-bookworm|-trixie|-bullseye)?");
    private static final Pattern RELEASE = Pattern.compile("([0-9]{1,8}[.][0-9]{1,8}(?:[.][0-9]{1,8})?)(?:-((?:slim-)?(?:bookworm|trixie|bullseye)(?:-slim)?|slim|noble|jammy))?");
    private static final Pattern JAVA = Pattern.compile("([0-9]{1,8}[.][0-9]{1,8}[.][0-9]{1,8})-(?:eclipse-temurin-|jdk)([0-9]{1,3})(?:-(?:noble|jammy|bookworm|trixie))?");
    private static final Pattern PREFIX = Pattern.compile("^(?:[=v]+)?([0-9]{1,8}(?:[.][0-9]{1,8}){0,3})(?:[.][xX*])?$");

    record Access(String origin,
        String route,
        Proxy proxy,
        long revision,
        List<Endpoint> metadata,
        List<MirrorCatalog.Endpoint> fallbacks) {
        Access(String origin,
            String route,
            Proxy proxy,
            long revision,
            List<Endpoint> metadata) {
            this(origin, route, proxy, revision, metadata, List.of());
        }

        Access(String origin, String route, Proxy proxy, long revision) {
            this(origin, route, proxy, revision, List.of());
        }

        Access(String origin, String route, Proxy proxy) {
            this(origin, route, proxy, 0);
        }
    }

    private record Lookup(Access access, Map<String, JsonNode> responses) {}

    private final ThreadLocal<Lookup> lookup = new ThreadLocal<>();

    @Resource
    private NetworkRoutes routes;

    @Resource
    private DependencySourcesService sources;

    @Resource
    private ObjectMapper mapper;

    @Value("${SPK_TOOLCHAIN_HTTPS_PROXY:${SPK_BUILD_DEPENDENCY_HTTPS_PROXY:}}")
    private String proxy;

    /** 只使用确实存在对应架构条目的 Linux 镜像清单摘要。 */
    record Candidate(String image, String tag, Map<String, String> versions) {}

    static String tool(String template) {
        ToolchainDefinitions.Definition row = ToolchainDefinitions.find(template);
        return row == null ? template : row.primary();
    }

    static String repository(String template) {
        ToolchainDefinitions.Definition row = ToolchainDefinitions.BUILTINS.get(template);
        if (row == null) return null;
        String repo = row.repository();
        return repo.contains("/") ? repo : "docker.io/library/" + repo;
    }

    static String registry(String template) {
        String repository = repository(template);
        return repository == null
            ? null
            : repository.substring(0, repository.indexOf('/'));
    }

    @Resource
    private MirrorCatalog mirrors;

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
        return releases(template, platform, rules, false);
    }

    List<Candidate> releases(String template,
        String platform,
        List<ToolRequirement> rules,
        boolean allSeries) {
        if ("dotnet".equals(template)) return dotnet(platform,
            rules,
            allSeries);
        ToolchainDefinitions.Definition entry =
            ToolchainDefinitions.BUILTINS.get(template);
        if (entry == null) return List.of();
        String repo = entry.repository();
        String primary = tool(template);
        if (mirrors != null && !"hub.docker.com".equals(currentOrigin())) {
            if (allSeries) return mirrors.directory(lookup.get().access(),
                template,
                platform,
                rules);
            return mirrors.resolve(lookup.get().access(),
                template,
                platform,
                rules);
        }
        String filter = prefix(rules, primary);
        if ("composer".equals(template) && filter.isEmpty()) filter = "cli";
        if (Set.of("maven", "gradle").contains(template) &&
            !prefix(rules, "jdk").isEmpty()) {
            filter =
                ("maven".equals(template) ? "eclipse-temurin-" : "jdk") +
                prefix(rules, "jdk").split("[.]")[0];
        }
        String url =
            "https://hub.docker.com/v2/namespaces/library/repositories/" +
            repo +
            "/tags?page_size=100" +
            (filter.isEmpty() ? "" : "&name=" + filter);
        List<Candidate> choices = new ArrayList<>();
        for (int page = 1; page <= 5; page++) {
            JsonNode response = read(url + "&page=" + page);
            if (!response.path("results").isArray()) throw unavailable();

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
            if ((!allSeries && !choices.isEmpty()) ||
                !response.path("next").isTextual()) return choices;
        }
        return choices;
    }

    static Candidate parse(String template, String platform, JsonNode row) {
        String name = row.path("name").asText("");
        if (name.length() > 100 ||
            !"active".equals(row.path("tag_status").asText("active"))) return null;
        Map<String, String> versions = tagVersions(template, name);
        if (versions == null) return null;
        for (JsonNode image : row.path("images")) {
            String digest = image.path("digest").asText("");
            if (!"linux".equals(image.path("os").asText()) ||
                !platform.equals("linux/" + image.path("architecture").asText()) ||
                !digest.matches("sha256:[0-9a-f]{64}")) continue;
            return new Candidate(repository(template) + "@" + digest,
                name,
                Map.copyOf(versions));
        }
        return null;
    }

    static Map<String, String> tagVersions(String template, String name) {
        if (name.length() > 100) return null;
        boolean java = Set.of("maven", "gradle").contains(template);
        Matcher match = (java ? JAVA : "composer".equals(template) ? PHP : RELEASE).matcher(name);
        if (!match.matches()) return null;
        String version = match.group(1);
        if (version
                .chars()
                .filter(c -> c == '.')
                .count() < 2 &&
            !"go".equals(template)) return null;
        Map<String, String> versions = new LinkedHashMap<>();
        versions.put(tool(template), version);
        if (java) versions.put("jdk", match.group(2));
        if ("cargo".equals(template)) versions.put("cargo", version);
        return Map.copyOf(versions);
    }

    record Manager(String version, String sha512, boolean nativeBinary) {}

    record Supplement(String version, String sha256) {}

    private static boolean satisfies(String tool,
        String version,
        List<ToolRequirement> rules) {
        return (STABLE.matcher(version).matches() &&
            rules
                .stream()
                .allMatch(r ->
                        !tool.equals(r.tool()) ||
                        ToolVersions.matches(version, r.constraint())));
    }

    /** MCR 的多平台标签单独解析。只返回目标平台的子清单摘要。 */
    private List<Candidate> dotnet(String platform,
        List<ToolRequirement> rules,
        boolean allSeries) {
        List<Candidate> result = new ArrayList<>();
        String registry = "https://mcr.microsoft.com/v2/dotnet/sdk/";
        JsonNode index = read(registry + "tags/list");
        if (!"dotnet/sdk".equals(index.path("name").asText()) ||
            !index.path("tags").isArray()) throw unavailable();
        List<String> versions = new ArrayList<>();
        for (JsonNode tag : index.path("tags")) {
            if (satisfies("dotnet", tag.asText(""), rules)) versions.add(tag.asText());
        }
        versions.sort((a, b) -> ToolVersions.compare(b, a));
        for (String version : versions.stream().limit(5).toList()) {
            JsonNode indexManifest = read(registry + "manifests/" + version);
            if (indexManifest.path("schemaVersion").asInt() != 2 ||
                !indexManifest.path("manifests").isArray()) throw unavailable();
            for (JsonNode image : indexManifest.path("manifests")) {
                JsonNode target = image.path("platform");
                String digest = image.path("digest").asText("");
                if ("linux".equals(target.path("os").asText()) &&
                    platform.equals("linux/" + target.path("architecture").asText()) &&
                    digest.matches("sha256:[0-9a-f]{64}")) {
                    result.add(new Candidate(repository("dotnet") + "@" + digest,
                            version,
                            Map.of("dotnet", version)));
                    if (!allSeries) return result;
                    break;
                }
            }
        }
        return result;
    }

    /** 在 GCC 构建镜像中使用已核验的 CMake 原生二进制，无需 Python 运行时。 */
    Supplement cmake(String platform, List<ToolRequirement> rules) {
        String arch = platform.equals("linux/arm64") ? "aarch64" : "x86_64";
        Supplement best = null;
        JsonNode releases = read(ToolMetadata.PYPI.url("/pypi/cmake/json")).path("releases");
        for (Map.Entry<String, JsonNode> release : releases.properties()) {
            String version = release.getKey();
            if (!satisfies("cmake", version, rules) ||
                (best != null &&
                    ToolVersions.compare(version, best.version()) <= 0)) continue;
            for (JsonNode file : release.getValue()) {
                String name = file.path("filename").asText("");
                String digest = file.at("/digests/sha256").asText("");
                if (!file.path("yanked").asBoolean() &&
                    name.startsWith("cmake-" + version + "-") &&
                    name.matches("[a-z0-9_.-]+-manylinux[0-9._a-z]*_" + arch + "[.]whl") &&
                    digest.matches("[0-9a-f]{64}")) {
                    best = new Supplement(version, digest);
                    break;
                }
            }
        }
        return best;
    }

    /** Packagist 的 p2 响应只保存相对前一条发生变化的字段，发布摘要从 Composer 官网获取。 */
    Supplement composer(String php, List<ToolRequirement> rules) {
        JsonNode metadata = read(ToolMetadata.PACKAGIST.url("/p2/composer/composer.json"));
        boolean compressed = "composer/2.0".equals(metadata.path("minified").asText());
        String constraint = null;
        String best = null;
        for (JsonNode row : metadata
            .path("packages")
            .path("composer/composer")) {
            if (row.has("require") || !compressed) constraint = row
                .at("/require/php")
                .asText(null);
            String version = row.path("version").asText("");
            if (constraint != null &&
                satisfies("composer", version, rules) &&
                ToolVersions.matches(php, constraint) &&
                (best == null || ToolVersions.compare(version, best) > 0)) best = version;
        }
        if (best == null) return null;
        String digest = read(ToolMetadata.COMPOSER.url("/download/") +
                best +
                "/composer.phar.sha256sum")
            .path("sha256")
            .asText("");
        if (!digest.matches("[0-9a-f]{64}")) throw unavailable();
        return new Supplement(best, digest);
    }

    /** npm 工具从同一发行索引选择版本，附带的 Node.js 要求也必须满足。 */
    Manager nodeManager(String name,
        List<ToolRequirement> rules,
        String node,
        String platform) {
        if (!Set.of("npm", "pnpm", "yarn").contains(name)) throw unavailable();
        JsonNode versions = read(ToolMetadata.NPM.url("/" + name)).path("versions");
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
            release = read(ToolMetadata.NPM.url("/@pnpm%2fexe.linux-") + arch + "/" + best);
            if (!binary.equals(release.path("name").asText()) ||
                !best.equals(release.path("version").asText())) throw unavailable();
        }
        String integrity = release.path("dist").path("integrity").asText();
        if (!integrity.matches("sha512-[A-Za-z0-9+/]{86}==")) throw unavailable();
        return new Manager(best,
            HexFormat.of().formatHex(Base64.getDecoder().decode(integrity.substring(7))),
            nativeBinary);
    }

    String routeName() {
        String route = routes.toolchainRoute();
        if ("deployment".equals(route) && (proxy == null || proxy.isBlank())) return "direct";
        return route;
    }

    Access access(String template) {
        if ("dotnet".equals(template)) return routeForOrigin("mcr.microsoft.com");
        MirrorCatalog.Endpoint endpoint = mirrors.current();
        Access access = routeForOrigin(endpoint.host());
        if (endpoint.managed() && access.proxy() != Proxy.NO_PROXY) throw new BuildException(BuildErrorCode.TOOLCHAIN_PUBLIC_DIRECT);
        return new Access(access.origin(),
            access.route(),
            access.proxy(),
            endpoint.managed() ? endpoint.revision() : 0,
            java.util.Arrays.stream(ToolMetadata.values()).anyMatch(item ->
                item.supports(template))
                ? sources.metadata(template, access.route(), access.proxy())
                : List.of(),
            endpoint.fallbacks());
    }

    Access routeForOrigin(String origin) {
        String name = routes.toolchainRoute();
        Proxy fallback = Proxy.NO_PROXY;
        if ("deployment".equals(name) && proxy != null && !proxy.isBlank()) {
            try {
                URI uri = URI.create(proxy);
                if (!"http".equals(uri.getScheme()) ||
                    uri.getHost() == null ||
                    uri.getUserInfo() != null ||
                    uri.getPort() < 1 ||
                    uri.getPort() > 65535 ||
                    !uri.getRawPath().isEmpty() ||
                    uri.getQuery() != null ||
                    uri.getFragment() != null) throw new BuildException(BuildErrorCode.TOOLCHAIN_PROXY);
                fallback = new Proxy(Proxy.Type.HTTP,
                    InetSocketAddress.createUnresolved(uri.getHost(),
                        uri.getPort()));
            } catch (IllegalArgumentException error) {
                throw new BuildException(BuildErrorCode.TOOLCHAIN_PROXY, error);
            }
        }
        Proxy selected = routes.toolchain(fallback);
        if (!name.equals(routes.toolchainRoute())) throw new BuildException(BuildErrorCode.TOOLCHAIN_ROUTE_CHANGED);
        return new Access(origin,
            selected == Proxy.NO_PROXY ? "direct" : name,
            selected);
    }

    // 一个解析过程内复用 npm、Packagist 等响应，跨请求仅保留已完成核验的结果。
    <T> T withAccess(Access access, Supplier<T> action) {
        lookup.set(new Lookup(access, new LinkedHashMap<>()));
        try {
            return RegistryIndex.withDirectory(action);
        } finally {
            lookup.remove();
        }
    }

    String currentOrigin() {
        return lookup.get().access().origin();
    }

    Proxy currentProxy() {
        return lookup.get().access().proxy();
    }

    JsonNode read(String endpoint) {
        Map<String, JsonNode> responses = lookup.get().responses();
        JsonNode result = responses.get(endpoint);
        if (result != null) return result;
        URI uri = URI.create(endpoint);
        List<Endpoint> configured = lookup
            .get()
            .access()
            .metadata()
            .stream()
            .filter(item -> item.origin().equals(uri.getHost()))
            .toList();
        result = configured.isEmpty()
            ? standard(endpoint)
            : routed(uri, configured);
        if (responses.size() >= 8) responses.remove(responses.keySet().iterator().next());
        responses.put(endpoint, result);
        return result;
    }

    private JsonNode routed(URI uri, List<Endpoint> destinations) {
        for (int i = 0; i < destinations.size(); i++) {
            Endpoint target = destinations.get(i);
            try {
                return download(target.base() + uri.getRawPath(),
                    target.proxy(),
                    uri.getHost());
            } catch (BuildException failure) {
                if (!transientFailure(failure) ||
                    i + 1 == destinations.size() ||
                    Thread.currentThread().isInterrupted()) throw failure;
            }
        }
        throw unavailable();
    }

    private JsonNode standard(String endpoint) {
        try {
            return fetch(endpoint);
        } catch (BuildException failure) {
            if (!transientFailure(failure) ||
                failure
                    .getErrorCode()
                    .equals(BuildErrorCode.TOOLCHAIN_RATE_LIMIT.getCode()) ||
                Thread.currentThread().isInterrupted()) throw failure;
            return fetch(endpoint);
        }
    }

    static boolean transientFailure(BuildException failure) {
        return Set.of(BuildErrorCode.TOOLCHAIN_TIMEOUT.getCode(),
            BuildErrorCode.TOOLCHAIN_DNS.getCode(),
            BuildErrorCode.TOOLCHAIN_CONNECT.getCode(),
            BuildErrorCode.TOOLCHAIN_SERVICE.getCode(),
            BuildErrorCode.TOOLCHAIN_RATE_LIMIT.getCode()).contains(failure.getErrorCode());
    }

    static BuildException rejected(int status) {
        if (status >= 300 && status < 400) return new BuildException(BuildErrorCode.TOOLCHAIN_REDIRECT);
        if (status == 401 || status == 403 || status == 407) return new BuildException(BuildErrorCode.TOOLCHAIN_AUTH);
        if (status == 429) return new BuildException(BuildErrorCode.TOOLCHAIN_RATE_LIMIT);
        if (status == 408 || status == 504) return new BuildException(BuildErrorCode.TOOLCHAIN_TIMEOUT);
        if (status == 500 || status == 502 || status == 503) return new BuildException(BuildErrorCode.TOOLCHAIN_SERVICE);
        return unavailable();
    }

    JsonNode fetch(String endpoint) {
        return download(endpoint,
            currentProxy(),
            URI.create(endpoint).getHost());
    }

    JsonNode download(String endpoint, Proxy connectionProxy, String origin) {
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) URI.create(endpoint)
                .toURL()
                .openConnection(connectionProxy);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(8000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Accept",
                endpoint.startsWith("https://mcr.microsoft.com/")
                    ? "application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.index.v1+json, application/json"
                    : ToolMetadata.NPM.ecosystem().origin().equals(origin)
                      ? "application/vnd.npm.install-v1+json"
                      : endpoint.endsWith(".sha256sum")
                        ? "text/plain"
                        : "application/json");
            int status = connection.getResponseCode();
            if (status != 200) throw rejected(status);
            if (connection.getContentLengthLong() > LIMIT) throw unavailable();
            try (InputStream stream = connection.getInputStream()) {
                byte[] bytes = stream.readNBytes(LIMIT + 1);
                if (bytes.length > LIMIT) throw unavailable();
                JsonNode data;
                if (endpoint.endsWith(".sha256sum")) {
                    String checksum = new String(bytes,
                        StandardCharsets.US_ASCII).strip();
                    if (!checksum.matches("[0-9a-f]{64} +composer[.]phar")) throw unavailable();
                    data = mapper
                        .createObjectNode()
                        .put("sha256", checksum.substring(0, 64));
                } else data = mapper.readTree(bytes);
                if (data == null || !data.isObject()) throw unavailable();
                return data;
            }
        } catch (SocketTimeoutException error) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_TIMEOUT, error);
        } catch (UnknownHostException error) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_DNS, error);
        } catch (SSLException error) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_TLS, error);
        } catch (JsonProcessingException | IllegalArgumentException error) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_DATA, error);
        } catch (IOException error) {
            if (String.valueOf(error.getMessage()).contains(" 407 ")) throw new BuildException(BuildErrorCode.TOOLCHAIN_AUTH, error);
            throw new BuildException(BuildErrorCode.TOOLCHAIN_CONNECT, error);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static BuildException unavailable() {
        return new BuildException(BuildErrorCode.TOOLCHAIN_DATA);
    }
}
