package com.morningtider.spk.ai.service;

import com.morningtider.spk.ai.dto.AiRecipeRepairDto;
import com.morningtider.spk.ai.dto.AiRecipeRepairRecordDto;
import java.util.List;

/**
 * 按失败任务生成有限次数的配方修复建议。
 */
public interface AiRecipeRepairService {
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
