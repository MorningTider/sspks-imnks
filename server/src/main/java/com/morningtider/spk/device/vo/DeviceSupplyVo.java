package com.morningtider.spk.device.vo;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.dto.DeviceSupplyDto;
import java.util.List;

/**
 * 供源与回退预览。只公开机型、制品摘要和影响，不返回连接配置及设备清单。
 */
public record DeviceSupplyVo(String deviceId,
    String model,
    String architecture,
    String dsmVersion,
    Long sampledAt,
    Artifact current,
    Artifact selected,
    Artifact after,
    boolean compatible,
    String compatibilityReason,
    boolean canRollback,
    boolean globalRollbackAllowed,
    String rollbackReason,
    String scope,
    List<Artifact> affected,
    List<Impact> devices,
    String confirmation) {
    /**
     * 组装只读预览。
     *
     * @param dto 设备供源预测
     * @return 不含凭证和连接信息的预览
     */
    public static DeviceSupplyVo from(DeviceSupplyDto dto) {
        DeviceSnapshotDto snapshot = dto.device().snapshot();
        return new DeviceSupplyVo(dto.device().id(),
            snapshot.model(),
            snapshot.architecture(),
            snapshot.dsmVersion(),
            dto.device().lastSyncAt(),
            Artifact.from(dto.current()),
            Artifact.from(dto.selected()),
            Artifact.from(dto.after()),
            dto.compatible(),
            dto.compatibilityReason(),
            dto.canRollback(),
            dto.globalRollbackAllowed(),
            dto.rollbackReason(),
            dto.scope(),
            dto.affected().stream().map(Artifact::from).toList(),
            dto.devices().stream().map(Impact::from).toList(),
            dto.confirmation());
    }

    /** 版本相同时也可用标识与摘要确认选中的是哪份文件。 */
    public record Artifact(String artifactId,
        String packageId,
        String name,
        String version,
        String arch,
        String state,
        String sha256) {
        private static Artifact from(SpkArtifactDto value) {
            return value == null
                ? null
                : new Artifact(value.getId(),
                      value.getPackageId(),
                      value.getDisplayName(),
                      value.getVersion(),
                      value.getArch(),
                      value.getState(),
                      value.getSha256());
        }
    }

    /** 已登记且供源发生变动的设备。 */
    public record Impact(String deviceId,
        String name,
        String model,
        String architecture,
        String dsmVersion,
        Artifact current,
        Artifact after) {
        private static Impact from(DeviceSupplyDto.Impact value) {
            DeviceSnapshotDto snapshot = value.device().snapshot();
            return new Impact(value.device().id(),
                value.device().name(),
                snapshot.model(),
                snapshot.architecture(),
                snapshot.dsmVersion(),
                Artifact.from(value.current()),
                Artifact.from(value.after()));
        }
    }
}
