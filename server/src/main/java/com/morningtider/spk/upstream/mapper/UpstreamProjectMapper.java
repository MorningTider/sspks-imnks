package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 上游项目配置的持久化接口。
 */
@Mapper
public interface UpstreamProjectMapper extends BaseMapper<UpstreamProjectDo> {
    /** 删除无活动任务及调用者的项目。 */
    int deleteIdle(@Param("id") String id);

    /** 移除项目的旧版调度。 */
    void deleteSchedule(@Param("id") String id);

    /** 移除项目的候选附件缓存。 */
    void deleteObservationAssets(@Param("id") String id);

    /** 移除项目的自动构建配置。 */
    void deleteAutomation(@Param("id") String id);

    /** 移除项目的自动构建检测基准。 */
    void deleteAutomationBaseline(@Param("id") String id);

    /** 移除项目的配方生成策略。 */
    void deleteRecipePolicy(@Param("id") String id);

    /** 移除项目的配方生成记录。 */
    void deleteRecipeCalls(@Param("id") String id);

    /** 移除由该项目发布的配方目录修订。 */
    void deleteRecipeVersions(@Param("id") String id);

    /** 移除项目配方的步骤和脚本。 */
    void deletePipelineStages(@Param("id") String id);

    /** 移除项目配方和打包配置。 */
    void deletePipelineRevisions(@Param("id") String id);

    String releaseAssetSuffix(@Param("project") String project);

    void saveReleaseAssetSuffix(@Param("project") String project,
        @Param("suffix") String suffix);

    Boolean includePrereleases(@Param("project") String project);

    void savePrereleasePolicy(@Param("project") String project,
        @Param("enabled") boolean enabled);

    String deploymentPolicy(@Param("project") String project);

    void saveDeploymentPolicy(@Param("project") String project,
        @Param("policy") String policy);
}
