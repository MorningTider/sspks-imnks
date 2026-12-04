package com.morningtider.spk.upstream.vo;

import java.util.List;

/**
 * 固定提交的构建入口与待人工核对项。
 */
public record UpstreamAnalysisVo(String commitSha,
    List<String> evidence,
    List<String> templates,
    boolean containerManifest,
    List<String> containerBuildFiles,
    List<String> composeFiles,
    boolean existingRecipe,
    List<String> nodeDependencies,
    List<String> mavenDependencies,
    List<String> pythonDependencies,
    List<String> unknowns) {}
