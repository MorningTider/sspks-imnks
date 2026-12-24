package com.morningtider.spk.preflight.vo;

import java.util.List;

/** 设备管理页使用的只读预检与兼容版本响应。 */
public record PreflightVo(String deviceId,
    String packageId,
    String version,
    String sha256,
    String revisionId,
    long checkedAt,
    Long sampledAt,
    String verdict,
    List<Item> checks) {
    /** 单个检查结果。 */
    public record Item(String item,
        String expected,
        String actual,
        String verdict) {}

    /** 匹配目标设备的最高平台版本。 */
    public record Candidate(String artifactId,
        String packageId,
        String name,
        String version,
        String sha256) {}
}
