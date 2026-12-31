package com.morningtider.spk.ai.mapper;

import com.morningtider.spk.ai.dto.AiRecipeRepairRecordDto;
import com.morningtider.spk.ai.dto.AiReusableRepairDto;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存失败任务候选修复和停止状态。
 */
@Mapper
public interface AiRecipeRepairMapper {
    /**
     * 筛选相同固定输入且有效的原始建议，调用方还要复核失败阶段日志。
     *
     * @param project 当前项目
     * @param taskId 当前失败任务
     * @return 具有审批和输出证据的候选
     */
    List<AiReusableRepairDto> candidates(@Param("project") String project,
        @Param("taskId") String taskId);

    /**
     * 同一失败任务对同一历史建议只允许复用一次。
     *
     * @param repair 本次新建议
     * @param taskId 当前失败任务
     * @param source 原始建议标识
     * @return 新增记录数
     */
    int reuse(@Param("repair") String repair,
        @Param("taskId") String taskId,
        @Param("source") String source);

    /**
     * 仅对仍为失败状态且有额度的任务预留一次修复。
     *
     * @param id 修复标识
     * @param taskId 任务标识
     * @param revision 修订标识
     * @param startedAt 开始时间
     * @param maxAttempts 最大尝试次数
     * @return 是否成功预留
     */
    int reserve(@Param("id") String id,
        @Param("taskId") String taskId,
        @Param("revision") String revision,
        @Param("startedAt") long startedAt,
        @Param("maxAttempts") int maxAttempts);

    /**
     * 记录修复结束状态与建议改动。
     *
     * @param id 修复标识
     * @param status 处理结果
     * @param changes 已列出的修改内容
     */
    void finish(@Param("id") String id,
        @Param("status") String status,
        @Param("changes") String changes);

    /**
     * 统计任务已使用的修复次数。
     *
     * @param taskId 任务标识
     * @return 已预留的修复次数
     */
    int count(@Param("taskId") String taskId);

    /**
     * 复用失败任务的固定提交与输入，仅复制仍获授权的 Git 凭证标识。
     *
     * @param original 原任务标识
     * @param taskId 试构建标识
     * @param revision 新修订标识
     * @param queuedAt 入队时间
     * @return 新增行数
     */
    int enqueue(@Param("original") String original,
        @Param("taskId") String taskId,
        @Param("revision") String revision,
        @Param("queuedAt") String queuedAt);

    /**
     * 复制原任务的输入归档摘要。
     *
     * @param original 原任务标识
     * @param taskId 试构建标识
     */
    void copyInputs(@Param("original") String original,
        @Param("taskId") String taskId);

    /**
     * 限制每条修复建议只能产生一次试构建。
     *
     * @param repair 建议标识
     * @param taskId 试构建标识
     * @param revision 新草稿标识
     * @param actor 经办人
     * @return 新增行数
     */
    int register(@Param("repair") String repair,
        @Param("taskId") String taskId,
        @Param("revision") String revision,
        @Param("actor") String actor);

    /**
     * 查询原项目中的建议与对应的试构建进展。
     *
     * @param project 项目标识
     * @param taskId 失败任务标识
     * @return 建议及校验结果
     */
    List<AiRecipeRepairRecordDto> list(@Param("project") String project,
        @Param("taskId") String taskId);

    /**
     * 登记一次脚本重放，原任务无配方修订。
     *
     * @param repair 建议标识
     * @param taskId 新任务标识
     * @param actor 管理员
     * @return 插入行数
     */
    int registerScript(@Param("repair") String repair,
        @Param("taskId") String taskId,
        @Param("actor") String actor);

    /**
     * 校验原脚本与执行证据仍匹配后，保存一次人工审批记录。
     *
     * @param project 项目标识
     * @param original 失败任务
     * @param repair 修复建议
     * @param actor 审批管理员
     * @return 通过审批的记录数
     */
    int approveScript(@Param("project") String project,
        @Param("original") String original,
        @Param("repair") String repair,
        @Param("actor") String actor);
}
