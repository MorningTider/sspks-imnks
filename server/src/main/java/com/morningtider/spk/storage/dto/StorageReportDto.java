package com.morningtider.spk.storage.dto;

import com.morningtider.spk.build.dto.BuildEnvironmentDto.DockerStatus;
import java.util.List;

/** 同一轮容量盘点。每个数字都是文件逻辑长度或 SQLite 字段长度，不推算底层分配块。 */
public record StorageReportDto(long sampledAt,
    Thresholds thresholds,
    List<Usage> usage,
    List<Allocation> allocations,
    List<Node> nodes,
    int logDays,
    long expiredLogs,
    long expiredLogBytes,
    List<Policy> policies) {
    /** 阈值为零时关闭该项告警。 */
    public record Thresholds(int volumeGib, int workerGib, long revision) {}

    /** 未配置或不可读时字节数为空，部分统计只表示已测量的下界。 */
    public record Usage(String kind,
        String label,
        Long bytes,
        Long entries,
        Long totalBytes,
        Long freeBytes,
        int minimumGib,
        boolean low,
        String note) {}

    /** 文件归属分摊。跨项目引用合并为共享，避免重复累加。 */
    public record Allocation(String kind,
        String projectId,
        String project,
        String worker,
        long entries,
        long bytes) {}

    /** 节点最近一次主动上报的执行资源，超时不参与新告警。 */
    public record Node(String name,
        String platform,
        Long checkedAt,
        Long freeBytes,
        Long availableMemoryBytes,
        Long minimumFreeBytes,
        boolean stale,
        boolean low,
        Docker docker) {}

    /** Docker 引擎级独立观测。容器镜像和构建缓存可能共享层，均不并入平台卷。 */
    public record Docker(DockerStatus status,
        String engine,
        Long imageBytes,
        Long cacheBytes,
        Long reclaimableBytes,
        Long checkedAt,
        boolean stale) {}

    /** 已有保留策略及上次清理实际成功的制品逻辑长度。 */
    public record Policy(String packageId,
        String displayName,
        boolean enabled,
        int keepHistory,
        int minimumAgeDays,
        String dailyTime,
        String lastRunAt,
        int lastDeleted,
        int lastFailed,
        Long deletedBytes) {}
}
