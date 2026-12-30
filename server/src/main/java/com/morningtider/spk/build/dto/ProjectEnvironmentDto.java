package com.morningtider.spk.build.dto;

import com.morningtider.spk.build.toolchain.ToolRequirement;
import java.util.List;
import java.util.Map;

/**
 * 一个任务的来源声明、配方锁和最近一次有记录的执行观测值。缺测时不以配方值代替。
 */
public record ProjectEnvironmentDto(String taskId,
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
     * 同一提交下的工作目录及清单声明。
     */
    public record Location(String directory,
        List<String> templates,
        List<ToolRequirement> tools) {}

    /**
     * 配方镜像与实际容器 ID 属于不同字段。BuildKit 只在此报告客户端。
     */
    public record Step(String name,
        String directory,
        String executor,
        String template,
        String lock,
        String image,
        String actualImageId,
        String actualPlatform,
        Map<String, String> versions) {}
}
