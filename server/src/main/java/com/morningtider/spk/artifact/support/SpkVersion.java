package com.morningtider.spk.artifact.support;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 群晖套件目录使用的数字版本号及比较规则。
 */
public final class SpkVersion {

    private static final Pattern NUMERIC = Pattern.compile("[0-9]+(?:[._-][0-9]+)+");

    private SpkVersion() {}

    /**
     * 判断版本是否可按 DSM 数字段排序。
     *
     * @param version 完整 SPK 版本
     * @return 是否为有效的数字版本
     */
    public static boolean isNumeric(String version) {
        return version != null && NUMERIC.matcher(version).matches();
    }

    /**
     * 按数字段比较两个已校验的 SPK 版本，缺失的段按零处理。
     *
     * @param left 待比较版本
     * @param right 参照版本
     * @return 小于、等于或大于零的比较结果
     */
    public static int compare(String left, String right) {
        return compareParts(parts(left), parts(right));
    }

    /**
     * 比较已解析的 DSM 或 SPK 数字段。
     *
     * @param left 待比较数字段
     * @param right 参照数字段
     * @return 小于、等于或大于零的比较结果
     */
    public static int compareParts(List<BigInteger> left,
        List<BigInteger> right) {
        for (int index = 0;
            index < Math.max(left.size(), right.size());
            index++) {
            BigInteger leftPart =
                index < left.size() ? left.get(index) : BigInteger.ZERO;
            BigInteger rightPart =
                index < right.size() ? right.get(index) : BigInteger.ZERO;
            int order = leftPart.compareTo(rightPart);
            if (order != 0) {
                return order;
            }
        }
        return 0;
    }

    /** 按最新版本优先排列，非数字版本沿用记录顺序。 */
    public static int newestFirst(String left, String right) {
        boolean leftNumeric = isNumeric(left);
        boolean rightNumeric = isNumeric(right);
        return leftNumeric && rightNumeric
            ? compare(right, left)
            : Boolean.compare(rightNumeric, leftNumeric);
    }

    private static List<BigInteger> parts(String version) {
        return Arrays.stream(version.split("[._-]"))
            .map(BigInteger::new)
            .toList();
    }
}
