package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildAutomationDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;

/**
 * 依据上游固定提交安排已审批流水线构建。
 */
public interface BuildAutomationService {
    /**
     * 读取项目策略。
     *
     * @param project 项目标识
     * @return 当前配置，默认仅记录发现事件
     */
    BuildAutomationDto settings(String project);

    /**
     * 保存项目策略。
     *
     * @param project 项目标识
     * @param input 固定的流水线与版本分配参数
     * @param redistributionConfirmed 是否确认自动发布所需的再分发权限
     * @return 更新后的策略
     */
    BuildAutomationDto save(String project,
        BuildAutomationDto input,
        boolean redistributionConfirmed);

    /**
     * 处理本轮候选，避免对同一提交重复入队。
     *
     * @param project 项目标识
     * @param checked 上游检测结果
     */
    void queue(String project, UpstreamCheckDto checked);
}
