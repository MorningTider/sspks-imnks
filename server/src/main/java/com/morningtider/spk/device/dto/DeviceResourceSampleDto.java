package com.morningtider.spk.device.dto;

/**
 * 从已采用清单中提取的资源趋势点。
 *
 * @param sampledAt 本次完整清单的采样时间（毫秒）
 * @param freeBytes 清单中所有可读卷的可用空间下界（字节）
 * @param resources 系统读数，旧采集器可能不提供
 */
public record DeviceResourceSampleDto(long sampledAt,
    Long freeBytes,
    DeviceResourcesDto resources) {}
