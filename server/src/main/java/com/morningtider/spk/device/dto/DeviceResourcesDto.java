package com.morningtider.spk.device.dto;

/**
 * 与同一份 DSM 清单一起取得的可选系统读数。
 *
 * @param cpuPercent 清单采集期间的 CPU 使用率（百分比）
 * @param memoryTotalBytes 内核报告的总内存（字节）
 * @param memoryAvailableBytes 内核报告的可用内存（字节）
 * @param load1 一分钟平均负载
 * @param uptimeSeconds 设备启动以来的秒数
 */
public record DeviceResourcesDto(Double cpuPercent,
    Long memoryTotalBytes,
    Long memoryAvailableBytes,
    Double load1,
    Long uptimeSeconds) {}
