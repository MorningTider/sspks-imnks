package com.morningtider.spk.build.mapper;

import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.entity.BuildRecipeVersionDo;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Pin;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写项目的不可变流水线修订和单独记录的审批人。
 */
@Mapper
public interface BuildPipelineMapper {
    /** 返回最近的自动环境锁，按插入顺序排列。 */
    List<Pin> recentToolchains();

    /**
     * 识别无发布权限的试构建。
     *
     * @param taskId 任务标识
     * @return 是否为试构建
     */
    boolean isReplay(@Param("taskId") String taskId);

    /**
     * 复核试构建和原任务的绑定，防止项目撤权后继续发出 Git 凭据。
     *
     * @param taskId 原失败任务或试构建任务标识
     * @return 当前是否仍允许读取原任务仓库
     */
    boolean replayGitAllowed(@Param("taskId") String taskId);

    /**
     * 记录通过服务端校验的试构建输出摘要。
     *
     * @param taskId 试构建标识
     * @param digest 输出摘要
     * @return 变更行数
     */
    int attestReplay(@Param("taskId") String taskId,
        @Param("digest") String digest);

    /**
     * 查找尚未验证成功的修复修订。
     *
     * @param revision 修订标识
     * @return 是否应当阻止审批
     */
    boolean pendingReplay(@Param("revision") String revision);

    /**
     * 保存新的流水线草稿。
     *
     * @param revision 新修订
     * @return 插入的修订数
     */
    int insertRevision(BuildPipelineDo revision);

    /**
     * 保存套件升级成功后的备份清理设置。
     *
     * @param revision 套件修订
     */
    void insertUpgradeCleanup(BuildPipelineDo revision);

    /**
     * 保存该修订的快照规则。
     *
     * @param revision 已创建的组包修订
     */
    void insertUpgradePolicy(BuildPipelineDo revision);

    /**
     * 按修订保存升级预检、就绪和脚本副本规则。
     *
     * @param revision 组包修订
     */
    void insertUpgradeRules(BuildPipelineDo revision);

    /**
     * 查询项目近期的流水线修订。
     *
     * @param projectId 项目标识
     * @return 最近 50 个修订
     */
    List<BuildPipelineDo> findRevisions(@Param("projectId") String projectId);

    /**
     * 查询指定项目的一份修订。
     *
     * @param projectId 项目标识
     * @param id 修订标识
     * @return 匹配的修订
     */
    // prettier-ignore
    BuildPipelineDo findRevision(@Param("projectId") String projectId
            , @Param("id") String id);

    /**
     * 读取任务锁定的流水线修订。
     *
     * @param taskId 构建任务标识
     * @return 固定修订，旧任务返回空
     */
    BuildPipelineDo findTaskRevision(@Param("taskId") String taskId);

    /**
     * 入队时固定已合入本次更新说明的 INFO。
     *
     * @param taskId 构建任务标识
     * @param packageInfo 任务专用套件声明
     */
    // prettier-ignore
    void insertTaskInfo(@Param("taskId") String taskId
            , @Param("packageInfo") String packageInfo);

    /**
     * 为 Worker 领取和制品回传校验读取同一份任务快照。
     *
     * @param taskId 构建任务标识
     * @return 任务使用的修订，未生成说明时沿用审批原文
     */
    BuildPipelineDo findTaskExecutionRevision(@Param("taskId") String taskId);

    /**
     * 记录首次审批。
     *
     * @param projectId 项目标识
     * @param id 修订标识
     * @param actor 审批人
     */
    // prettier-ignore
    void approve(@Param("projectId") String projectId
            , @Param("id") String id
            , @Param("actor") String actor);
    /**
     * 保存一个已验证的自定义阶段。
     *
     * @param revision 修订标识
     * @param position 执行顺序
     * @param stage 阶段配置
     */
    void insertToolchain(@Param("revision") String revision,
        @Param("position") int position,
        @Param("stage") BuildPipelineStageDto stage);
    /** 写入执行步骤。 */
    void insertStage(@Param("revision") String revision,
        @Param("position") int position,
        @Param("stage") BuildPipelineStageDto stage);

    /**
     * 标记需要隔离 BuildKit 的构建步骤。
     *
     * @param revision 修订标识
     * @param position 步骤位置
     */
    // prettier-ignore
    void insertBuildkitStage(@Param("revision") String revision
            , @Param("position") int position);

    /**
     * 保存已固定到步骤的依赖归档摘要。
     *
     * @param revision 修订标识
     * @param position 步骤位置
     * @param sha256 归档摘要
     */
    void insertStageDependency(@Param("revision") String revision,
        @Param("position") int position,
        @Param("sha256") String sha256);

    /**
     * 保存修订中声明的命名归档输入。
     *
     * @param revision 修订标识
     * @param position 步骤位置
     * @param inputName 归档输入名
     */
    void insertStageArchiveInput(@Param("revision") String revision,
        @Param("position") int position,
        @Param("inputName") String inputName);

    /**
     * 固定任务收到的归档。
     *
     * @param taskId 构建任务标识
     * @param inputName 归档输入名
     * @param sha256 实际归档摘要
     */
    void insertTaskArchive(@Param("taskId") String taskId,
        @Param("inputName") String inputName,
        @Param("sha256") String sha256);

    /**
     * 读取任务已固定的单个归档摘要。
     *
     * @param taskId 构建任务标识
     * @param inputName 归档输入名
     * @return 已绑定的摘要，未绑定时返回空
     */
    String findTaskArchive(@Param("taskId") String taskId,
        @Param("inputName") String inputName);

    /**
     * 读取已解析归档输入的任务步骤。
     *
     * @param taskId 构建任务标识
     * @return Worker 按原协议读取的步骤列表
     */
    List<BuildPipelineStageDto> findTaskStages(@Param("taskId") String taskId);

    /**
     * 读取指定修订的执行阶段。
     *
     * @param revision 修订标识
     * @return 按执行顺序排列的阶段
     */
    List<BuildPipelineStageDto> findStages(@Param("revision") String revision);

    /**
     * 为该配方发布下一版本。重复发布相同来源时保留已有记录。
     *
     * @param recipeKey 配方标识
     * @param projectId 来源项目
     * @param revisionId 来源修订
     * @param publishedBy 发布者
     * @param publishedAt 发布时间
     */
    void insertRecipeVersion(@Param("recipeKey") String recipeKey,
        @Param("projectId") String projectId,
        @Param("revisionId") String revisionId,
        @Param("publishedBy") String publishedBy,
        @Param("publishedAt") long publishedAt);

    /**
     * 查询配方发布记录。参数为空时读取配方目录。
     *
     * @param recipeKey 待匹配的配方标识
     * @param projectId 待匹配的来源项目
     * @param revisionId 待匹配的来源修订
     * @return 按标识及版本排列的记录
     */
    List<BuildRecipeVersionDo> findRecipeVersions(@Param("recipeKey") String recipeKey,
        @Param("projectId") String projectId,
        @Param("revisionId") String revisionId);

    /**
     * 读取指定配方版本所固定的流水线修订。
     *
     * @param recipeKey 配方标识
     * @param version 发布版本
     * @return 固定的审批修订
     */
    BuildPipelineDo findRecipeRevision(@Param("recipeKey") String recipeKey,
        @Param("version") int version);
    /** 保存版本化步骤的执行上限。 */
    void insertLimits(@Param("revision") String revision,
        @Param("position") int position,
        @Param("stage") BuildPipelineStageDto stage);

    /**
     * 仅为通过阶段检查的独立脚本试构建保存一次执行证据。
     *
     * @param taskId 试构建标识
     * @param digest 固定输入和执行阶段的摘要
     * @return 更新行数
     */
    int attestScript(@Param("taskId") String taskId,
        @Param("digest") String digest);
}
