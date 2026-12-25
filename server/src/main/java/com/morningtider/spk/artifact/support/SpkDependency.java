package com.morningtider.spk.artifact.support;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 组包和发布分析共享的 INFO 依赖声明，冒号分隔套件 ID 和可选版本约束。
 */
public record SpkDependency(String id, String operator, String version) {
    private static final Pattern TOKEN = Pattern.compile("([A-Za-z0-9_][A-Za-z0-9_.-]{0,127})(?:\\s*(>=|<=|>|<|=)\\s*([0-9._-]{1,96}))?");

    /**
     * 仅解析声明的语法，不检查可用版本。
     *
     * @param field INFO 字段值
     * @return 依赖项
     * @throws IllegalArgumentException 语法错误或依赖数超过上限
     */
    public static List<SpkDependency> parse(String field) {
        if (field == null || field.isBlank()) return List.of();
        String[] parts = field.split(":", 129);
        if (parts.length > 128) throw new IllegalArgumentException();
        List<SpkDependency> result = new ArrayList<>();
        for (String part : parts) {
            Matcher match = TOKEN.matcher(part.strip());
            if (!match.matches()) throw new IllegalArgumentException();
            String version = match.group(3);
            if (version != null &&
                !version.matches("[0-9]+") &&
                !SpkVersion.isNumeric(version)) throw new IllegalArgumentException();
            result.add(new SpkDependency(match.group(1), match.group(2), version));
        }
        return result;
    }
}
