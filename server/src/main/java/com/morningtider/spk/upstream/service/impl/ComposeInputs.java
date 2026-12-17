package com.morningtider.spk.upstream.service.impl;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 与隔离构建端采用相同的公开参数约束，禁止继承宿主机变量。 */
final class ComposeInputs {

    private static final Pattern SENSITIVE = Pattern.compile("(?i).*?(?:PASS|TOKEN|SECRET|KEY|CREDENTIAL|AUTH|PROXY|BUILDKIT|SSH|COOKIE).*");
    private static final Pattern DEFAULT = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]{0,63}):?-([a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127})}");
    private static final Pattern DATA = Pattern.compile("\\./[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*");

    static String defaults(String text) {
        Matcher matcher = DEFAULT.matcher(text);
        return matcher.replaceAll(match ->
            SENSITIVE.matcher(match.group(1)).matches()
                ? Matcher.quoteReplacement(match.group())
                : match.group(2));
    }

    static boolean sensitive(String name) {
        return SENSITIVE.matcher(name).matches();
    }

    static List<String> arguments(Object source, Set<String> checks) {
        Set<String> keys = new LinkedHashSet<>();
        boolean valid;
        if (source instanceof Map<?, ?> mapping) {
            valid = mapping
                .entrySet()
                .stream()
                .allMatch(e -> add(keys, e.getKey(), e.getValue()));
        } else if (source instanceof List<?> list) {
            valid = list.stream().allMatch(e -> {
                if (!(e instanceof String text)) return false;
                String[] pair = text.split("=", 2);
                return pair.length == 2 && add(keys, pair[0], pair[1]);
            });
        } else valid = false;
        if (!valid || keys.size() > 32) {
            checks.add("构建参数仅支持最多 32 个显式、非敏感的简单值，不能读取宿主变量");
            return List.of();
        }
        return List.copyOf(keys);
    }

    private static boolean add(Set<String> keys, Object name, Object value) {
        return (name instanceof String key &&
            key.matches("[A-Za-z_][A-Za-z0-9_]{0,63}") &&
            !sensitive(key) &&
            (value instanceof String ||
                value instanceof Integer ||
                value instanceof Boolean) &&
            String.valueOf(value).matches("[a-zA-Z0-9_./+:-]{1,256}") &&
            keys.add(key));
    }

    static boolean dataPath(String path) {
        return path.length() <= 180 && DATA.matcher(path).matches();
    }
}
