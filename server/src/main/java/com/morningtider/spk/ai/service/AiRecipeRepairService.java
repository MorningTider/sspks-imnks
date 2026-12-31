package com.morningtider.spk.ai.service;

import com.morningtider.spk.ai.dto.AiRecipeRepairDto;
import com.morningtider.spk.ai.dto.AiRecipeRepairRecordDto;
import com.morningtider.spk.ai.dto.AiReusableRepairDto;
import java.util.List;

/**
 * 按失败任务生成有限次数的配方修复建议。
 */
public interface AiRecipeRepairService {
    /**
     * 只查看同项目、同授权、同错误和同环境下人工确认过的隔离修复。
     *
     * @param project 项目标识
     * @param taskId 当前失败任务
     * @return 可用于再次隔离验证的差异
     */
    List<AiReusableRepairDto> candidates(String project, String taskId);

    /**
     * 复核历史差异并仅为本次任务创建独立试构建，保留人工审批。
     *
     * @param project 项目标识
     * @param taskId 当前失败任务
     * @param sourceRepair 原始建议
     * @param actor 提交人
     * @return 新的试构建记录
     */
    List<AiRecipeRepairRecordDto> reuse(String project,
        String taskId,
        String sourceRepair,
        String actor);

    /**
     * 以保存的差异创建不可变修复草稿和隔离校验任务。
     *
     * @param project 项目标识
     * @param taskId 原失败任务
     * @param repairId 建议标识
     * @param actor 提交人
     * @return 更新后的建议记录
     */
    List<AiRecipeRepairRecordDto> replay(String project,
        String taskId,
        String repairId,
        String actor);

    List<AiRecipeRepairRecordDto> history(String project, String taskId);

    /**
     * 按选定日志片段生成修复建议。
     *
     * @param project 项目标识
     * @param taskId 失败构建标识
     * @param commit 当前选中的固定提交
     * @param provider 手动选择的服务，可由项目策略覆盖
     * @param excerpt 管理员确认发送的失败日志片段
     * @return 供管理员核对的候选和改动字段
     */
    AiRecipeRepairDto repair(String project,
        String taskId,
        String commit,
        String provider,
        String excerpt);

    /**
     * 复核通过的脚本试构建，只登记人工审批，不修改工作流或执行命令。
     *
     * @param project 项目标识
     * @param taskId 原失败任务
     * @param repairId 修复建议
     * @param actor 操作人
     */
    void approveScript(String project,
        String taskId,
        String repairId,
        String actor);
}
