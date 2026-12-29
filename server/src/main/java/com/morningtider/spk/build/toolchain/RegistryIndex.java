package com.morningtider.spk.build.toolchain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.PublicMirrorSockets;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.toolchain.TrustedToolImages.Candidate;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import org.springframework.stereotype.Component;

/** 只读 OCI 分发接口。使用已登记的站点和固定仓库，查询请求不能附加任意地址。 */
@Component
public class RegistryIndex {

    private static final String MEDIA =
        "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json, application/json";
    private static final Pattern REALM = Pattern.compile("(?i)^Bearer\\s+realm=\"(https://[a-z0-9.-]+/[a-z0-9_./-]+)\"");
    private static final int LIMIT = 8 * 1024 * 1024;

    @Resource
    private ObjectMapper mapper;

    record Reply(int status, String challenge, String location, byte[] body) {}

    record Tag(String name, Map<String, String> versions) {}

    // 目录、令牌、配置文件和镜像层下载共用同一出口约束。
    record Transport(Proxy proxy, boolean managed) {}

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

        byte[] get(String resource) {
            return get(resource, false);
        }

        byte[] get(String resource, boolean sample) {
            String url = path + resource;
            Reply reply = request(url, token, transport, sample);
            if (reply.status() == 401 && token == null) {
                Matcher realm = REALM.matcher(reply.challenge() == null ? "" : reply.challenge());
                if (!realm.find() ||
                    !realm.group(1).startsWith("https://" + host + "/") ||
                    realm.group(1).contains("..")) throw TrustedToolImages.rejected(401);
                String auth =
                    realm.group(1) +
                    "?service=" +
                    host +
                    "&scope=repository:" +
                    repository +
                    ":pull";
                JsonNode credentials = json(ok(request(auth, null, transport, false)));
                token = credentials
                    .path("token")
                    .asText(credentials.path("access_token").asText(""));
                if (token.length() > 16384 ||
                    !token.matches("[A-Za-z0-9._~+/=-]+")) throw TrustedToolImages.rejected(401);
                reply = request(url, token, transport, sample);
            }
            // 仅允许摘要固定的配置文件或镜像层跳一次指定 CDN。绝不携带仓库令牌。
            if (resource.startsWith("blobs/") &&
                (reply.status() == 307 || reply.status() == 302)) {
                String next = reply.location();
                if (next == null ||
                    downloadHost == null ||
                    !next.startsWith("https://" + downloadHost + "/")) throw TrustedToolImages.rejected(307);
                reply = request(next, null, transport, sample);
            }
            return ok(reply);
        }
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
            probe);
    }

    private Result check(String host,
        String downloadHost,
        String template,
        String platform,
        List<ToolRequirement> rules,
        Transport transport,
        boolean probe) {
        boolean tags = false,
            architecture = false,
            digest = false;
        try {
            String image = TrustedToolImages.repository(template);
            if (image == null || !image.startsWith("docker.io/")) throw new BuildException(BuildErrorCode.TOOLCHAIN_REQUIREMENT);
            String repo = image.substring("docker.io/".length());
            Session session = new Session(host, repo, transport, downloadHost);
            JsonNode listing = json(session.get("tags/list"));
            if (!repo.equals(listing.path("name").asText()) ||
                !listing.path("tags").isArray() ||
                listing.path("tags").isEmpty()) throw invalid();
            tags = true;
            String primary = TrustedToolImages.tool(template);
            List<Tag> sorted = StreamSupport.stream(listing.get("tags").spliterator(),
                false)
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
                        .thenComparing(Tag::name))
                .limit(5)
                .toList();
            for (Tag tag : sorted) {
                JsonNode index = json(session.get("manifests/" + tag.name()));
                if (index.path("schemaVersion").asInt() != 2 ||
                    !index.path("manifests").isArray()) throw invalid();
                for (JsonNode child : index.path("manifests")) {
                    JsonNode target = child.path("platform");
                    if (!"linux".equals(target.path("os").asText()) ||
                        !platform.equals("linux/" + target.path("architecture").asText())) continue;
                    architecture = true;
                    String sha = descriptor(child);
                    JsonNode manifest = verified(session.get("manifests/" + sha),
                        sha);
                    if (manifest.path("schemaVersion").asInt() != 2 ||
                        !manifest.path("layers").isArray() ||
                        manifest.path("layers").isEmpty()) throw invalid();
                    String config = descriptor(manifest.path("config"));
                    digest = true;
                    JsonNode meta = verified(session.get("blobs/" + config),
                        config);
                    if (!"linux".equals(meta.path("os").asText()) ||
                        !platform.equals("linux/" + meta.path("architecture").asText())) throw invalid();
                    if (probe) probeLayer(session, manifest.get("layers"));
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
        try {
            if (!expected.equals("sha256:" +
                        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)))) throw invalid();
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

    Reply fetch(String url, String token, Transport transport, boolean sample) {
        HttpsURLConnection connection = null;
        try {
            URI target = URI.create(url);
            connection = transport.managed()
                ? PublicMirrorSockets.openToolchain(target, transport.proxy())
                : (HttpsURLConnection) target
                      .toURL()
                      .openConnection(transport.proxy());
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(8000);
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
                byte[] body = input.readNBytes(LIMIT + 1);
                if (body.length > LIMIT) throw invalid();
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
