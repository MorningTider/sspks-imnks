package com.morningtider.spk.device.vo;

import com.morningtider.spk.device.dto.DeviceResourcesDto;
import java.util.List;

/**
 * DSM 设备及套件快照，端口和可用容量为 null 表示采集不到。
 */
public record DeviceSnapshotVo(String model,
    String architecture,
    String dsmVersion,
    Long freeBytes,
    List<Integer> ports,
    List<DevicePackageVo> packages,
    String source,
    DeviceResourcesDto resources) {}
