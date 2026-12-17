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
