package com.morningtider.spk.upstream.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.toolchain.ToolRequirement;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto.Onboarding;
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
    boolean containerAllowed,
    List<Container> containers,
    boolean existingRecipe,
    List<String> nodeDependencies,
    List<String> mavenDependencies,
    List<String> pythonDependencies,
    List<String> unknowns,
    boolean analysisTruncated,
    int gitlinkCount,
    @JsonIgnore List<OnboardingMatch> onboardingMatches) {
    // 节点库可随时变更，历史分析不持久化脚本，也不恢复过期的接入建议。
    public UpstreamAnalysisDto {
        onboardingMatches =
            onboardingMatches == null
                ? List.of()
                : List.copyOf(onboardingMatches);
    }

    /** 当前提交匹配的独立构建脚本和原生启动约定。 */
    public record OnboardingMatch(String id,
        String name,
        BuildScriptDto script,
        Onboarding onboarding) {}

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
     * 同一工作目录中可以使用的构建模板。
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
        public BuildLocation(String workDirectory,
            List<String> templates,
            List<String> dependencies,
            List<String> entries,
            List<String> outputs,
            List<String> checks,
            List<ToolRequirement> tools,
            SourcePlan plan) {
            this(workDirectory,
                templates,
                dependencies,
                entries,
                outputs,
                checks,
                tools,
                plan,
                null);
        }

        public BuildLocation(String workDirectory,
            List<String> templates,
            List<String> dependencies,
            List<String> entries,
            List<String> outputs,
            List<String> checks,
            List<ToolRequirement> tools) {
            this(workDirectory,
                templates,
                dependencies,
                entries,
                outputs,
                checks,
                tools,
                null);
        }

        public BuildLocation {
            tools = tools == null ? List.of() : List.copyOf(tools);
        }
    }

    /** 结构化原生入口和嵌入式网页产物路径，不含仓库命令。 */
    public record SourcePlan(String goTarget,
        String nodeEntry,
        String webDirectory,
        String webOutput) {}
}
