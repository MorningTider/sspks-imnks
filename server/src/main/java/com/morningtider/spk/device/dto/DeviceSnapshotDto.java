package com.morningtider.spk.device.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * DSM 设备及套件快照，端口和可用容量为 null 表示采集不到。
 */
public record DeviceSnapshotDto(String model,
    String architecture,
    String dsmVersion,
    Long freeBytes,
    List<Integer> ports,
    List<DevicePackageDto> packages,
    String source,
    @JsonInclude(JsonInclude.Include.NON_NULL) DeviceResourcesDto resources) {
    /**
     * 从只读 SSH 清单创建快照。Agent 采集由服务端单独标记。
     *
     * @param model DSM 完整机型
     * @param architecture 架构
     * @param dsmVersion DSM 版本
     * @param freeBytes 可用容量
     * @param ports 监听端口
     * @param packages 套件列表
     */
    public DeviceSnapshotDto(String model,
        String architecture,
        String dsmVersion,
        Long freeBytes,
        List<Integer> ports,
        List<DevicePackageDto> packages) {
        this(model,
            architecture,
            dsmVersion,
            freeBytes,
            ports,
            packages,
            "SSH");
    }

    /**
     * 兼容不附带资源读数的历史清单。
     *
     * @param model DSM 完整机型
     * @param architecture 架构
     * @param dsmVersion DSM 版本
     * @param freeBytes 可用容量
     * @param ports 监听端口
     * @param packages 套件列表
     * @param source 已采用的采集来源
     */
    public DeviceSnapshotDto(String model,
        String architecture,
        String dsmVersion,
        Long freeBytes,
        List<Integer> ports,
        List<DevicePackageDto> packages,
        String source) {
        this(model,
            architecture,
            dsmVersion,
            freeBytes,
            ports,
            packages,
            source,
            null);
    }
}
