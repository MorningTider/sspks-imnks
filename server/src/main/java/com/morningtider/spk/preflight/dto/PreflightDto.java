package com.morningtider.spk.preflight.dto;

import java.util.List;

/**
 * 一次预检的不可变记录，保留采集时间和制品摘要供后续核对。
 */
public record PreflightDto(String deviceId,
    String packageId,
    String version,
    String sha256,
    String revisionId,
    long checkedAt,
    Long sampledAt,
    Verdict verdict,
    List<Check> checks) {
    /** 未知和明确失败都不能作为自动安装依据。 */
    public enum Verdict {
        PASS,
        UNKNOWN,
        BLOCKED,
    }

    /** 一条带期望、实际情况和结论的核对项。 */
    public record Check(String item,
        String expected,
        String actual,
        Verdict verdict) {}
}
