package com.morningtider.spk.repository.vo;

import com.morningtider.spk.repository.dto.RetentionPolicyDto;
import com.morningtider.spk.repository.service.RepositoryRetentionService.Item;
import com.morningtider.spk.repository.service.RepositoryRetentionService.Preview;
import com.morningtider.spk.repository.service.RepositoryRetentionService.Status;
import java.util.List;

/**
 * 管理端公开版本清理设置与执行摘要。
 */
public record RepositoryRetentionVo(String packageId,
    boolean enabled,
    int keepHistory,
    int minimumAgeDays,
    String dailyTime,
    String zone,
    String lastRunAt,
    int lastDeleted,
    int lastFailed) {
    /**
     * 将业务状态映射为管理端响应。
     *
     * @param status 当前策略与执行摘要
     * @return 管理端展示数据
     */
    public static RepositoryRetentionVo from(Status status) {
        RetentionPolicyDto policy = status.policy();
        return new RepositoryRetentionVo(status.packageId(),
            policy.enabled(),
            policy.keepHistory(),
            policy.minimumAgeDays(),
            policy.dailyTime(),
            status.zone(),
            status.lastRunAt(),
            status.lastDeleted(),
            status.lastFailed());
    }

    /**
     * 清理预览的总数、总大小与样例明细。
     */
    public record PreviewVo(String packageId,
        int count,
        long sizeBytes,
        List<Item> items) {
        /**
         * 构造只读预览响应。
         *
         * @param preview 清理预估结果
         * @return 预览响应
         */
        public static PreviewVo from(Preview preview) {
            return new PreviewVo(preview.packageId(),
                preview.count(),
                preview.sizeBytes(),
                preview.items());
        }
    }
}
