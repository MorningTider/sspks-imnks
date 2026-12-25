package com.morningtider.spk.preflight.vo;

import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto;
import java.util.List;

/**
 * 管理端依赖可用性报告，不暴露订阅令牌及第三方下载地址。
 */
public record DependencyAvailabilityVo(String deviceId,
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
     * 依赖路径及每个来源的可见版本。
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
        String verdict,
        String reason) {}

    /**
     * 将本次报告转换为管理端展示数据。
     *
     * @param result 按设备计算的结果
     * @return 只读报告
     */
    public static DependencyAvailabilityVo from(DependencyAvailabilityDto result) {
        return new DependencyAvailabilityVo(result.deviceId(),
            result.artifactId(),
            result.packageId(),
            result.version(),
            result.sha256(),
            result.checkedAt(),
            result.sampledAt(),
            result.canPublish(),
            result.externalChecked(),
            result.installationOrder(),
            result.warnings(),
            result
                .items()
                .stream()
                .map(row ->
                    new Item(row.packageId(),
                        row.path(),
                        row.requirement(),
                        row.kind(),
                        row.installedVersion(),
                        row.stableVersion(),
                        row.channel(),
                        row.channelVersion(),
                        row.externalName(),
                        row.externalVersion(),
                        row.selectedSource(),
                        row.selectedVersion(),
                        row.verdict(),
                        row.reason()))
                .toList());
    }
}
