package com.morningtider.spk.repository.service;

import com.morningtider.spk.repository.dto.RetentionPolicyDto;
import com.morningtider.spk.repository.dto.RetentionRunDto;
import java.time.Instant;
import java.util.List;

/**
 * 已发布安装包的保留策略。预览不修改仓库，清理须由定时任务或管理员确认执行。
 */
public interface RepositoryRetentionService {
    /**
     * 查询生效策略和上一次执行结果。
     *
     * @param packageId 套件标识
     * @return 当前策略状态
     */
    Status status(String packageId);

    /**
     * 保存策略，从下一个执行时刻开始生效。
     *
     * @param packageId 套件标识
     * @param policy 已校验的策略
     * @param actor 操作管理员
     * @return 保存后的策略状态
     */
    Status save(String packageId, RetentionPolicyDto policy, String actor);

    /**
     * 按提交的参数预估可清理数量和文件大小。
     *
     * @param packageId 套件标识
     * @param policy 已校验的预览参数
     * @return 汇总信息及最多一百条明细
     */
    Preview preview(String packageId, RetentionPolicyDto policy);

    /**
     * 核对已保存策略与完整清单后立即执行，不调整每日任务时间。
     *
     * @param packageId 套件标识
     * @param request 管理员确认的完整预览
     * @param actor 操作管理员
     * @return 策略和本次执行摘要
     */
    Status runNow(String packageId, RetentionRunDto request, String actor);

    /**
     * 领取并执行已到期的清理任务。
     *
     * @param now 调度检查时刻
     */
    void runDue(Instant now);

    /**
     * 清理已过恢复期的归档，或重试此前未完成的清理。
     *
     * @param id 安装包标识
     * @param actor 操作管理员
     */
    void purge(String id, String actor);

    /**
     * 已保存的策略及最近一次执行结果。
     */
    record Status(String packageId,
        RetentionPolicyDto policy,
        String zone,
        String lastRunAt,
        int lastDeleted,
        int lastFailed) {}

    /**
     * 预览中将清理的单个安装包。
     */
    record Item(String id,
        String packageId,
        String displayName,
        String version,
        String arch,
        long sizeBytes,
        String publishedAt) {}

    /**
     * 可清理的安装包总数、总字节数及首批明细。
     */
    record Preview(String packageId,
        int count,
        long sizeBytes,
        List<Item> items) {}
}
