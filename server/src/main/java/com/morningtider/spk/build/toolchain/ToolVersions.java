package com.morningtider.spk.build.toolchain;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用同一组半开区间判断稳定版本是否匹配，以及多个声明是否互斥。
 * 每个版本最多四个数字段，每段八位。缺省末段按零处理。
 */
public final class ToolVersions {

    private static final String NUMBER = "[0-9]{1,8}";
    private static final String VERSION =
        "[vV]?" + NUMBER + "(?:\\." + NUMBER + "){0,3}";
    private static final Pattern EXACT = Pattern.compile(VERSION);
    private static final Pattern TERM = Pattern.compile("(>=|<=|==|!=|~=|>|<|=|~|\\^)?(" + VERSION + ")((?:\\.[xX*]){0,3})");
    private static final Pattern INTERVAL = Pattern.compile("([\\[(])(" + VERSION + ")?,(" + VERSION + ")?([\\])])");
    private static final Pattern RANGE = Pattern.compile("(" + VERSION + ") +\\- +(" + VERSION + ")");
    private static final BigInteger BASE = BigInteger.valueOf(100_000_000);
    private static final BigInteger LIMIT = BASE.pow(4);
    private static final List<Span> ALL = List.of(new Span(BigInteger.ZERO, LIMIT));

    private record Span(BigInteger start, BigInteger end) {}

    private ToolVersions() {}

    /**
     * 比较稳定版本的数字段。
     *
     * @param left 首个版本
     * @param right 第二个版本
     * @return 小于、等于、大于零分别表示低于、相等、高于
     * @throws IllegalArgumentException 版本号超出支持的范围
     */
    public static int compare(String left, String right) {
        if (!EXACT.matcher(left).matches() || !EXACT.matcher(right).matches()) {
            throw new IllegalArgumentException("需要明确的稳定版本号");
        }
        return number(left).compareTo(number(right));
    }

    /**
     * 比对单条要求，支持数字前缀、通配符、比较、兼容范围、区间、交集及并集。
     *
     * @param version 可信目录内的稳定版本
     * @param constraint 项目声明或手工限定的版本要求
     * @return 整条要求可解析且满足其一组范围
     */
    public static boolean matches(String version, String constraint) {
        return matches(version, constraint, false);
    }

    /**
     * 扩展工具只锁主版本时，Worker 允许同一主版本的全部小版本，约束必须覆盖整个区间。
     *
     * @param template 不含预设前缀的工具模板
     * @param version 预设或锁中的工具版本
     * @param constraint 平台或源码声明的要求
     * @return 所有可能通过探测的该主版本是否均满足要求，其他锁沿用原匹配方式
     */
    static boolean matchesLock(String template,
        String version,
        String constraint) {
        return matches(version,
            constraint,
            ToolchainDefinitions.managed(template) &&
                version != null &&
                !version.contains("."));
    }

    private static boolean matches(String version,
        String constraint,
        boolean majorPrefix) {
        if (version == null || !EXACT.matcher(version).matches()) return false;
        List<Span> ranges = parse(constraint);
        if (ranges == null) return false;
        BigInteger value = number(version);
        BigInteger end = majorPrefix
            ? next(value, 1)
            : value.add(BigInteger.ONE);
        return ranges
            .stream()
            .anyMatch(range ->
                    range.start.compareTo(value) <= 0 &&
                    end.compareTo(range.end) <= 0);
    }

    /** 区分无法识别的语法和可解析但没有交集的约束。 */
    static boolean supported(String constraint) {
        return parse(constraint) != null;
    }

    /**
     * 按工具合并同一构建入口的要求。无法解析的语法由调用方单独提示。
     *
     * @param requirements 本次构建需要的工具及声明
     * @return 没有共同可选版本的工具名
     */
    public static Set<String> conflicts(List<ToolRequirement> requirements) {
        Map<String, List<Span>> available = new LinkedHashMap<>();
        Set<String> conflicts = new LinkedHashSet<>();
        for (ToolRequirement requirement : requirements) {
            List<Span> ranges = parse(requirement.constraint());
            if (ranges != null &&
                available
                    .merge(requirement.tool(), ranges, ToolVersions::intersect)
                    .isEmpty()) conflicts.add(requirement.tool());
        }
        return conflicts;
    }

    private static List<Span> parse(String constraint) {
        if (constraint == null ||
            constraint.isBlank() ||
            constraint.length() > 180) return null;
        List<Span> union = new ArrayList<>();
        for (String branch : constraint.split("\\|\\|", -1)) {
            List<Span> ranges = branch(branch.strip().replaceAll(" *, *", ","));
            if (ranges == null) return null;
            union.addAll(ranges);
        }
        if (union.size() < 2) return List.copyOf(union);
        union.sort(Comparator.comparing(Span::start));
        List<Span> merged = new ArrayList<>();
        for (Span next : union) {
            if (merged.isEmpty() ||
                merged.getLast().end.compareTo(next.start) < 0) merged.add(next);
            else {
                Span last = merged.removeLast();
                merged.add(new Span(last.start, last.end.max(next.end)));
            }
        }
        return merged;
    }

    private static List<Span> branch(String branch) {
        Matcher interval = INTERVAL.matcher(branch);
        if (interval.matches()) {
            if (interval.group(2) == null && interval.group(3) == null) return null;
            BigInteger lower =
                interval.group(2) == null
                    ? BigInteger.ZERO
                    : number(interval.group(2));
            BigInteger upper =
                interval.group(3) == null ? LIMIT : number(interval.group(3));
            if (interval.group(2) != null && "(".equals(interval.group(1))) lower = lower.add(BigInteger.ONE);
            if (interval.group(3) != null && "]".equals(interval.group(4))) upper = upper.add(BigInteger.ONE);
            return span(lower, upper);
        }
        Matcher range = RANGE.matcher(branch);
        if (range.matches()) {
            int digits = precision(range.group(2));
            return span(number(range.group(1)),
                next(number(range.group(2)), digits < 3 ? digits : 4));
        }
        List<Span> result = ALL;
        String expression = branch.replaceAll("([<>=!~^]) +(?=[vV0-9])", "$1");
        for (String token : expression.split(",| +", -1)) {
            if (token.matches("[*xX]")) continue;
            Matcher match = TERM.matcher(token);
            if (!match.matches()) return null;
            String operator = match.group(1) == null ? "" : match.group(1);
            String version = match.group(2);
            int digits = precision(version);
            boolean wildcard = !match.group(3).isEmpty();
            if (wildcard &&
                (digits + match.group(3).length() / 2 > 4 ||
                    !operator.matches("=?=?|!="))) return null;
            if (operator.equals("~=") && digits < 2) return null;
            BigInteger lower = number(version);
            BigInteger upper = next(lower,
                wildcard || (operator.isEmpty() && digits < 3) ? digits : 4);
            List<Span> terms = switch (operator) {
                case ">" -> span(upper, LIMIT);
                case ">=" -> span(lower, LIMIT);
                case "<" -> span(BigInteger.ZERO, lower);
                case "<=" -> span(BigInteger.ZERO, upper);
                case "!=" -> {
                    List<Span> complement = new ArrayList<>(span(BigInteger.ZERO, lower));
                    complement.addAll(span(upper, LIMIT));
                    yield complement;
                }
                case "~" -> span(lower, next(lower, Math.min(2, digits)));
                case "~=" -> span(lower, next(lower, digits - 1));
                case "^" -> span(lower,
                    next(lower, compatibleDigits(lower, digits)));
                default -> span(lower, upper);
            };
            result = intersect(result, terms);
        }
        return result;
    }

    private static List<Span> span(BigInteger lower, BigInteger upper) {
        return lower.compareTo(upper) < 0
            ? List.of(new Span(lower, upper))
            : List.of();
    }

    private static List<Span> intersect(List<Span> left, List<Span> right) {
        List<Span> result = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < left.size() && j < right.size()) {
            Span a = left.get(i);
            Span b = right.get(j);
            result.addAll(span(a.start.max(b.start), a.end.min(b.end)));
            if (a.end.compareTo(b.end) <= 0) i++;
            else j++;
        }
        return result;
    }

    private static int compatibleDigits(BigInteger version, int digits) {
        int length = 1;
        while (length < digits && version.compareTo(BASE.pow(4 - length)) < 0)
            length++;
        return length;
    }

    private static int precision(String value) {
        return ((int) value
                .chars()
                .filter(c -> c == '.')
                .count() + 1);
    }

    private static BigInteger number(String value) {
        String[] parts = value.replaceFirst("^[vV]", "").split("\\.");
        BigInteger result = BigInteger.ZERO;
        for (String part : parts)
            result = result.multiply(BASE).add(new BigInteger(part));
        return result.multiply(BASE.pow(4 - parts.length));
    }

    private static BigInteger next(BigInteger version, int digits) {
        BigInteger width = BASE.pow(4 - digits);
        return version.divide(width).add(BigInteger.ONE).multiply(width);
    }
}
