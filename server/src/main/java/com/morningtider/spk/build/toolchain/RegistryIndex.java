package com.morningtider.spk.build.toolchain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.PublicMirrorSockets;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import com.morningtider.spk.platform.component.DeploymentProxies;
import jakarta.annotation.Resource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 只读 OCI 分发接口。使用已登记的站点和固定仓库，查询请求不能附加任意地址。 */
@Slf4j
@Component
public class RegistryIndex {

    private static final String MEDIA =
        "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json, application/json";
    private static final Pattern REALM = Pattern.compile("(?i)^Bearer\\s+realm=\"(https://[a-z0-9.-]+/[a-z0-9_./-]+)\"");
    private static final int LIMIT = 8 * 1024 * 1024;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private DeploymentProxies approved;

    record Reply(int status, String challenge, String location, byte[] body) {}

    record Tag(String name, Map<String, String> versions) {}

    // 目录、令牌、配置文件和镜像层下载共用同一出口约束。
    record Transport(Proxy proxy, boolean managed, long deadline) {
        Transport(Proxy proxy, boolean managed) {
            this(proxy, managed, 0);
        }

        int timeout(int maximum) {
            if (deadline == 0) return maximum;
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (left <= 0 || Thread.currentThread().isInterrupted()) throw new BuildException(BuildErrorCode.TOOLCHAIN_TIMEOUT);
            return (int) Math.min(maximum, left);
        }
    }

    record Result(boolean tags,
        boolean architecture,
        boolean digest,
        boolean download,
        Candidate candidate,
        String failure) {}

    // 一个查询仅为一个仓库申请匿名 pull 令牌，不跨请求或主机复用。
    private final class Session {

        final String host;
        final String path;
        final String repository;
        final Transport transport;
        final String downloadHost;
        String token;

        Session(String host,
            String repository,
            Transport transport,
            String downloadHost) {
            this.host = host;
            this.repository = repository;
            this.path = "https://" + host + "/v2/" + repository + "/";
            this.transport = transport;
            this.downloadHost = downloadHost;
        }

        byte[] get(String resource, boolean sample) {
            return ok(read(resource, sample));
        }

        Reply read(String resource, boolean sample) {
            String url = path + resource;
            Reply reply = request(url, token, transport, sample);
            if (reply.status() == 401 && token == null) {
                Matcher realm = REALM.matcher(reply.challenge() == null ? "" : reply.challenge());
                if (!realm.find() || realm.group(1).contains("..")) throw TrustedToolImages.rejected(401);
                String issuer = realm.group(1);
                String extra = transport.managed()
                    ? null
                    : approved == null
                      ? null
                      : approved.authHost(host);
                boolean hub =
                    !transport.managed() &&
                    host.equals("registry-1.docker.io") &&
                    issuer.equals("https://auth.docker.io/token");
                if (!issuer.startsWith("https://" + host + "/") &&
                    !hub &&
                    (extra == null ||
                        !issuer.startsWith("https://" + extra + "/"))) throw TrustedToolImages.rejected(401);
                String auth =
                    issuer +
                    "?service=" +
                    (hub ? "registry.docker.io" : host) +
                    "&scope=repository:" +
                    repository +
                    ":pull";
                JsonNode credentials = json(ok(request(auth, null, transport, false)));
                token = credentials
                    .path("token")
                    .asText(credentials.path("access_token").asText(""));
                if (token.length() > 16384 ||
                    !token.matches("[A-Za-z0-9._~+/=-]+(?:,[A-Za-z0-9._~+/=-]+)?")) throw TrustedToolImages.rejected(401);
                reply = request(url, token, transport, sample);
            }
            // 仅允许摘要固定的配置文件或镜像层跳一次指定 CDN。绝不携带仓库令牌。
            if (resource.startsWith("blobs/") &&
                (reply.status() == 307 || reply.status() == 302)) {
                String next = reply.location();
                if (next == null) throw TrustedToolImages.rejected(307);
                boolean hub =
                    !transport.managed() &&
                    host.equals("registry-1.docker.io") &&
                    (next.startsWith("https://production.cloudflare.docker.com/") ||
                        next.startsWith("https://production.cloudfront.docker.com/"));
                boolean mcr =
                    !transport.managed() &&
                    host.equals("mcr.microsoft.com") &&
                    next.matches("https://[a-z0-9-]{1,63}[.]data[.]mcr[.]microsoft[.]com/.*");
                if (!hub &&
                    !mcr &&
                    (downloadHost == null ||
                        !next.startsWith("https://" + downloadHost + "/"))) throw TrustedToolImages.rejected(307);
                reply = request(next, null, transport, sample);
            }
            return reply;
        }
    }

    // 每次读取都从上次成功的站点继续。切换只重试失败的资源，已选定的摘要始终不变。
    private final class RoutedRead {

        private final List<MirrorCatalog.Endpoint> backups;
        private final long deadline;
        private Session session;
        private int next;

        RoutedRead(Session session, List<MirrorCatalog.Endpoint> backups) {
            this.session = session;
            this.backups = backups;
            this.deadline =
                session.transport.deadline() + TimeUnit.SECONDS.toNanos(16);
        }

        Reply read(String resource) {
            while (true) {
                try {
                    Reply reply = session.read(resource, false);
                    if (reply.status() == 408 ||
                        reply.status() == 429 ||
                        reply.status() >= 500) throw TrustedToolImages.rejected(reply.status());
                    return reply;
                } catch (BuildException failure) {
                    if (next >= backups.size() ||
                        Thread.currentThread().isInterrupted() ||
                        !TrustedToolImages.transientFailure(failure)) throw failure;
                    long now = System.nanoTime();
                    long share = (deadline - now) / (backups.size() - next);
                    if (share <= 0) throw failure;
                    MirrorCatalog.Endpoint backup = backups.get(next++);
                    log.info("镜像站 {} 临时不可用，转到 {}，原因 {}",
                        session.host,
                        backup.host(),
                        failure.getErrorCode());
                    session = new Session(backup.host(),
                        session.repository,
                        new Transport(session.transport.proxy(),
                            backup.managed(),
                            now + share),
                        backup.cdn());
                }
            }
        }

        byte[] get(String resource) {
            return ok(read(resource));
        }
    }

    // 标签只解析一次，按目标架构选择唯一清单，再核对配置中的实际架构。
    String pinTag(List<MirrorCatalog.Endpoint> sites,
        String repository,
        String tag,
        String platform,
        Proxy proxy) {
        MirrorCatalog.Endpoint first = sites.getFirst();
        RoutedRead reader = new RoutedRead(new Session(first.host(),
                repository,
                new Transport(proxy,
                    first.managed(),
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(12)),
                first.cdn()),
            sites.subList(1, sites.size()));
        try {
            Reply reply = reader.read("manifests/" + tag);
            if (reply.status() == 404 || reply.status() == 410) throw new BuildException(BuildErrorCode.BUILD_IMAGE_TAG_MISSING);
            byte[] body = ok(reply);
            JsonNode manifest = json(body);
            String digest = sha256(body);
            boolean indexed = manifest.has("manifests");
            if (indexed) {
                if (manifest.path("schemaVersion").asInt() != 2 ||
                    !manifest.get("manifests").isArray() ||
                    manifest.has("layers")) throw invalid();
                JsonNode match = null;
                for (JsonNode item : manifest.get("manifests")) {
                    if (!matchesPlatform(item.path("platform"), platform)) continue;
                    if (match != null &&
                        !descriptor(match).equals(descriptor(item))) throw invalid();
                    match = item;
                }
                if (match == null) throw new BuildException(BuildErrorCode.BUILD_IMAGE_PLATFORM_MISSING);
                digest = descriptor(match);
                manifest = verified(reader.get("manifests/" + digest), digest);
            }
            if (manifest.path("schemaVersion").asInt() != 2 ||
                manifest.has("manifests") ||
                !manifest.path("layers").isArray()) throw invalid();
            for (JsonNode layer : manifest.get("layers")) descriptor(layer);
            String config = descriptor(manifest.path("config"));
            JsonNode meta = verified(reader.get("blobs/" + config), config);
            if (!matchesPlatform(meta, platform)) {
                if (indexed) throw invalid();
                throw new BuildException(BuildErrorCode.BUILD_IMAGE_PLATFORM_MISSING);
            }
            return digest;
        } catch (BuildException failure) {
            if (BuildErrorCode.TOOLCHAIN_DATA.getCode().equals(failure.getErrorCode())) throw new BuildException(BuildErrorCode.BUILD_IMAGE_MANIFEST_INVALID,
                failure);
            throw failure;
        }
    }

    private static boolean matchesPlatform(JsonNode metadata, String platform) {
        String variant = metadata.path("variant").asText("");
        return ("linux".equals(metadata.path("os").asText()) &&
            platform.equals("linux/" + metadata.path("architecture").asText()) &&
            (variant.isEmpty() ||
                ("linux/arm64".equals(platform) && "v8".equals(variant))));
    }

    private JsonNode listing(RoutedRead route) {
        JsonNode listing = json(route.get("tags/list"));
        if (!route.session.repository.equals(listing.path("name").asText()) ||
            !listing.path("tags").isArray() ||
            listing.path("tags").isEmpty()) throw invalid();
        return listing;
    }

    private Stream<Tag> tags(JsonNode listing,
        String template,
        List<ToolRequirement> rules) {
        String primary = TrustedToolImages.tool(template);
        return StreamSupport.stream(listing.get("tags").spliterator(), false)
            .filter(JsonNode::isTextual)
            .map(JsonNode::asText)
            .map(name ->
                new Tag(name, TrustedToolImages.tagVersions(template, name)))
            .filter(t ->
                    t.versions() != null &&
                    rules
                        .stream()
                        .allMatch(r ->
                                !t.versions().containsKey(r.tool()) ||
                                ToolVersions.matches(t.versions().get(r.tool()),
                                    r.constraint())))
            .sorted(Comparator.comparing((Tag t) -> t.versions().get(primary),
                    ToolVersions::compare)
                    .reversed()
                    .thenComparingInt(t -> t.name().length())
                    .thenComparing(Tag::name));
    }

    private record Query(MirrorCatalog.Endpoint endpoint,
        String template,
        List<ToolRequirement> rules,
        Proxy proxy) {}

    private static final ThreadLocal<
        Map<Query, Map<String, List<Candidate>>>
    > DIRECTORY = new ThreadLocal<>();

    /** 两个架构共用本次查询结果，退出即清空。仓库令牌只保留在单次读取会话中。 */
    static <T> T withDirectory(Supplier<T> action) {
        DIRECTORY.set(new HashMap<>());
        try {
            return action.get();
        } finally {
            DIRECTORY.remove();
        }
    }

    List<Candidate> directory(MirrorCatalog.Endpoint endpoint,
        String template,
        String platform,
        List<ToolRequirement> rules,
        Proxy proxy) {
        Query query = new Query(endpoint, template, List.copyOf(rules), proxy);
        Map<Query, Map<String, List<Candidate>>> batch = DIRECTORY.get();
        Map<String, List<Candidate>> rows =
            batch == null
                ? scan(query)
                : batch.computeIfAbsent(query, this::scan);
        return List.copyOf(rows.getOrDefault(platform, List.of()));
    }

    // 先给不同版本系列保留名额，再填充同系列的发行变体。每个变体只保留满足约束的最新补丁。
    private static List<Tag> samples(String primary, List<Tag> sorted) {
        Map<String, Map<String, Tag>> series = new LinkedHashMap<>();
        for (Tag tag : sorted) {
            String version = tag.versions().get(primary);
            String key = switch (primary) {
                case "node", "gcc" -> version.split("[.]")[0];
                default -> version.replaceFirst("^([0-9]+[.][0-9]+)[.].*",
                    "$1");
            };
            if (series.size() == ("node".equals(primary) ? 6 : 4) &&
                !series.containsKey(key)) break;
            series
                .computeIfAbsent(key, k -> new LinkedHashMap<>())
                .putIfAbsent(tag.name().substring(version.length()), tag);
        }
        List<Tag> selected = new ArrayList<>();
        for (Map<String, Tag> group : series.values())
            selected.add(group.values().iterator().next());
        for (int round = 1; selected.size() < 24; round++) {
            int before = selected.size();
            for (Map<String, Tag> group : series.values()) {
                if (selected.size() == 24) break;
                group
                    .values()
                    .stream()
                    .skip(round)
                    .findFirst()
                    .ifPresent(selected::add);
            }
            if (before == selected.size()) break;
        }
        return sorted.stream().filter(selected::contains).toList();
    }

    /** 后台同步仅读取标签和 OCI 索引。预览和站点探测仍由 check 核验子清单、配置等内容。 */
    private Map<String, List<Candidate>> scan(Query query) {
        String image = TrustedToolImages.repository(query.template());
        if (image == null || !image.startsWith("docker.io/")) throw new BuildException(BuildErrorCode.TOOLCHAIN_REQUIREMENT);
        MirrorCatalog.Endpoint endpoint = query.endpoint();
        Transport transport = new Transport(query.proxy(),
            endpoint.managed(),
            System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
        RoutedRead session = new RoutedRead(new Session(endpoint.host(),
                image.substring("docker.io/".length()),
                transport,
                endpoint.cdn()),
            endpoint.fallbacks());
        List<Tag> sorted = tags(listing(session),
            query.template(),
            query.rules())
            .distinct()
            .toList();
        Map<String, List<Candidate>> results = new HashMap<>();
        for (Tag tag : samples(TrustedToolImages.tool(query.template()),
            sorted)) {
            Reply reply = session.read("manifests/" + tag.name());
            if (reply.status() == 404 || reply.status() == 410) continue;
            JsonNode index = json(ok(reply));
            if (index.path("schemaVersion").asInt() != 2) throw invalid();
            // 旧的单平台清单不提供可核对架构的子描述符。
            if (!index.has("manifests") && index.path("layers").isArray()) continue;
            if (!index.path("manifests").isArray()) throw invalid();
            Map<String, String> platforms = new HashMap<>();
            for (JsonNode child : index.get("manifests")) {
                JsonNode target = child.path("platform");
                String arch = target.path("architecture").asText();
                if (!"linux".equals(target.path("os").asText()) ||
                    !("amd64".equals(arch) || "arm64".equals(arch))) continue;
                String variant = target.path("variant").asText("");
                if (!variant.isEmpty() &&
                    !("arm64".equals(arch) && "v8".equals(variant))) continue;
                String digest = descriptor(child);
                String old = platforms.putIfAbsent("linux/" + arch, digest);
                if (old != null && !old.equals(digest)) throw invalid();
            }
            platforms.forEach((platform, digest) ->
                results
                    .computeIfAbsent(platform, k -> new ArrayList<>())
                    .add(new Candidate(image + "@" + digest,
                            tag.name(),
                            tag.versions())));
        }
        return results;
    }

    Result check(String host,
        String downloadHost,
        String template,
        String platform,
        List<ToolRequirement> rules,
        Proxy proxy,
        boolean probe) {
        return check(host,
            downloadHost,
            template,
            platform,
            rules,
            new Transport(proxy, false),
            List.of(),
            probe);
    }

    /** 对管理员在平台登记的站点，强制每次请求都走公网直连。 */
    Result checkPublic(String host,
        String downloadHost,
        String template,
        String platform,
        List<ToolRequirement> rules,
        Proxy proxy,
        boolean probe) {
        return check(host,
            downloadHost,
            template,
            platform,
            rules,
            new Transport(proxy, true),
            List.of(),
            probe);
    }

    // 只给已部署的主备对切换能力。手动探测始终测试所选站点本身。
    Result checkSites(MirrorCatalog.Endpoint endpoint,
        String template,
        String platform,
        List<ToolRequirement> rules,
        Proxy proxy) {
        return check(endpoint.host(),
            endpoint.cdn(),
            template,
            platform,
            rules,
            new Transport(proxy,
                false,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(30)),
            endpoint.fallbacks(),
            false);
    }

    private Result check(String host,
        String downloadHost,
        String template,
        String platform,
        List<ToolRequirement> rules,
        Transport transport,
        List<MirrorCatalog.Endpoint> backups,
        boolean probe) {
        boolean tags = false,
            architecture = false,
            digest = false;
        try {
            String image = TrustedToolImages.repository(template);
            if (image == null || !image.startsWith("docker.io/")) throw new BuildException(BuildErrorCode.TOOLCHAIN_REQUIREMENT);
            String repo = image.substring("docker.io/".length());
            RoutedRead reader = new RoutedRead(new Session(host, repo, transport, downloadHost),
                backups);
            JsonNode listing = listing(reader);
            tags = true;
            List<Tag> sorted = tags(listing, template, rules).limit(5).toList();
            for (Tag tag : sorted) {
                JsonNode index = json(reader.get("manifests/" + tag.name()));
                if (index.path("schemaVersion").asInt() != 2 ||
                    !index.path("manifests").isArray()) throw invalid();
                for (JsonNode child : index.path("manifests")) {
                    JsonNode target = child.path("platform");
                    if (!"linux".equals(target.path("os").asText()) ||
                        !platform.equals("linux/" + target.path("architecture").asText())) continue;
                    architecture = true;
                    String sha = descriptor(child);
                    JsonNode manifest = verified(reader.get("manifests/" + sha),
                        sha);
                    if (manifest.path("schemaVersion").asInt() != 2 ||
                        !manifest.path("layers").isArray() ||
                        manifest.path("layers").isEmpty()) throw invalid();
                    String config = descriptor(manifest.path("config"));
                    digest = true;
                    JsonNode meta = verified(reader.get("blobs/" + config),
                        config);
                    if (!"linux".equals(meta.path("os").asText()) ||
                        !platform.equals("linux/" + meta.path("architecture").asText())) throw invalid();
                    if (probe) probeLayer(reader.session,
                        manifest.get("layers"));
                    return new Result(true,
                        true,
                        true,
                        true,
                        new Candidate(image + "@" + sha,
                            tag.name(),
                            tag.versions()),
                        null);
                }
            }
            throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
        } catch (BuildException failure) {
            if (!probe) throw failure;
            return new Result(tags,
                architecture,
                digest,
                false,
                null,
                failure.getMessage());
        }
    }

    // 启用前额外测试真实层下载，优先完整核验最小层。大层只做有界试读，完整核验由 Docker 拉取时执行。
    private void probeLayer(Session session, JsonNode layers) {
        JsonNode layer = StreamSupport.stream(layers.spliterator(), false)
            .filter(n ->
                    n.path("size").canConvertToLong() &&
                    n.path("size").asLong() > 0)
            .min(Comparator.comparingLong(n -> n.get("size").asLong()))
            .orElseThrow(RegistryIndex::invalid);
        String sha = descriptor(layer);
        long size = layer.get("size").asLong();
        boolean sample = size > LIMIT;
        byte[] body = session.get("blobs/" + sha, sample);
        if (sample) {
            if (body.length != SAMPLE) throw invalid();
        } else {
            if (body.length != size) throw invalid();
            verifyDigest(body, sha);
        }
    }

    private static final int SAMPLE = 65536;

    private static String descriptor(JsonNode node) {
        String value = node.path("digest").asText("");
        if (!value.matches("sha256:[a-f0-9]{64}")) throw invalid();
        return value;
    }

    private JsonNode verified(byte[] body, String expected) {
        verifyDigest(body, expected);
        return json(body);
    }

    private static void verifyDigest(byte[] body, String expected) {
        if (!expected.equals(sha256(body))) throw invalid();
    }

    private static String sha256(byte[] body) {
        try {
            return ("sha256:" +
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private JsonNode json(byte[] body) {
        try {
            JsonNode data = mapper.readTree(body);
            if (data == null || !data.isObject()) throw invalid();
            return data;
        } catch (IOException failure) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_DATA, failure);
        }
    }

    private static BuildException invalid() {
        return new BuildException(BuildErrorCode.TOOLCHAIN_DATA);
    }

    private static byte[] ok(Reply reply) {
        if (reply.status() != 200) throw TrustedToolImages.rejected(reply.status());
        return reply.body();
    }

    private Reply request(String url,
        String token,
        Transport transport,
        boolean sample) {
        try {
            Reply r = fetch(url, token, transport, sample);
            if (r.status() != 502 && r.status() != 503 && r.status() != 504) return r;
        } catch (BuildException ex) {
            if (!TrustedToolImages.transientFailure(ex)) throw ex;
        }
        return fetch(url, token, transport, sample);
    }

    // 读取超时只约束一次阻塞，目录还要限制持续小块返回的总时长。
    private byte[] readResponse(InputStream input,
        Transport transport) throws IOException {
        if (transport.deadline() == 0) return input.readNBytes(LIMIT + 1);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] chunk = new byte[16384];
        int size;
        while ((size = input.read(chunk)) != -1) {
            transport.timeout(8000);
            if (body.size() + size > LIMIT) throw invalid();
            body.write(chunk, 0, size);
        }
        return body.toByteArray();
    }

    Reply fetch(String url, String token, Transport transport, boolean sample) {
        HttpsURLConnection connection = null;
        try {
            transport.timeout(5000);
            URI target = URI.create(url);
            connection = transport.managed()
                ? PublicMirrorSockets.openToolchain(target, transport.proxy())
                : (HttpsURLConnection) target
                      .toURL()
                      .openConnection(transport.proxy());
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(transport.timeout(5000));
            connection.setReadTimeout(transport.timeout(8000));
            connection.setRequestProperty("Accept",
                sample ? "application/octet-stream" : MEDIA);
            if (sample) connection.setRequestProperty("Range",
                "bytes=0-" + (SAMPLE - 1));
            if (token != null) connection.setRequestProperty("Authorization",
                "Bearer " + token);
            int status = connection.getResponseCode();
            if (sample && (status == 200 || status == 206)) {
                if (status == 206 &&
                    !String.valueOf(connection.getHeaderField("Content-Range")).startsWith("bytes 0-" + (SAMPLE - 1) + "/")) throw invalid();
                if (status == 200 && connection.getContentLengthLong() <= LIMIT) throw invalid();
                try (InputStream input = connection.getInputStream()) {
                    return new Reply(200, null, null, input.readNBytes(SAMPLE));
                }
            }
            if (status != 200) return new Reply(status,
                connection.getHeaderField("WWW-Authenticate"),
                connection.getHeaderField("Location"),
                null);
            if (connection.getContentLengthLong() > LIMIT) throw invalid();
            try (InputStream input = connection.getInputStream()) {
                byte[] body = readResponse(input, transport);
                if (body.length > LIMIT) throw invalid();
                String digest = connection.getHeaderField("Docker-Content-Digest");
                if (digest != null) verifyDigest(body, digest);
                return new Reply(200, null, null, body);
            }
        } catch (SocketTimeoutException ex) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_TIMEOUT, ex);
        } catch (UnknownHostException ex) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_DNS, ex);
        } catch (SSLException ex) {
            throw new BuildException(BuildErrorCode.TOOLCHAIN_TLS, ex);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        } catch (IOException ex) {
            if (String.valueOf(ex.getMessage()).contains(" 407 ")) throw TrustedToolImages.rejected(407);
            throw new BuildException(BuildErrorCode.TOOLCHAIN_CONNECT, ex);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
