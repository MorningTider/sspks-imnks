package com.morningtider.spk.storage.entity;

/** 容量盘点所需的最小数据库投影，查询不取凭证、日志正文和业务文件内容。 */
public final class StorageRows {

    private StorageRows() {}

    /** 已保存的容量告警阈值。 */
    public record Limits(int volumeGib, int workerGib, long revision) {}

    /** 文件名与唯一项目、执行节点的对应关系。 */
    public record Owner(String kind,
        String filename,
        String projectId,
        String project,
        String worker) {}

    /** 日志在 SQLite 中的字节数及达到保留期的子集。 */
    public record Logs(String projectId,
        String project,
        String worker,
        long entries,
        long bytes,
        long expired,
        long expiredBytes) {}

    /** 保留策略及其上次执行的清理审计。 */
    public record Retention(String packageId,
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
