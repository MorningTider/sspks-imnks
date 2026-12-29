package com.morningtider.spk.artifact.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 群晖的实际机型和芯片代号。仅校验架构时机型为空。
 */
public record DsmTarget(String unique, String arch) {
    /** 来自有效本地清单的设备类型。只用于建议，实际验收仍要绑定设备。 */
    public record Profile(String model, String arch, String firmware) {
        /** 源码构建建议从当前芯片映射推导，未支持的芯片保留空值。 */
        @JsonProperty(access = JsonProperty.Access.READ_ONLY)
        public String getBuildArchitecture() {
            String platform = SpkArchitecture.buildPlatform(arch);
            if ("linux/amd64".equals(platform)) return "x86_64";
            if ("linux/arm64".equals(platform)) return "armv8";
            return null;
        }
    }

    private static final Pattern IDENTIFIER = Pattern.compile("synology_(x86_64|[a-z0-9]{1,40})_([a-z0-9][a-z0-9+_.-]{0,63})");

    /** 仅限未绑定设备的历史审批、修订及供源入口。 */
    public static final String LEGACY_MODEL = "DS920+";
    public static final String LEGACY_FIRMWARE = "7.4-90080";
    public static final DsmTarget DEFAULT = new DsmTarget("synology_geminilake_920+",
        "geminilake");

    /**
     * 从 DSM 提交的两个字段构造校验目标，拒绝机型和芯片不匹配的请求。
     *
     * @param unique 群晖完整机型 ID
     * @param arch 设备架构
     * @return 规范化的目标或空值
     */
    public static DsmTarget device(String unique, String arch) {
        DsmTarget parsed = fromUnique(unique);
        return parsed != null && parsed.arch().equalsIgnoreCase(arch)
            ? parsed
            : null;
    }

    /**
     * 解析 INFO 或 DSM 请求中的完整机型标识。
     *
     * @param unique 机型标识
     * @return 解析后的设备，格式无效时为空
     */
    public static DsmTarget fromUnique(String unique) {
        if (unique == null) return null;
        String id = unique.toLowerCase(Locale.ROOT).replace(' ', '+');
        Matcher matcher = IDENTIFIER.matcher(id);
        if (!matcher.matches() || !SpkArchitecture.validTarget(matcher.group(1))) return null;
        return new DsmTarget(id, matcher.group(1));
    }

    /**
     * 解析流水线目标。保留旧修订的默认机型语义。
     *
     * @param arch 本轮校验的芯片代号
     * @param model 显式机型标识
     * @return 目标或空值
     */
    public static DsmTarget workflow(String arch, String model) {
        if (model != null) return device(model, arch);
        if (arch == null || DEFAULT.arch.equals(arch)) return DEFAULT;
        return SpkArchitecture.validTarget(arch)
            ? new DsmTarget(null, arch)
            : null;
    }
}
