package com.morningtider.spk.preflight.dto;

import java.util.List;

/**
 * 发布前按设备及可见目录计算的运行依赖。公开发布场景没有设备标识和采样时间。
 */
public record DependencyAvailabilityDto(String deviceId,
    String artifactId,
    String packageId,
    String version,
    String sha256,
    long checkedAt,
    Long sampledAt,
    boolean canPublish,
    boolean externalChecked,
    List<String> installationOrder,
    List<String> warnings,
    List<Item> items) {
    /**
     * 同一条约束对应的已安装、公开、订阅和第三方版本，以及最终选择和原因。
     */
    public record Item(String packageId,
        String path,
        String requirement,
        String kind,
        String installedVersion,
        String stableVersion,
        String channel,
        String channelVersion,
        String externalName,
        String externalVersion,
        String selectedSource,
        String selectedVersion,
        String selectedArtifactId,
        String verdict,
        String reason) {}
}
