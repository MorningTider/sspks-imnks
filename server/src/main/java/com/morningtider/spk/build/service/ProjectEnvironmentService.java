package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.ProjectEnvironmentDto;

/**
 * 复用已保存的任务、报告和日志，不触发上游分析或构建。
 */
public interface ProjectEnvironmentService {
    /**
     * 查询任务引用的环境和最近一次尝试。
     *
     * @param taskId 构建任务标识
     * @return 任务对应的环境证据
     */
    ProjectEnvironmentDto read(String taskId);
}
