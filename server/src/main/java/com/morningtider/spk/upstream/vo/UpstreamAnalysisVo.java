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
    boolean containerAllowed,
    List<Container> containers,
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
                        location.templates(),
                        location.dependencies(),
                        location.entries(),
                        location.outputs(),
                        location.checks()))
                .toList(),
            result.containerManifest(),
            result.containerBuildFiles(),
            result.composeFiles(),
            result.containerAllowed(),
            result.containers() == null
                ? List.of()
                : result
                      .containers()
                      .stream()
                      .map(item ->
                          new Container(item.file(),
                              item.digest(),
                              item.service(),
                              item.image(),
                              item.context(),
                              item.dockerfile(),
                              item.target(),
                              item.executable(),
                              item.ports(),
                              item.volumes(),
                              item.variables(),
                              item.dependencies(),
                              item.checks()))
                      .toList(),
            result.existingRecipe(),
            result.nodeDependencies(),
            result.mavenDependencies(),
            result.pythonDependencies(),
            result.unknowns());
    }

    /**
     * 单个镜像定义或编排服务的构建和运行线索，环境变量仅含名称。
     */
    public record Container(String file,
        String digest,
        String service,
        String image,
        String context,
        String dockerfile,
        String target,
        String executable,
        List<String> ports,
        List<String> volumes,
        List<String> variables,
        List<String> dependencies,
        List<String> checks) {}

    /**
     * 展示工作目录和可用的构建模板。
     */
    public record BuildLocation(String workDirectory,
        List<String> templates,
        List<String> dependencies,
        List<String> entries,
        List<String> outputs,
        List<String> checks) {}
}
