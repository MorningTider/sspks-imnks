package com.morningtider.spk.upstream.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.tomlj.Toml;
import org.tomlj.TomlParseResult;

/**
 * 从固定源码文件提取标量，文件内容只作为数据读取。
 */
public final class UpstreamSourceValue {

    private UpstreamSourceValue() {}

    /**
     * 提取 JSON Pointer、TOML 键或独立的单行赋值。
     *
     * @param mapper JSON 解析器
     * @param source 文件原始字节
     * @param format 文件数据格式
     * @param selector 字段位置或名称
     * @return 可绑定到下游字符串输入的值
     */
    public static String extract(ObjectMapper mapper,
        byte[] source,
        String format,
        String selector) {
        if (selector.isBlank() || selector.length() > 512) throw invalid();
        try {
            String value = switch (format) {
                case "JSON" -> json(mapper, source, selector);
                case "TOML" -> toml(source, selector);
                case "ASSIGNMENT" -> assignment(source, selector);
                default -> throw invalid();
            };
            if (value == null || value.isBlank() || value.length() > 4_096) throw invalid();
            return value;
        } catch (IOException | IllegalArgumentException error) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_VALUE,
                error);
        }
    }

    private static String json(ObjectMapper mapper,
        byte[] source,
        String selector) throws IOException {
        JsonNode root = mapper.readTree(source);
        if (root == null) throw invalid();
        JsonNode value = root.at(selector);
        if (!value.isTextual() && !value.isBoolean() && !value.isNumber()) throw invalid();
        return value.asText();
    }

    private static String toml(byte[] source, String selector) {
        TomlParseResult document = Toml.parse(new String(source, StandardCharsets.UTF_8));
        if (document.hasErrors()) throw invalid();
        Object value = document.get(selector);
        if (value instanceof String ||
            value instanceof Number ||
            value instanceof Boolean) {
            return value.toString();
        }
        throw invalid();
    }

    private static String assignment(byte[] source, String name) {
        if (!name.matches("[A-Za-z_][A-Za-z0-9_.-]{0,127}")) throw invalid();
        Pattern literal = Pattern.compile("^" +
                Pattern.quote(name) +
                "\\h*=\\h*(?:\"([^\"]*)\"|'([^']*)'|([A-Za-z0-9_.+-]+))\\h*(?:#.*)?$");
        String value = null;
        for (String line : new String(source, StandardCharsets.UTF_8).split("\\R")) {
            if (line.length() > 8_192 || !line.startsWith(name)) continue;
            Matcher match = literal.matcher(line);
            if (!match.matches()) continue;
            if (value != null) throw invalid();
            value =
                match.group(1) != null
                    ? match.group(1)
                    : match.group(2) != null
                      ? match.group(2)
                      : match.group(3);
        }
        return value;
    }

    private static UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_SOURCE_VALUE);
    }
}
