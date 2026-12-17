package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 与隔离构建端采用相同的公开参数约束，禁止继承宿主机变量。 */
final class ComposeInputs {

    private static final Pattern SENSITIVE = Pattern.compile("(?i).*?(?:PASS|TOKEN|SECRET|KEY|CREDENTIAL|AUTH|PROXY|BUILDKIT|SSH|COOKIE).*");
    private static final Pattern VARIABLE = Pattern.compile("\\$([a-zA-Z_][a-zA-Z0-9_]{0,63})|\\$\\{([a-zA-Z_][a-zA-Z0-9_]{0,63})(?:(:?[-+?])([^{}$\\r\\n]*))?}");
    private static final Pattern DATA = Pattern.compile("\\./[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*");

    static Map<String, String> parameters(List<String> input) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String item : input) {
            if (item == null ||
                !item.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}=[a-zA-Z0-9_./:+-]{0,128}")) throw new UpstreamException(UpstreamErrorCode.COMPOSE_ARGUMENT_INVALID);
            String[] pair = item.split("=", 2);
            if (values.size() >= 32 ||
                sensitive(pair[0]) ||
                values.put(pair[0], pair[1]) != null) throw new UpstreamException(UpstreamErrorCode.COMPOSE_ARGUMENT_INVALID);
        }
        return values;
    }

    static String defaults(String text, Map<String, String> values) {
        for (int depth = 0; depth < 8 && text.contains("$"); depth++) {
            Matcher matcher = VARIABLE.matcher(text);
            text = matcher.replaceAll(match -> {
                String key =
                    match.group(1) == null ? match.group(2) : match.group(1);
                String operator = match.group(3) == null ? "" : match.group(3);
                String value = values.get(key);
                boolean present =
                    value != null &&
                    (!operator.startsWith(":") || !value.isEmpty());
                if (operator.endsWith("+")) value = present
                    ? match.group(4)
                    : "";
                else if (!present) value = operator.endsWith("-")
                    ? match.group(4)
                    : null;
                if (value == null || value.contains("\0")) return "\0";
                if (sensitive(key) || !value.matches("[a-zA-Z0-9_./:+-]{0,256}")) {
                    return Matcher.quoteReplacement(match.group());
                }
                return value;
            });
            if (text.length() > 65536) throw new IllegalArgumentException();
        }
        return text.replace('\0', '$');
    }

    static boolean git(String context) {
        return context.matches("https://[a-zA-Z0-9][a-zA-Z0-9.-]*[.][a-zA-Z]{2,}/(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]*/)+[a-zA-Z0-9_][a-zA-Z0-9_.-]*[.]git#[0-9a-f]{40}(?::[a-zA-Z0-9_][a-zA-Z0-9_.-]*(?:/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*)?");
    }

    static boolean additional(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (map.size() <= 8 &&
                map
                    .entrySet()
                    .stream()
                    .allMatch(entry ->
                        context(entry.getKey(), entry.getValue())));
        }
        if (!(value instanceof List<?> list) || list.size() > 8) return false;
        Set<String> keys = new LinkedHashSet<>();
        return list.stream().allMatch(item -> {
            if (!(item instanceof String text)) return false;
            String[] pair = text.split("=", 2);
            return (pair.length == 2 &&
                keys.add(pair[0]) &&
                context(pair[0], pair[1]));
        });
    }

    private static boolean context(Object name, Object value) {
        return (name instanceof String key &&
            key.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}") &&
            value instanceof String path &&
            (git(path) ||
                path.matches("docker-image://[a-z0-9][a-zA-Z0-9_./:-]{0,220}@sha256:[a-f0-9]{64}") ||
                path.matches("[.]|(?:[.]/)?[a-zA-Z0-9_][a-zA-Z0-9_.-]*(?:/[a-zA-Z0-9_][a-zA-Z0-9_.-]*)*/?")));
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
