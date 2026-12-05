package com.morningtider.spk.artifact.support;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 判断套件 INFO 声明是否适用于 DS920+ 及指定 DSM 版本。
 */
public final class Ds920Compatibility {

    public static final String MODEL = "synology_geminilake_920+";
    public static final String ARCHITECTURE = "geminilake";
    public static final String ACCEPTANCE_FIRMWARE = "7.4-90080";
    private static final Pattern DSM_VERSION = Pattern.compile("[0-9]+[.][0-9]+(?:[.][0-9]+)?-[0-9]+");
    private static final List<BigInteger> MINIMUM_DSM = parts("7.0-40000");

    private Ds920Compatibility() {}

    /**
     * 检查最低 DSM 声明是否达到平台支持的 7.0-40000。
     *
     * @param version INFO 中的最低版本
     * @return 最低版本合法且位于平台支持范围内
     */
    public static boolean supportedMinimum(String version) {
        return (DSM_VERSION.matcher(version).matches() &&
            SpkVersion.compareParts(parts(version), MINIMUM_DSM) >= 0);
    }

    /**
     * 检查机型、架构排除项和固件区间。
     *
     * @param info 经解析的 SPK 元数据
     * @param firmware 目标 DSM 版本，空字符串表示不限定具体版本
     * @return 声明与目标相容
     */
    public static boolean matches(Map<String, String> info, String firmware) {
        String min = info.getOrDefault("os_min_ver", "").strip();
        String max = info.getOrDefault("os_max_ver", "").strip();
        String models = info.getOrDefault("model", "");
        String excluded = info.getOrDefault("exclude_model", "");
        if (!supportedMinimum(min) ||
            (!max.isBlank() && !DSM_VERSION.matcher(max).matches()) ||
            (!models.isBlank() && !containsModel(models)) ||
            containsModel(excluded) ||
            Arrays.stream(info.getOrDefault("exclude_arch", "").strip().split("\\s+")).anyMatch(arch ->
                    ARCHITECTURE.equalsIgnoreCase(arch) ||
                    "x86_64".equalsIgnoreCase(arch))) {
            return false;
        }
        List<BigInteger> minimum = parts(min);
        List<BigInteger> maximum = max.isBlank() ? List.of() : parts(max);
        if (!maximum.isEmpty() && SpkVersion.compareParts(maximum, minimum) < 0) {
            return false;
        }
        if (firmware.isBlank()) {
            return true;
        }
        if (!DSM_VERSION.matcher(firmware).matches()) {
            return false;
        }
        List<BigInteger> target = parts(firmware);
        return (SpkVersion.compareParts(target, minimum) >= 0 &&
            (maximum.isEmpty() || SpkVersion.compareParts(target, maximum) <= 0));
    }

    private static boolean containsModel(String models) {
        return Arrays.stream(models.strip().split("\\s+")).anyMatch(MODEL::equalsIgnoreCase);
    }

    private static List<BigInteger> parts(String version) {
        String[] fields = version.split("[.-]");
        return List.of(new BigInteger(fields[0]),
            new BigInteger(fields[1]),
            new BigInteger(fields[fields.length - 1]));
    }
}
