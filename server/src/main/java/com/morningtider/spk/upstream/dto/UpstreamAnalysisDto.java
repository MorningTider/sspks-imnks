package com.morningtider.spk.upstream.dto;

import java.util.List;

/**
 * 固定提交的构建入口与待人工核对项。
 */
public record UpstreamAnalysisDto(String commitSha,
    List<String> evidence,
    List<String> templates,
    List<BuildLocation> buildLocations,
    boolean containerManifest,
    List<String> containerBuildFiles,
    List<String> composeFiles,
    boolean existingRecipe,
    List<String> nodeDependencies,
    List<String> mavenDependencies,
    List<String> pythonDependencies,
    List<String> unknowns) {
    /**
     * 同一工作目录中可以使用的构建模板。
     */
    public record BuildLocation(String workDirectory, List<String> templates) {}
}
