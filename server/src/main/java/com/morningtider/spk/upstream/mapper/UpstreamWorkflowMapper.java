package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存项目当前使用的编排修订。
 */
@Mapper
public interface UpstreamWorkflowMapper extends BaseMapper<UpstreamWorkflowDo> {
    /**
     * 仅替换仍与读取快照相同的步骤及修订标识，保留全部调度配置。
     *
     * @param previous 原流程快照
     * @param revision 新流程修订
     * @param steps 已替换配方的步骤
     * @return 成功修改的流程数量
     */
    public int migrateSteps(@Param("previous") UpstreamWorkflowDo previous,
        @Param("revision") String revision,
        @Param("steps") String steps);

    /**
     * 记录迁移前后配方和等价的调度修订。
     *
     * @param previous 原流程快照
     * @param revision 新流程修订
     * @param fromRecipe 原配方修订
     * @param toRecipe 新配方修订
     * @param actor 管理员账号
     * @param changedAt 切换时间（Unix 毫秒）
     */
    public void recordToolchainMigration(@Param("previous") UpstreamWorkflowDo previous,
        @Param("revision") String revision,
        @Param("fromRecipe") String fromRecipe,
        @Param("toRecipe") String toRecipe,
        @Param("actor") String actor,
        @Param("changedAt") long changedAt);

    /**
     * 核对本次回退是否严格还原上一笔迁移。
     *
     * @param projectId 项目标识
     * @param revision 当前流程修订
     * @param fromRecipe 当前配方修订
     * @param toRecipe 计划恢复的配方修订
     * @return 是否与本次迁移记录相反
     */
    public boolean reversesToolchainMigration(@Param("projectId") String projectId,
        @Param("revision") String revision,
        @Param("fromRecipe") String fromRecipe,
        @Param("toRecipe") String toRecipe);

    /**
     * 读取仅因工具锁迁移或回退而替换的旧修订，供按变更触发的调度去重。
     *
     * @param projectId 项目标识
     * @param revision 当前流程修订
     * @return 可复用的历史流程修订
     */
    public List<String> previousToolchainRevisions(@Param("projectId") String projectId,
        @Param("revision") String revision);

    /** 对已运行的标签忽略同名更新。 */
    public boolean tagOnly(@Param("id") String id);

    /** 启用按标签名去重的调度策略。 */
    public void trackTags(@Param("id") String id);

    /** 恢复按完整输入去重的调度策略。 */
    public void trackContent(@Param("id") String id);

    /** 查询流水线创建人的账号。 */
    public String creator(@Param("projectId") String projectId);

    /** 首次保存时记录创建人，已有记录继续使用原账号。 */
    public void recordCreator(@Param("projectId") String projectId,
        @Param("username") String username);

    /** 删除没有活动运行或其他流程引用的编排配置。 */
    public int deleteIdleConfiguration(@Param("id") String id);

    /** 查询已启用且仍需领取的独立流水线调度。 */
    public List<String> dueWorkspaceSchedules(@Param("now") long now);

    /** 在启用且到期时推进触发节点下一次运行时间。 */
    public int claimWorkspaceSchedule(@Param("id") String id,
        @Param("now") long now);

    /** 查询项目外部触发令牌的摘要。 */
    public String triggerDigest(@Param("projectId") String projectId);

    /** 保存或轮换项目令牌摘要。 */
    public void saveTrigger(@Param("projectId") String projectId,
        @Param("digest") String digest);

    /** 关闭项目外部触发入口。 */
    public void removeTrigger(@Param("projectId") String projectId);
}
