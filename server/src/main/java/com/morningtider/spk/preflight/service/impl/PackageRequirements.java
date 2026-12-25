package com.morningtider.spk.preflight.service.impl;

import com.morningtider.spk.artifact.support.SpkDependency;
import com.morningtider.spk.artifact.support.SpkVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** DSM 运行依赖。PKG_DEPS 优先于 INFO 的安装依赖；未识别的约束不能视为已满足。 */
final class PackageRequirements {

    private static final String NAME = "[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}";
    private static final Pattern SECTION = Pattern.compile("\\[\\s*(" + NAME + ")\\s*]");
    private static final Set<String> KEYS = Set.of("pkg_min_ver",
        "pkg_max_ver",
        "os_min_ver",
        "os_max_ver",
        "dsm_min_ver",
        "dsm_max_ver");

    private PackageRequirements() {}

    record Rule(String id,
        String operator,
        String version,
        String maximum,
        boolean conflict) {
        String description() {
            return (conflict ? "不得安装 " : "需安装 ") + expression();
        }

        String expression() {
            return (id +
                (operator == null ? "" : " " + operator + " " + version) +
                (maximum == null ? "" : " 且 ≤ " + maximum));
        }

        boolean matches(String actual) {
            if (operator != null) {
                int order = SpkVersion.compare(actual, version);
                boolean matches = switch (operator) {
                    case ">=" -> order >= 0;
                    case "<=" -> order <= 0;
                    case ">" -> order > 0;
                    case "<" -> order < 0;
                    case "=" -> order == 0;
                    default -> throw new IllegalArgumentException();
                };
                if (!matches) return false;
            }
            return maximum == null || SpkVersion.compare(actual, maximum) <= 0;
        }
    }

    static List<Rule> parse(Map<String, String> info,
        String ini,
        String firmware) {
        List<Rule> rules = new ArrayList<>();
        if (ini == null) tokens(rules, info.get("install_dep_packages"), false);
        else sections(rules, ini, firmware);
        for (String key : List.of("install_conflict_packages",
            "install_break_packages",
            "install_replace_packages")) {
            tokens(rules, info.get(key), true);
        }
        return rules;
    }

    /** 平台推荐项沿用 INFO 版本语法，不覆盖 DSM 的强制要求。 */
    static List<Rule> recommended(Map<String, String> info) {
        List<Rule> rules = new ArrayList<>();
        tokens(rules, info.get("sspks_recommend_packages"), false);
        return rules;
    }

    static boolean numeric(String value) {
        return (value != null &&
            value.length() <= 96 &&
            (value.matches("[0-9]+") || SpkVersion.isNumeric(value)));
    }

    private static void tokens(List<Rule> rules,
        String field,
        boolean conflict) {
        for (SpkDependency dep : SpkDependency.parse(field)) {
            if (rules.size() >= 128) throw new IllegalArgumentException();
            rules.add(new Rule(dep.id(),
                    dep.operator(),
                    dep.version(),
                    null,
                    conflict));
        }
    }

    private static void sections(List<Rule> rules,
        String ini,
        String firmware) {
        String id = null;
        Set<String> seen = new HashSet<>();
        Map<String, String> fields = new HashMap<>();
        for (String raw : ini.split("\\R")) {
            String line = raw.strip();
            if (line.startsWith(";") || line.startsWith("#") || line.isEmpty()) continue;
            Matcher section = SECTION.matcher(line);
            if (section.matches()) {
                if (id != null) addSection(rules, firmware, id, fields);
                id = section.group(1);
                if (!seen.add(id) || seen.size() > 128) throw new IllegalArgumentException();
                fields.clear();
            } else {
                String[] pair = line.split("=", 2);
                if (id == null ||
                    pair.length != 2 ||
                    !KEYS.contains(pair[0].strip()) ||
                    !numeric(pair[1].strip()) ||
                    fields.putIfAbsent(pair[0].strip().replace("dsm_", "os_"),
                        pair[1].strip()) != null) throw new IllegalArgumentException();
            }
        }
        if (id == null) throw new IllegalArgumentException();
        addSection(rules, firmware, id, fields);
    }

    private static void addSection(List<Rule> rules,
        String firmware,
        String id,
        Map<String, String> fields) {
        String lower = fields.get("os_min_ver"),
            upper = fields.get("os_max_ver");
        if (!numeric(firmware) ||
            (lower != null &&
                upper != null &&
                SpkVersion.compare(lower, upper) > 0)) throw new IllegalArgumentException();
        if ((lower != null && SpkVersion.compare(firmware, lower) < 0) ||
            (upper != null && SpkVersion.compare(firmware, upper) > 0)) return;
        String min = fields.get("pkg_min_ver"),
            max = fields.get("pkg_max_ver");
        if (min != null && max != null && SpkVersion.compare(min, max) > 0) throw new IllegalArgumentException();
        rules.add(new Rule(id, min == null ? null : ">=", min, max, false));
    }
}
