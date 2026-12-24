package com.morningtider.spk.source.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.repository.vo.DsmExternalPackageVo;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.Feed;
import jakarta.annotation.Resource;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 仅选择可直连的公开条目，原样保留被选中套件的全部目录展示信息。
 */
@Component
public class PublicFeedParser {

    public static final Pattern PACKAGE_ID = Pattern.compile("[A-Za-z0-9_.-]{1,128}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-fA-F]{32}");
    static final Pattern PRIVATE_KEY = Pattern.compile("(?i)(?:.*(?:token|secret|password|credential|authorization|signature|session|cookie|ticket|api[_-]?key|access[_-]?key).*|key|sig|auth|pwd|pass|x-amz-.*|x-goog-.*)");
    private static final Pattern BAD_SCHEME = Pattern.compile("(?i)^(?:javascript|data|vbscript|file):");
    private static final Pattern LINK_PARAM = Pattern.compile("(?i)(?:id|name|package|pkg|spk|version|v|arch|build|file|filename|download|redirect|platform|model|dsm|major|minor|language|unique|channel|package_update_channel|os|type|path|action|format|lang)=(?:[a-z0-9._~+/-]|%2b|%2f|%20){0,512}");

    @Resource
    private ExternalCatalogClient client;

    /** 原始条目数包含被排除的条目，便于管理员核对来源。 */
    public record Directory(List<DsmExternalPackageVo> items,
        int total,
        int invalidDigests,
        int invalidLinks) {}

    private static final String INVALID_DIGEST = "缺少有效 MD5";
    private static final String INVALID_LINK = "下载地址或参数不允许";

    /**
     * 解析一次请求的目录，隔离不适用的单条记录。
     *
     * @param feed 已授权来源
     * @param entries 标准或经规则映射的条目
     * @return 可供直接下载的条目
     */
    public Directory parse(Feed feed, JsonNode entries) {
        return parse(feed, entries, DsmTarget.DEFAULT);
    }

    Directory parse(Feed feed, JsonNode entries, DsmTarget target) {
        if (!entries.isArray() || entries.size() > 2000) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID);
        }
        List<DsmExternalPackageVo> items = new ArrayList<>();
        URI origin = URI.create(feed.url());
        int invalidDigests = 0;
        int invalidLinks = 0;
        for (JsonNode entry : entries) {
            String reason = rejection(entry, origin, target, feed.firmware());
            if (reason == null) items.add(new DsmExternalPackageVo(entry));
            else if (INVALID_DIGEST.equals(reason)) invalidDigests++;
            else if (INVALID_LINK.equals(reason)) invalidLinks++;
        }
        return new Directory(List.copyOf(items),
            entries.size(),
            invalidDigests,
            invalidLinks);
    }

    String rejection(JsonNode entry, URI origin) {
        return rejection(entry, origin, DsmTarget.DEFAULT, "");
    }

    private String rejection(JsonNode entry,
        URI origin,
        DsmTarget target,
        String firmware) {
        String id = entry.path("package").asText("");
        String version = entry.path("version").asText("");
        String md5 = entry.path("md5").asText("");
        String checksum = entry.path("checksum").asText("");
        String arch = entry.path("arch").asText("");
        String beta = entry.path("beta").asText("").toLowerCase(Locale.ROOT);
        if (!entry.path("package").isTextual() ||
            !PACKAGE_ID.matcher(id).matches()) return "套件 ID 无效";
        if (version.length() > 255 || !SpkVersion.isNumeric(version)) return "版本无效";
        if (!validSize(entry.path("size"))) return "大小无效";
        if (List.of("yes", "1", "true").contains(beta)) return "测试版本";
        if (!DsmCompatibility.matches(Map.of("arch",
                    arch.isBlank() ? "noarch" : arch,
                    "model",
                    entry.path("model").asText(""),
                    "exclude_model",
                    entry.path("exclude_model").asText(""),
                    "exclude_arch",
                    entry.path("exclude_arch").asText(""),
                    "os_min_ver",
                    entry.path("os_min_ver").asText("").isBlank()
                        ? "7.0-40000"
                        : entry.path("os_min_ver").asText(),
                    "os_max_ver",
                    entry.path("os_max_ver").asText("")),
                firmware,
                target)) return "架构或机型不兼容";
        if (!DIGEST.matcher(md5.isBlank() ? checksum : md5).matches()) return INVALID_DIGEST;
        try {
            URI uri = URI.create(entry.path("link").asText(""));
            if (uri.toASCIIString().length() > 2048 ||
                !client.publicDownload(origin, uri)) return INVALID_LINK;
            if (uri.getRawQuery() != null) {
                if (uri.getQuery().contains("//")) return INVALID_LINK;
                for (String parameter : uri.getRawQuery().split("&")) {
                    if (!LINK_PARAM.matcher(parameter).matches()) return INVALID_LINK;
                }
            }
            return publicFields(entry, 0) ? null : "含非公开字段";
        } catch (IllegalArgumentException invalid) {
            return INVALID_LINK;
        }
    }

    private boolean validSize(JsonNode value) {
        return ((value.isIntegralNumber() &&
                value.canConvertToLong() &&
                value.longValue() > 0) ||
            (value.isTextual() &&
                value.textValue().matches("[0-9]{1,19}") &&
                value.asLong(-1) > 0));
    }

    /**
     * 检查目录地址或条目中的链接是否带有私有查询字段。
     *
     * @param uri 需要检查的地址
     * @return 包含已知凭证字段时返回 true
     */
    public static boolean privateLink(URI uri) {
        if (uri.getRawUserInfo() != null) return true;
        String query = uri.getQuery();
        if (query != null) {
            for (String parameter : query.split("[&;]")) {
                if (PRIVATE_KEY.matcher(parameter.split("=", 2)[0]).matches()) return true;
            }
        }
        return false;
    }

    /** 拒绝非公开字段和带凭证的链接，避免改写后再公开有歧义的条目。 */
    private boolean publicFields(JsonNode node, int depth) {
        if (depth > 12) return false;
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                if (PRIVATE_KEY.matcher(property.getKey()).matches()) return false;
            }
        }
        if (node.isTextual()) {
            String value = node.asText().strip();
            if (BAD_SCHEME.matcher(value).find()) return false;
            if (value.regionMatches(true, 0, "https://", 0, 8) ||
                value.regionMatches(true, 0, "http://", 0, 7) ||
                value.startsWith("//")) {
                URI url = URI.create(value.split("\\s+", 2)[0]);
                if (privateLink(url)) return false;
            }
        }
        for (JsonNode child : node) {
            if (!publicFields(child, depth + 1)) return false;
        }
        return true;
    }
}
