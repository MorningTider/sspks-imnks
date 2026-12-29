package com.morningtider.spk.device.dto;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import java.util.List;

/**
 * 设备当前可见的本地包及供源回退对各机型的影响。仅描述供源，不操作设备。
 */
public record DeviceSupplyDto(DeviceDto device,
    SpkArtifactDto current,
    SpkArtifactDto selected,
    SpkArtifactDto after,
    boolean compatible,
    String compatibilityReason,
    boolean canRollback,
    boolean globalRollbackAllowed,
    String rollbackReason,
    String scope,
    List<SpkArtifactDto> affected,
    List<Impact> devices,
    String confirmation) {
    /** 同一套件在已登记快照中切换前后的具体制品。 */
    public record Impact(DeviceDto device,
        SpkArtifactDto current,
        SpkArtifactDto after) {}
}
