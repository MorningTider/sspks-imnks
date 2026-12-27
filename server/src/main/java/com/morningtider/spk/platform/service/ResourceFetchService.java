package com.morningtider.spk.platform.service;

import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.ResourceFetchPolicyDto;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;

/**
 * 按全局、项目、流水线节点逐层解析 Worker 资源拉取策略。
 */
public interface ResourceFetchService {
    /**
     * 获取策略和各字段来源。
     *
     * @param projectId 项目标识，可空
     * @param nodeId 已保存的节点标识，可空
     * @return 当前级别的策略
     */
    ResourceFetchPolicyDto read(String projectId, String nodeId);

    /**
     * 整体替换一个范围的显式字段，同时校验受影响的下级配置。
     *
     * @param projectId 项目标识，可空
     * @param nodeId 已保存的节点标识，可空
     * @param overrides 本级字段
     * @return 保存后的策略
     */
    ResourceFetchPolicyDto save(String projectId,
        String nodeId,
        ResourceFetchSettings overrides);

    /**
     * 旧版接口只更新五个 Git 字段。
     *
     * @param git 兼容设置
     */
    void saveLegacy(GitFetchSettings git);

    /**
     * 领取任务时按实际关联的运行节点确定策略。
     *
     * @param projectId 构建项目
     * @param taskId 构建任务
     * @return 当前尝试使用的完整策略
     */
    ResourceFetchSettings forTask(String projectId, String taskId);
}
