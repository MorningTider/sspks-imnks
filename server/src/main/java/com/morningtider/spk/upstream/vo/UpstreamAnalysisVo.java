package com.morningtider.spk.upstream.vo;

import com.morningtider.spk.build.toolchain.ToolRequirement;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.OnboardingMatch;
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
    List<String> unknowns,
    boolean analysisTruncated,
    int gitlinkCount,
    List<OnboardingMatch> onboardingMatches) {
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
                        location.checks(),
                        location.tools(),
                        sourcePlan(location.plan()),
                        location.packageMode()))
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
                              item.compatibleDigest(),
                              item.adaptationDigest(),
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
                              item.checks(),
                              item.buildArguments() == null
                                  ? List.of()
                                  : item.buildArguments(),
                              item.dataMounts() == null
                                  ? List.of()
                                  : item.dataMounts(),
                              launch(item.nativeLaunch())))
                      .toList(),
            result.existingRecipe(),
            result.nodeDependencies(),
            result.mavenDependencies(),
            result.pythonDependencies(),
            result.unknowns(),
            result.analysisTruncated(),
            result.gitlinkCount(),
            result.onboardingMatches());
    }

    private static NativeLaunch launch(UpstreamAnalysisDto.NativeLaunch source) {
        return source == null
            ? null
            : new NativeLaunch(source.directory(),
                  source.program(),
                  source.runtime(),
                  source.arguments(),
                  source.environment());
    }

    /**
     * 单个镜像定义或编排服务的构建和运行线索，环境变量仅含名称。
     */
    public record Container(String file,
        String digest,
        String compatibleDigest,
        String adaptationDigest,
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
        List<String> checks,
        List<String> buildArguments,
        List<String> dataMounts,
        NativeLaunch nativeLaunch) {}

    /** 经过约束的原生运行参数。仅允许端口、数据目录标记和前台模式。 */
    public record NativeLaunch(String directory,
        String program,
        String runtime,
        List<String> arguments,
        List<String> environment) {}

    /**
     * 展示工作目录和可用的构建模板。
     */
    public record BuildLocation(String workDirectory,
        List<String> templates,
        List<String> dependencies,
        List<String> entries,
        List<String> outputs,
        List<String> checks,
        List<ToolRequirement> tools,
        SourcePlan plan,
        String packageMode) {
        public BuildLocation {
            tools = tools == null ? List.of() : List.copyOf(tools);
        }
    }

    private static SourcePlan sourcePlan(UpstreamAnalysisDto.SourcePlan plan) {
        return plan == null
            ? null
            : new SourcePlan(plan.goTarget(),
                  plan.nodeEntry(),
                  plan.webDirectory(),
                  plan.webOutput());
    }

    /** 结构化原生入口和嵌入式网页产物路径，不含仓库命令。 */
    public record SourcePlan(String goTarget,
        String nodeEntry,
        String webDirectory,
        String webOutput) {}
}
