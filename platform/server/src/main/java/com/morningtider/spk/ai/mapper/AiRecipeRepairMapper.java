package com.morningtider.spk.ai.mapper;

import com.morningtider.spk.ai.dto.AiRecipeRepairRecordDto;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存失败任务候选修复和停止状态。
 */
@Mapper
public interface AiRecipeRepairMapper {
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

    List<AiRecipeRepairRecordDto> list(@Param("project") String project,
        @Param("taskId") String taskId);
}
