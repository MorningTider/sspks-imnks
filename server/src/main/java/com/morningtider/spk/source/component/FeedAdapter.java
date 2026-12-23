package com.morningtider.spk.source.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.FeedAdapterDto;
import com.morningtider.spk.source.dto.FeedProbeDto;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.Feed;
import com.morningtider.spk.source.service.ExternalCatalogService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 只读取公开目录。通过相同的请求和解析路径执行草稿测试及正式聚合。
 * 原生 DSM 条目不做字段重写，非标准目录只映射明确指定的字段。
 */
@Component
public class FeedAdapter {

    private static final Set<String> FIELDS = Set.of("package",
        "version",
        "link",
        "size",
        "md5",
        "checksum",
        "arch",
        "beta",
        "dname",
        "maintainer",
        "maintainer_url",
        "distributor",
        "distributor_url",
        "desc",
        "changelog",
        "thumbnail",
        "download_count",
        "os_min_ver",
        "os_max_ver");
    private static final Pattern POINTER = Pattern.compile("(?:/[a-zA-Z0-9_.~-]{1,48}){1,8}");
    private static final Pattern CSS = Pattern.compile("[a-zA-Z0-9_.#-]{1,60}(?: [a-zA-Z0-9_.#-]{1,60}){0,3}");
    private static final Pattern HEADER = Pattern.compile("(?i)Accept|Accept-Language|User-Agent|X-(?:DSM|Client|Platform|Package|Requested)-[a-z0-9-]{1,32}");

    @Resource
    private ExternalCatalogService catalogs;

    @Resource
    private ExternalCatalogClient client;

    @Resource
    private PublicFeedParser parser;

    @Resource
    private ObjectMapper json;

    /** 校验并保存规则，缺省使用原 DSM 请求。 */
    public String encode(FeedAdapterDto rule) {
        if (rule == null) return null;
        validate(rule);
        try {
            return json.writeValueAsString(rule);
        } catch (JsonProcessingException exception) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_ADAPTER_INVALID,
                exception);
        }
    }

    /** 读取并复核来源的公开请求设置。 */
    public FeedAdapterDto decode(String value) {
        if (value == null) return null;
        try {
            FeedAdapterDto dto = json.readValue(value, FeedAdapterDto.class);
            validate(dto);
            return dto;
        } catch (JsonProcessingException exception) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_ADAPTER_INVALID,
                exception);
        }
    }

    private void require(boolean condition) {
        if (!condition) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_ADAPTER_INVALID);
    }

    private void validate(FeedAdapterDto rule) {
        require(rule != null &&
                ("GET".equals(rule.method()) || "POST".equals(rule.method())) &&
                ("DSM".equals(rule.format()) ||
                    "JSON".equals(rule.format()) ||
                    "HTML".equals(rule.format())) &&
                rule.timeoutMillis() >= 250 &&
                rule.timeoutMillis() <= 3500 &&
                rule.retries() >= 0 &&
                rule.retries() <= 1 &&
                rule.rows() != null &&
                rule.rows().length() <= 200 &&
                rule.fields() != null &&
                rule.fields().size() <= FIELDS.size());
        parameters(rule.headers(), true);
        parameters(rule.parameters(), false);
        if ("DSM".equals(rule.format())) {
            require(rule.rows().isEmpty() && rule.fields().isEmpty());
            return;
        }
        boolean html = "HTML".equals(rule.format());
        require(html
                ? CSS.matcher(rule.rows()).matches()
                : rule.rows().isEmpty() ||
                      POINTER.matcher(rule.rows()).matches());
        require(rule
                .fields()
                .keySet()
                .containsAll(List.of("package", "version", "link", "size")) &&
                (rule.fields().containsKey("md5") ||
                    rule.fields().containsKey("checksum")));
        rule.fields().forEach((field, path) -> {
            require(FIELDS.contains(field) &&
                    path != null &&
                    path.length() <= 200 &&
                    !PublicFeedParser.PRIVATE_KEY.matcher(path).matches());
            if (html) {
                String[] split = path.split("@", -1);
                require((CSS.matcher(split[0]).matches() ||
                        (split[0].isEmpty() && split.length == 2)) &&
                        (split.length == 1 ||
                            (split.length == 2 &&
                                split[1].matches("href|src|title|data-[a-zA-Z0-9_-]{1,48}"))));
            } else {
                require(POINTER.matcher(path).matches());
            }
        });
    }

    private void parameters(Map<String, String> values, boolean header) {
        require(values != null && values.size() <= 12);
        values.forEach((key, value) ->
            require((header
                    ? HEADER.matcher(key).matches()
                    : key.matches("[A-Za-z][A-Za-z0-9_.-]{0,39}")) &&
                    !PublicFeedParser.PRIVATE_KEY.matcher(key).matches() &&
                    value != null &&
                    value.matches("[a-zA-Z0-9_,. /+:*;=(){}-]{1,160}") &&
                    !value.matches("(?i).*(?:bearer |basic |https?:|//|password=|token=).*") &&
                    !value
                        .replaceAll("\\{(arch|unique|language|major|minor|build|firmware)\\}",
                            "")
                        .matches(".*[{}].*")));
    }

    private Map<String, String> expand(Map<String, String> fields,
        Map<String, String> variables) {
        Map<String, String> output = new LinkedHashMap<>();
        for (Map.Entry<String, String> field : fields.entrySet()) {
            String value = field.getValue();
            for (Map.Entry<String, String> variable : variables.entrySet()) {
                value = value.replace("{" + variable.getKey() + "}",
                    variable.getValue());
            }
            output.put(field.getKey(), value);
        }
        return output;
    }

    private byte[] fetch(Feed feed,
        FeedAdapterDto rule,
        String language,
        DsmTarget target) {
        if (rule == null) return catalogs.fetchPublicDirectory(feed.url(),
            new ExternalCatalogTargetDto(target.unique(),
                target.arch(),
                feed.firmware()),
            language);
        String[] os = feed.firmware().split("[.-]");
        Map<String, String> variables = Map.of("unique",
            target.unique(),
            "arch",
            target.arch(),
            "language",
            language,
            "major",
            os[0],
            "minor",
            os[1],
            "build",
            os[2],
            "firmware",
            feed.firmware());
        Map<String, String> fields = new LinkedHashMap<>();
        if (rule.dsmParameters()) {
            fields.putAll(variables);
            fields.remove("firmware");
            fields.put("package_update_channel", "stable");
        }
        fields.putAll(expand(rule.parameters(), variables));
        UriComponentsBuilder uri = UriComponentsBuilder.fromUri(URI.create(feed.url()));
        byte[] form = null;
        if ("POST".equals(rule.method())) {
            form = fields
                .entrySet()
                .stream()
                .map(entry ->
                        entry.getKey() +
                        "=" +
                        URLEncoder.encode(entry.getValue(),
                            StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"))
                .getBytes(StandardCharsets.UTF_8);
        } else {
            fields.forEach((name, value) ->
                uri.replaceQueryParam(name,
                    URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+",
                        "%20")));
        }
        URI endpoint = uri.build(true).toUri();
        Map<String, String> headers = expand(rule.headers(), variables);
        String type = "HTML".equals(rule.format())
            ? "text/html"
            : "application/json";
        for (int attempt = 0; ; attempt++) {
            try {
                return client.directory(endpoint,
                    type,
                    form,
                    headers,
                    rule.timeoutMillis());
            } catch (IOException exception) {
                if (attempt >= rule.retries()) {
                    throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_UNAVAILABLE,
                        exception);
                }
            }
        }
    }

    record Mapped(JsonNode entries, List<String> inputFields) {}

    Mapped read(Feed feed, String language) {
        return read(feed, language, DsmTarget.DEFAULT);
    }

    Mapped read(Feed feed, String language, DsmTarget target) {
        FeedAdapterDto rule = decode(feed.adapterJson());
        byte[] bytes = fetch(feed, rule, language, target);
        try {
            if (rule != null && "HTML".equals(rule.format())) return html(feed,
                rule,
                bytes);
            JsonNode root = json.readTree(bytes);
            boolean standard = rule == null || "DSM".equals(rule.format());
            JsonNode rows = standard
                ? root.path("packages")
                : root.at(rule.rows());
            if (!rows.isArray() || rows.size() > 2000) {
                throw new ExternalSourceException(standard
                        ? ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID
                        : ExternalSourceErrorCode.EXTERNAL_ADAPTER_EMPTY);
            }
            List<String> input = rows
                .path(0)
                .properties()
                .stream()
                .map(Map.Entry::getKey)
                .filter(key ->
                        key.matches("[a-zA-Z0-9_-]{1,40}") &&
                        !PublicFeedParser.PRIVATE_KEY.matcher(key).matches())
                .limit(20)
                .toList();
            if (standard) return new Mapped(rows, input);
            ArrayNode entries = json.createArrayNode();
            for (JsonNode row : rows) {
                ObjectNode item = entries.addObject();
                rule.fields().forEach((name, pointer) -> {
                    JsonNode value = row.at(pointer);
                    if (!value.isMissingNode()) item.set(name, value);
                });
                resolveLink(feed, item);
            }
            return new Mapped(entries, input);
        } catch (IOException | IllegalArgumentException invalid) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID,
                invalid);
        }
    }

    private Mapped html(Feed feed, FeedAdapterDto rule, byte[] bytes) {
        Elements rows = Jsoup.parse(new String(bytes, StandardCharsets.UTF_8)).select(rule.rows());
        if (rows.isEmpty() || rows.size() > 2000) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_ADAPTER_EMPTY);
        }
        ArrayNode entries = json.createArrayNode();
        int remaining = 2097152;
        for (Element row : rows) {
            ObjectNode item = entries.addObject();
            for (Map.Entry<String, String> mapping : rule.fields().entrySet()) {
                String[] parts = mapping.getValue().split("@", -1);
                Element node = parts[0].isEmpty()
                    ? row
                    : row.selectFirst(parts[0]);
                if (node == null) continue;
                String value =
                    parts.length == 1 ? node.text() : node.attr(parts[1]);
                remaining -= value.length();
                if (remaining < 0) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID);
                item.put(mapping.getKey(), value);
            }
            resolveLink(feed, item);
        }
        return new Mapped(entries, List.of(rule.rows()));
    }

    private void resolveLink(Feed feed, ObjectNode entry) {
        String value = entry.path("link").asText("");
        if (value.isBlank()) return;
        try {
            entry.put("link",
                URI.create(feed.url()).resolve(value).toASCIIString());
        } catch (IllegalArgumentException invalid) {
            entry.remove("link");
        }
    }

    /** 仅输出样例标识、版本和统计，不包含原始响应、请求头或下载链接。 */
    public FeedProbeDto test(Feed feed) {
        long begin = System.nanoTime();
        Mapped mapped = read(feed, "chs");
        Map<String, Integer> rejected = new LinkedHashMap<>();
        List<String> examples = new ArrayList<>();
        URI origin = URI.create(feed.url());
        int accepted = 0;
        for (JsonNode item : mapped.entries()) {
            String reason = parser.rejection(item, origin);
            if (reason == null) {
                accepted++;
                if (examples.size() < 5) examples.add(item.path("package").asText() +
                        " · " +
                        item.path("version").asText());
            } else {
                rejected.merge(reason, 1, Integer::sum);
            }
        }
        return new FeedProbeDto(mapped.entries().size(),
            accepted,
            (int) TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin),
            mapped.inputFields(),
            examples,
            rejected);
    }
}
