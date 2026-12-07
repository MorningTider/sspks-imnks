package com.morningtider.spk.build.vo;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import java.util.List;

/**
 * 可带入其他项目草稿的构建步骤及组包来源。
 */
public record BuildRecipeConfigurationVo(String template,
    String image,
    String workDirectory,
    String artifactPath,
    String packageStep,
    String payloadIconPath,
    List<BuildPipelineStageVo> stages) {
    /**
     * 提取可复用的构建配置。
     *
     * @param revision 已审批的来源修订
     * @return 构建步骤及产物交接配置
     */
    public static BuildRecipeConfigurationVo from(BuildPipelineDto revision) {
        BuildPipelineVo pipeline = BuildPipelineVo.from(revision);
        return new BuildRecipeConfigurationVo(pipeline.template(),
            pipeline.image(),
            pipeline.workDirectory(),
            pipeline.artifactPath(),
            pipeline.packageStep(),
            pipeline.payloadIconPath(),
            pipeline.stages());
    }
}
