package com.morningtider.spk.build.service;

import com.morningtider.spk.build.dto.BuildEnvironmentPlan;

/** 管理显式授权的项目备选环境与任务快照。 */
public interface BuildEnvironmentService {
    /** 查询授权，默认关闭。 */
    BuildEnvironmentPlan read(String project);
    /** 仅管理员可以编辑，冲突时保留先提交的授权。 */
    BuildEnvironmentPlan save(String project,
        BuildEnvironmentPlan plan,
        String actor);
    /** 新任务提交时保存已批准的来源和版本。 */
    void freeze(String task, BuildEnvironmentPlan plan);
    /** 供本地和远程执行端使用的同一份授权。 */
    BuildEnvironmentPlan forTask(String task);
}
