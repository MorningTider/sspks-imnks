package com.morningtider.spk.acceptance.service;

import com.morningtider.spk.acceptance.dto.AcceptanceStatus;

/** 自动验收节点和发布门禁共用的契约。 */
public interface AcceptanceService {
    /**
     * 校验策略格式，不连接或修改设备。
     *
     * @param policyJson 节点策略
     */
    void validate(String policyJson);

    /**
     * 原子建立一轮等待管理员授权的任务，轮询已有任务不会重复发起变更。
     *
     * @param projectId 流程项目
     * @param runId 运行标识
     * @param nodeId 节点标识
     * @param artifactId 已完成静态校验的制品
     * @param policyJson 运行快照中的策略
     * @return WAITING、PASSED 或 FAILED
     */
    AcceptanceStatus tick(String projectId,
        String runId,
        String nodeId,
        String artifactId,
        String policyJson);

    /**
     * 取消本次运行尚未完成的设备任务。
     *
     * @param runId 运行标识
     */
    void cancel(String runId);

    /**
     * 放行前复核证据，缺失、过期、设备变更及摘要不匹配均拒绝。
     *
     * @param runId 运行标识
     * @param nodeId 节点标识
     * @param artifactId 待放行制品
     * @param policyJson 运行快照中的策略
     */
    void requirePassed(String runId,
        String nodeId,
        String artifactId,
        String policyJson);

    /**
     * 私有渠道分配时校验已完成运行中的实机证据。
     *
     * @param runId 成功的运行
     * @param nodeId 节点标识
     * @param artifactId 候选制品
     * @param policyJson 冻结的策略
     */
    default void requireCompleted(String runId,
        String nodeId,
        String artifactId,
        String policyJson) {
        requirePassed(runId, nodeId, artifactId, policyJson);
    }
}
