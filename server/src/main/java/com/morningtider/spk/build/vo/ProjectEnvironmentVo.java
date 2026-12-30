package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.ProjectEnvironmentDto;
import com.morningtider.spk.build.dto.ProjectEnvironmentDto.Location;
import com.morningtider.spk.build.dto.ProjectEnvironmentDto.Step;
import java.util.List;

/**
 * 一个任务的来源声明、配方锁和最近一次有记录的执行观测值。缺测时不以配方值代替。
 */
public record ProjectEnvironmentVo(String taskId,
    String commitSha,
    String revisionId,
    String attemptId,
    String finishedAt,
    boolean analysisAvailable,
    boolean analysisTruncated,
    List<Location> locations,
    List<Step> steps,
    List<String> bases,
    boolean dynamicBase,
    boolean packageOnly,
    List<String> environmentEvents) {
    /**
     * 将只读查询结果转换为管理台响应，保留缺测标记。
     *
     * @param value 项目构建环境
     * @return 提交声明、步骤锁及执行记录
     */
    public static ProjectEnvironmentVo from(ProjectEnvironmentDto value) {
        return new ProjectEnvironmentVo(value.taskId(),
            value.commitSha(),
            value.revisionId(),
            value.attemptId(),
            value.finishedAt(),
            value.analysisAvailable(),
            value.analysisTruncated(),
            value.locations(),
            value.steps(),
            value.bases(),
            value.dynamicBase(),
            value.packageOnly(),
            value.environmentEvents());
    }
}
