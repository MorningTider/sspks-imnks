package com.morningtider.spk.ai.mapper;

import com.morningtider.spk.ai.dto.AiRecipeCallDto;
import com.morningtider.spk.ai.entity.AiRecipePolicyDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 持久化候选配方调用统计。
 */
@Mapper
public interface AiRecipeCallMapper {
    /**
     * 在预算范围内预留一次调用。
     *
     * @param project 项目标识
     * @param call 调用标识与模型
     * @param dayStart UTC 当日开始时间
     * @param dailyCalls 每日调用上限，可为空
     * @return 是否成功预留一次调用
     */
    int reserve(@Param("project") String project,
        @Param("call") AiRecipeCallDto call,
        @Param("dayStart") long dayStart,
        @Param("dailyCalls") Integer dailyCalls);

    /**
     * 保存已预留调用的结果。
     *
     * @param call 调用结果及用量
     */
    void finish(@Param("call") AiRecipeCallDto call);

    /**
     * 读取项目的模型策略。
     *
     * @param project 项目标识
     * @return 已保存的策略
     */
    AiRecipePolicyDo policy(@Param("project") String project);

    /**
     * 更新已有项目的调用策略。
     *
     * @param project 项目标识
     * @param policy 新策略
     * @return 受影响的记录数
     */
    int savePolicy(@Param("project") String project,
        @Param("policy") AiRecipePolicyDo policy);

    /**
     * 删除项目级策略。
     *
     * @param project 项目标识
     */
    void clearPolicy(@Param("project") String project);

    /**
     * 读取项目最近的调用记录。
     *
     * @param project 项目标识
     * @return 从近到远的至多五十条调用
     */
    List<AiRecipeCallDto> recent(@Param("project") String project);

    /**
     * 读取同一项目 UTC 当日已写入的其他调用，供费用阈值检查。
     *
     * @param project 项目标识
     * @param dayStart UTC 当日开始时间
     * @param dayEnd UTC 次日开始时间
     * @param current 本次调用标识
     * @return 当日其他调用及用量
     */
    List<AiRecipeCallDto> earlierCalls(@Param("project") String project,
        @Param("dayStart") long dayStart,
        @Param("dayEnd") long dayEnd,
        @Param("current") String current);
}
