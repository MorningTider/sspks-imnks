package com.morningtider.spk.portable.component;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.dto.TransferDto.Slot;
import com.morningtider.spk.portable.exception.PortableErrorCode;
import com.morningtider.spk.portable.exception.PortableException;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.events.CollectionStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.representer.Representer;

/**
 * 限长、无别名、单文档的 JSON/YAML 编解码，摘要仅取规范字段。
 */
@Component
public final class PortableCodec {

    static final String SCHEMA = "sspks.workflow/v1";
    private static final int LIMIT = 256 * 1024;
    private static final int DEPTH = 40;
    private final ObjectMapper json = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxNestingDepth(DEPTH)
                    .maxStringLength(LIMIT)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build())
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
            DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .serializationInclusion(JsonInclude.Include.NON_NULL)
        .build();

    /**
     * 可移植声明不包含触发器、项目和运行历史。
     */
    record Declaration(String schema,
        String source,
        String gitCredential,
        String githubCredential,
        List<Step> steps) {}

    Declaration read(String text, String format) {
        checkSize(text);
        try {
            JsonNode tree = switch (format(format)) {
                case "JSON" -> json.readTree(text);
                case "YAML" -> yaml(text);
                default -> throw malformed();
            };
            if (tree == null || !tree.isObject()) throw malformed();
            Declaration value = json.treeToValue(tree, Declaration.class);
            if (!SCHEMA.equals(value.schema()) ||
                value.source() == null ||
                !Set.of("WORKSPACE",
                    "RELEASE",
                    "LATEST_TAG",
                    "TAG",
                    "BRANCH").contains(value.source()) ||
                value.steps() == null ||
                value.steps().isEmpty()) throw malformed();
            return value;
        } catch (PortableException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new PortableException(PortableErrorCode.MALFORMED, e);
        }
    }

    private JsonNode yaml(String text) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(DEPTH);
        options.setCodePointLimit(LIMIT);
        DumperOptions dumper = new DumperOptions();
        Yaml reader = new Yaml(new SafeConstructor(options),
            new Representer(dumper),
            dumper,
            options);
        int depth = 0;
        int documents = 0;
        for (Event event : reader.parse(new StringReader(text))) {
            if ((event instanceof NodeEvent node && node.getAnchor() != null) ||
                (event instanceof ScalarEvent scalar &&
                    (scalar.getTag() != null ||
                        "<<".equals(scalar.getValue()))) ||
                (event instanceof CollectionStartEvent group &&
                    group.getTag() != null)) throw malformed();
            switch (event.getEventId()) {
                case DocumentStart -> documents++;
                case MappingStart, SequenceStart -> depth++;
                case MappingEnd, SequenceEnd -> depth--;
                default -> {
                }
            }
            if (depth > DEPTH || documents > 1) throw malformed();
        }
        Object data = reader.load(text);
        validateYaml(data);
        return json.valueToTree(data);
    }

    private void validateYaml(Object value) {
        if (value instanceof List<?> items) {
            items.forEach(this::validateYaml);
        } else if (value instanceof Map<?, ?> map) {
            map.forEach((key, child) -> {
                if (!(key instanceof String)) throw malformed();
                validateYaml(child);
            });
        } else if (value != null &&
            !(value instanceof String) &&
            !(value instanceof Boolean) &&
            !(value instanceof Integer) &&
            !(value instanceof Long)) {
            throw malformed();
        }
    }

    private String format(String format) {
        if (!"JSON".equals(format) && !"YAML".equals(format)) throw malformed();
        return format;
    }

    private void checkSize(String text) {
        if (text == null || text.isBlank()) throw malformed();
        if (text.length() > LIMIT ||
            text.getBytes(StandardCharsets.UTF_8).length > LIMIT) throw new PortableException(PortableErrorCode.FILE_TOO_LARGE);
    }

    /**
     * 使用键名稳定排序的 JSON 计算摘要，以保证不同文件格式可比较。
     *
     * @param value 待计算摘要的声明
     * @return 十六进制 SHA-256 摘要
     */
    public String digest(JsonNode value) {
        try {
            byte[] canonical = json.writeValueAsBytes(json.convertValue(value, Object.class));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new PortableException(PortableErrorCode.MALFORMED, e);
        }
    }

    /**
     * 按指定格式渲染通过检查的文档。
     *
     * @param tree 经检查的声明
     * @param format 文件格式 JSON 或 YAML
     * @param slots 需要显式绑定的字段
     * @return 格式化声明和摘要
     */
    public Document render(ObjectNode tree, String format, List<Slot> slots) {
        format(format);
        try {
            String text;
            if ("JSON".equals(format)) {
                text = json
                    .writerWithDefaultPrettyPrinter()
                    .writeValueAsString(tree);
            } else {
                DumperOptions options = new DumperOptions();
                options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
                options.setSplitLines(false);
                text = new Yaml(options).dump(json.convertValue(tree, Object.class));
            }
            checkSize(text);
            return new Document(format,
                text,
                digest(tree),
                tree.path("source").asText(),
                slots);
        } catch (IOException e) {
            throw new PortableException(PortableErrorCode.MALFORMED, e);
        }
    }

    ObjectNode tree(Object value) {
        return json.valueToTree(value);
    }

    List<Step> steps(ObjectNode tree) {
        try {
            return json.treeToValue(tree, Declaration.class).steps();
        } catch (IOException | RuntimeException e) {
            throw new PortableException(PortableErrorCode.INVALID_BINDINGS, e);
        }
    }

    JsonNode parameter(String text) {
        try {
            JsonNode result = json.readTree(text);
            if (result == null || result.isMissingNode() || result.isNull()) throw new PortableException(PortableErrorCode.INVALID_BINDINGS);
            return result;
        } catch (IOException e) {
            throw new PortableException(PortableErrorCode.INVALID_BINDINGS, e);
        }
    }

    static PortableException malformed() {
        return new PortableException(PortableErrorCode.MALFORMED);
    }
}
