package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import java.util.List;

/**
 * 固定提交的构建入口与待人工核对项。
 */
public record UpstreamAnalysisVo(String commitSha,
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
     * 映射固定提交的分析内容。
     *
     * @param result 已解析的仓库内容
     * @return 工作台展示的报告
     */
    public static UpstreamAnalysisVo from(UpstreamAnalysisDto result) {
        return new UpstreamAnalysisVo(result.commitSha(),
            result.evidence(),
            result.templates(),
            result
                .buildLocations()
                .stream()
                .map(location ->
                    new BuildLocation(location.workDirectory(),
                        location.templates()))
                .toList(),
            result.containerManifest(),
            result.containerBuildFiles(),
            result.composeFiles(),
            result.existingRecipe(),
            result.nodeDependencies(),
            result.mavenDependencies(),
            result.pythonDependencies(),
            result.unknowns());
    }

    /**
     * 展示工作目录和可用的构建模板。
     */
    public record BuildLocation(String workDirectory, List<String> templates) {}
}
