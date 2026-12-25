package com.morningtider.spk.upstream.dto;

import com.morningtider.spk.build.toolchain.ToolRequirement;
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
    boolean analysisTruncated) {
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
        List<ToolRequirement> tools) {
        public BuildLocation {
            tools = tools == null ? List.of() : List.copyOf(tools);
        }
    }
}
