package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.GitForgeCatalog;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 仅接收发行仓库内的附件；缺少独立摘要的文件只能预览。 */
@Component
class ForgeAssets {

    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    private static final String MARKER = "forge:";

    @Resource
    private ForgeHttp http;

    @Resource
    private GitForgeCatalog catalog;

    private record Link(URI uri, JsonNode metadata) {}

    private static boolean allowed(String root,
        String tag,
        String name,
        URI uri,
        GitForge protocol) {
        if (!name.matches("[A-Za-z0-9_][A-Za-z0-9_+.-]{0,239}") ||
            !uri.normalize().equals(uri) ||
            !uri.toString().startsWith(root + "/") ||
            uri.getRawQuery() != null ||
            uri.getRawFragment() != null) return false;
        String tail = uri.toString().substring(root.length());
        if (protocol == GitForge.GITLAB) return (tail.equals("/-/releases/" + tag + "/downloads/" + name) ||
            tail.matches("/(?:-/)?uploads/[a-fA-F0-9]{16,64}/" + Pattern.quote(name)) ||
            tail.matches("/-/packages/generic/[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.+-]+/" +
                    Pattern.quote(name)));
        return ((protocol == GitForge.FORGEJO || protocol == GitForge.GITEE) &&
            tail.equals("/releases/download/" + tag + "/" + name));
    }

    private Map<String, Link> links(GitForge protocol,
        String root,
        String tag,
        JsonNode assets) {
        Map<String, Link> result = new LinkedHashMap<>();
        JsonNode list =
            protocol == GitForge.GITLAB ? assets.path("links") : assets;
        List<String> fields =
            protocol == GitForge.GITLAB
                ? List.of("url", "direct_asset_url")
                : List.of("browser_download_url");
        for (JsonNode item : list) {
            // 一个附件可能同时有任务地址和同仓库发行地址。保留原来能用的地址，每项只选一次。
            for (String field : fields) {
                String url = item.path(field).asText("");
                if (url.isBlank()) continue;
                String name =
                    protocol == GitForge.GITLAB
                        ? url.substring(url.lastIndexOf('/') + 1)
                        : item.path("name").asText("");
                URI uri;
                try {
                    uri = URI.create(url);
                } catch (IllegalArgumentException invalidLink) {
                    continue;
                }
                if (!allowed(root, tag, name, uri, protocol)) continue;
                if (result.size() >= 100 ||
                    result.putIfAbsent(name, new Link(uri, item)) != null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ASSET_AMBIGUOUS);
                break;
            }
        }
        return result;
    }

    List<UpstreamAssetDto> read(GitForge protocol,
        String repository,
        String tag,
        JsonNode assets) {
        String root =
            GitForge.origin(URI.create(repository)) + GitForge.path(repository);
        Map<String, Link> links = links(protocol, root, tag, assets);
        List<UpstreamAssetDto> result = new ArrayList<>();
        long started = System.nanoTime();
        for (Map.Entry<String, Link> entry : links.entrySet()) {
            if (System.nanoTime() - started > Duration.ofSeconds(30).toNanos()) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
            String name = entry.getKey();
            if (name.endsWith(".sha256")) continue;
            Link link = entry.getValue();
            JsonNode item = link.metadata();
            long size = item
                .path("size")
                .asLong(item.path("size_bytes").asLong(-1));
            String digest = item
                .path("digest")
                .asText(item.path("sha256").asText(""));
            if (!digest.matches("(?:sha256:)?[a-fA-F0-9]{64}")) digest = "";
            Link companion = links.get(name + ".sha256");
            if (digest.isEmpty() && companion != null) {
                try {
                    String text = http.checksum(companion.uri());
                    if (text.matches("[a-fA-F0-9]{64}(?:[ \\t]+[*]?" +
                                Pattern.quote(name) +
                                ")?")) digest = text.substring(0, 64);
                } catch (IOException unavailable) {
                    // 保留未核验状态，绝不通过附件本身反算期望摘要。
                }
            }
            if (size <= 0 && !digest.isEmpty()) {
                try {
                    size = http.size(link.uri());
                } catch (IOException unavailable) {
                    size = -1;
                }
            }
            String checksum = digest.isEmpty()
                ? null
                : "sha256:" +
                  digest.replaceFirst("^sha256:", "").toLowerCase(Locale.ROOT);
            if (size <= 0 || size > MAX_BYTES) checksum = null;
            result.add(new UpstreamAssetDto(name,
                    Math.max(0, size),
                    checksum,
                    link.uri().toString(),
                    MARKER +
                        protocol +
                        "|" +
                        root +
                        "|" +
                        tag +
                        "|" +
                        item.path("id").asText("") +
                        "|" +
                        item.path("updated_at").asText("")));
        }
        return List.copyOf(result);
    }

    static boolean managed(UpstreamAssetDto asset) {
        return asset.revision() != null && asset.revision().startsWith(MARKER);
    }

    void download(UpstreamAssetDto asset, Path target) throws IOException {
        URI uri = URI.create(asset.downloadUrl());
        ForgeOriginDto selected = catalog.resolve(GitForge.origin(uri));
        String[] revision = asset.revision().split("[|]", 4);
        if (revision.length != 4 ||
            !revision[0].equals(MARKER + selected.provider()) ||
            !revision[1].startsWith(selected.origin() + "/") ||
            !allowed(revision[1],
                revision[2],
                asset.name(),
                uri,
                GitForge.valueOf(selected.provider())) ||
            asset.size() <= 0 ||
            asset.size() > MAX_BYTES ||
            asset.digest() == null ||
            !asset.digest().matches("sha256:[a-f0-9]{64}")) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_CHANGED);
        http.download(asset, target);
    }
}
