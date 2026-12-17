package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 上游项目配置的持久化接口。
 */
@Mapper
public interface UpstreamProjectMapper extends BaseMapper<UpstreamProjectDo> {
    /** 新增同一软件的工作区流水线。 */
    void attach(@Param("workflow") String workflow,
        @Param("project") String project);

    /** 查找工作区所属软件。 */
    String parentId(@Param("workflow") String workflow);

    /** 查找所属软件的当前名称。 */
    String parentName(@Param("workflow") String workflow);

    /** 删除软件前检查独立流程。 */
    boolean hasMembers(@Param("project") String project);

    record ScheduleRow(String projectId,
        String projectName,
        String entryId,
        String name,
        String status,
        String calendarJson,
        int intervalMinutes,
        String defaultZone,
        Long nextAt,
        Long lastAt) {}

    long countSchedules(@Param("keyword") String keyword,
        @Param("status") String status,
        @Param("projectId") String projectId,
        @Param("platformEnabled") boolean platformEnabled,
        @Param("platformZone") String platformZone,
        @Param("platformNext") Long platformNext);

    List<ScheduleRow> pageSchedules(@Param("keyword") String keyword,
        @Param("status") String status,
        @Param("projectId") String projectId,
        @Param("platformEnabled") boolean platformEnabled,
        @Param("platformZone") String platformZone,
        @Param("platformNext") Long platformNext,
        @Param("offset") long offset,
        @Param("limit") int limit);

    /** 统计符合条件的项目。 */
    long countPage(@Param("keyword") String keyword,
        @Param("source") String source,
        @Param("policy") String policy,
        @Param("kind") String kind);

    /** 按关键字、版本来源和项目类型分页读取。 */
    List<UpstreamProjectDo> page(@Param("keyword") String keyword,
        @Param("source") String source,
        @Param("policy") String policy,
        @Param("kind") String kind,
        @Param("offset") long offset,
        @Param("limit") int limit);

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
