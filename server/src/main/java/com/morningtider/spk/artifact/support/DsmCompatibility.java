package com.morningtider.spk.artifact.support;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 判断套件 INFO 声明是否适用于群晖机型及指定 DSM 版本。
 */
public final class DsmCompatibility {

    private static final Pattern DSM_VERSION = Pattern.compile("[0-9]{1,3}[.][0-9]{1,3}(?:[.][0-9]{1,3})?-[0-9]{1,10}");
    private static final List<BigInteger> MINIMUM_DSM = parts("7.0-40000");

    private DsmCompatibility() {}

    /**
     * 检查最低 DSM 声明是否达到平台支持的 7.0-40000。
     *
     * @param version INFO 中的最低版本
     * @return 最低版本合法且位于平台支持范围内
     */
    public static boolean supportedMinimum(String version) {
        return (version != null &&
            DSM_VERSION.matcher(version).matches() &&
            SpkVersion.compareParts(parts(version), MINIMUM_DSM) >= 0);
    }

    /**
     * 校验准确机型、架构族、排除项和 DSM 版本上下界。
     *
     * @param info 已解析的套件声明
     * @param firmware 目标固件，空字符串表示只检查区间本身
     * @param target 实际请求或校验节点的目标
     * @return 该目标是否可使用套件
     */
    public static boolean matches(Map<String, String> info,
        String firmware,
        DsmTarget target) {
        return mismatch(info, firmware, target) == null;
    }

    /**
     * 返回可直接写入流程跟踪的首个不兼容原因，不输出外部原始元数据。
     *
     * @param info 套件声明
     * @param firmware 目标固件
     * @param target 校验目标
     * @return 兼容时返回空值
     */
    public static String mismatch(Map<String, String> info,
        String firmware,
        DsmTarget target) {
        if (target == null) return "机型标识与芯片代号不一致";
        if (!SpkArchitecture.accepts(info.get("arch"), target.arch())) return ("套件 arch 不支持目标架构 " + target.arch());
        if (SpkArchitecture.accepts(info.get("exclude_arch"), target.arch())) return "套件 exclude_arch 排除了 " + target.arch();
        String models = info.getOrDefault("model", "").strip();
        String excluded = info.getOrDefault("exclude_model", "").strip();
        if (target.unique() == null &&
            (!models.isEmpty() || !excluded.isEmpty())) return "套件限制了机型，请指定完整机型标识";
        if (!models.isEmpty() && !contains(models, target.unique())) return "目标机型不在套件 model 列表中";
        if (!excluded.isEmpty() && contains(excluded, target.unique())) return "套件 exclude_model 排除了目标机型";
        String min = info.getOrDefault("os_min_ver", "").strip();
        String max = info.getOrDefault("os_max_ver", "").strip();
        if (!supportedMinimum(min)) return "套件最低 DSM 版本无效或低于平台支持范围";
        if (!max.isEmpty() &&
            (!DSM_VERSION.matcher(max).matches() || compare(max, min) < 0)) return "套件 DSM 版本区间无效";
        if (firmware.isBlank()) return null;
        if (!DSM_VERSION.matcher(firmware).matches()) return "目标 DSM 版本格式无效";
        if (compare(firmware, min) < 0) return ("目标 DSM 版本低于套件最低版本 " + min);
        if (!max.isEmpty() && compare(firmware, max) > 0) return ("目标 DSM 版本高于套件最高版本 " + max);
        return null;
    }

    /**
     * 检查组包声明是否存在可选目标。明确机型的最终约束由校验节点和供源请求执行。
     *
     * @param info 套件声明
     * @return 是否存在可用目标
     */
    public static boolean validDeclaration(Map<String, String> info) {
        String models = info.getOrDefault("model", "").strip();
        if (!models.isEmpty()) {
            for (String model : models.split("\\s+")) {
                if (matches(info, "", DsmTarget.fromUnique(model))) return true;
            }
            return false;
        }
        return Arrays.stream(info
                .getOrDefault("arch", "")
                .strip()
                .toLowerCase(Locale.ROOT)
                .split("\\s+")).anyMatch(chip -> matches(info, "", new DsmTarget("", chip)));
    }

    private static boolean contains(String values, String model) {
        return Arrays.stream(values.split("\\s+")).anyMatch(value ->
            value.equalsIgnoreCase(model));
    }

    private static int compare(String left, String right) {
        if (left.split("[.]").length == 3 && right.split("[.]").length == 3) {
            return SpkVersion.compareParts(Arrays.stream(left.split("[.-]")).map(BigInteger::new).toList(),
                Arrays.stream(right.split("[.-]")).map(BigInteger::new).toList());
        }
        return SpkVersion.compareParts(parts(left), parts(right));
    }

    private static List<BigInteger> parts(String version) {
        String[] fields = version.split("[.-]");
        return List.of(new BigInteger(fields[0]),
            new BigInteger(fields[1]),
            new BigInteger(fields[fields.length - 1]));
    }
}
