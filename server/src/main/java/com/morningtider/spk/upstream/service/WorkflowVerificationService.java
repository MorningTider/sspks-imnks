package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;

/**
 * 从公开仓库建立只验证、不发布的正式流水线。
 */
public interface WorkflowVerificationService {
    /** 新项目及首轮运行。 */
    record Started(String projectId, Run run) {}

    /**
     * 自动读取远程默认分支，按同一次读取的提交创建项目和首轮任务。
     *
     * @param repository 公开仓库地址
     * @param actor 当前管理员
     * @return 项目和首轮任务
     */
    Started create(String repository, String actor);

    /**
     * 为没有编排的分支或标签项目建立验证流水线。
     *
     * @param projectId 已有项目
     * @param actor 当前管理员
     * @return 排队中的任务
     */
    Run enable(String projectId, String actor);
}
