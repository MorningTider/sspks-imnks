package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;

/**
 * 管理项目专用 Webhook 令牌，并通过令牌触发已保存的流水线。
 */
public interface UpstreamWorkflowTriggerService {
    /** 检查该项目的 Webhook 是否启用。 */
    public boolean enabled(String projectId);

    /** 创建或轮换令牌，并一次性返回令牌明文。 */
    public String issue(String projectId);

    /** 撤销该项目现用令牌。 */
    public void revoke(String projectId);

    /**
     * 认证项目令牌，并提交去重后的运行。
     *
     * @param projectId 目标项目
     * @param authorization Bearer 请求头
     * @param event 客户端提供的幂等键
     * @return 已存在或新入队的执行
     */
    public Run start(String projectId,
        String authorization,
        String event,
        String entryId);
}
