package com.morningtider.spk.artifact.support;

import java.util.Map;

/**
 * 保留原有 DS920+ 验收环境及未设置目标的旧修订默认值。
 */
@Deprecated
public final class Ds920Compatibility {

    public static final String MODEL = DsmTarget.DEFAULT.unique();
    public static final String ARCHITECTURE = DsmTarget.DEFAULT.arch();
    public static final String ACCEPTANCE_FIRMWARE = DsmTarget.LEGACY_FIRMWARE;

    private Ds920Compatibility() {}

    /** 检查平台支持的最低 DSM 版本。 */
    public static boolean supportedMinimum(String version) {
        return DsmCompatibility.supportedMinimum(version);
    }

    /** 校验默认验收机型。 */
    public static boolean matches(Map<String, String> info, String firmware) {
        return DsmCompatibility.matches(info, firmware, DsmTarget.DEFAULT);
    }
}
