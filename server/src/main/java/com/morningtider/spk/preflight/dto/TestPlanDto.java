package com.morningtider.spk.preflight.dto;

import java.util.List;
import java.util.Map;

/**
 * 独立测试机一次性安装计划。只含设备和制品标识、版本、摘要及已满足的依赖。
 */
public record TestPlanDto(String id,
    String deviceId,
    String environment,
    String model,
    String dsmVersion,
    long sampledAt,
    long expiresAt,
    Map<String, String> required,
    List<Step> steps) {
    /**
     * 有基准包时为升级，否则为首装。
     */
    public record Step(String packageId, File target, File baseline) {}

    /**
     * 平台已验证的完整制品。
     */
    public record File(String artifactId, String version, String sha256) {}
}
