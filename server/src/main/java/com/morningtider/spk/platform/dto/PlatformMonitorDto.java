package com.morningtider.spk.platform.dto;

import java.time.Instant;
import java.util.List;

/**
 * 平台服务进程内的采样快照，按时间从早到晚排列。
 *
 * @param intervalSeconds 计划采样间隔（秒）
 * @param samples 最近一小时的样本
 */
public record PlatformMonitorDto(int intervalSeconds, List<Sample> samples) {
    /**
     * JVM 可见的系统资源与平台进程状态。缺测字段为空，零值表示实际读数。
     *
     * @param sampledAt 采样时间
     * @param cpuPercent 系统 CPU 使用率（百分比）
     * @param cpuCores 可用逻辑处理器数
     * @param memoryUsedBytes 系统总内存减去空闲内存（字节）
     * @param memoryTotalBytes 系统总内存（字节）
     * @param diskAvailableBytes 制品卷可用空间（字节）
     * @param diskTotalBytes 制品卷总容量（字节）
     * @param processCpuPercent JVM 进程 CPU 使用率（百分比）
     * @param heapUsedBytes JVM 已用堆内存（字节）
     * @param heapMaxBytes JVM 堆内存上限（字节）
     * @param threadCount 存活的平台线程数
     * @param uptimeSeconds JVM 运行时间（秒）
     * @param memory 主机或容器口径的内存明细
     */
    public record Sample(Instant sampledAt,
        Double cpuPercent,
        Integer cpuCores,
        Long memoryUsedBytes,
        Long memoryTotalBytes,
        Long diskAvailableBytes,
        Long diskTotalBytes,
        Double processCpuPercent,
        Long heapUsedBytes,
        Long heapMaxBytes,
        Integer threadCount,
        Long uptimeSeconds,
        Memory memory) {}

    /**
     * 可用内存按系统口径估算，缓存、压缩和交换区各自独立，不可加总。
     *
     * @param source 采样来源 MACOS、LINUX 或 CGROUP
     * @param availableBytes 估算可用内存
     * @param fileCacheBytes 文件页或文件缓存大小
     * @param compressedBytes 压缩器实际占用
     * @param pressureLevel macOS 正常、警告、严重分别为 1、2、4
     * @param stallPercent Linux PSI 最近 10 秒部分任务因内存阻塞的时间百分比
     * @param swapUsedBytes 已用交换区
     * @param swapTotalBytes 交换区容量
     * @param workerReserveBytes 资源调度已启用时的宿主保留量，仅用于同机估算
     */
    public record Memory(String source,
        Long availableBytes,
        Long fileCacheBytes,
        Long compressedBytes,
        Integer pressureLevel,
        Double stallPercent,
        Long swapUsedBytes,
        Long swapTotalBytes,
        Long workerReserveBytes) {}
}
