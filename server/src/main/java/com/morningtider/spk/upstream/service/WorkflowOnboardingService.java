package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.dto.WorkflowDiscoveryDto;
import com.morningtider.spk.upstream.dto.WorkflowOnboardingDto;

/**
 * 管理员确认接入后，由服务端完成配置、审批检查和首跑调度。
 */
public interface WorkflowOnboardingService {
    /**
     * 接收已确认的固定提交和配方，返回可轮询的回执。
     *
     * @param project 当前项目标识
     * @param setup 已确认的接入请求
     * @param actor 管理员账号
     * @return 可查询的接入回执
     */
    WorkflowOnboardingDto submit(String project,
        UpstreamWorkflowSetupDto setup,
        String actor);
    /**
     * 获取当前项目最近一次后台接入结果。
     *
     * @param project 当前项目标识
     * @return 最近的回执，未提交时为空
     */
    WorkflowOnboardingDto receipt(String project);
    /**
     * 领取并处理一份确认请求。
     */
    void applyNext();

    /**
     * 后台查询候选及固定提交，仅保存识别依据。
     *
     * @param project 当前项目标识
     * @param mode 接入来源模式
     * @param actor 管理员账号
     * @return 识别回执
     */
    WorkflowDiscoveryDto discover(String project, String mode, String actor);

    /**
     * 读取当前项目的识别结果。
     *
     * @param project 当前项目标识
     * @return 最近的回执
     */
    WorkflowDiscoveryDto discovery(String project);

    /**
     * 领取一份待识别请求，不启用工作流。
     */
    void discoverNext();
}
