package com.morningtider.spk.build.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.build.entity.BuildAutomationDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存自动构建配置与已处理的固定提交。
 */
@Mapper
public interface BuildAutomationMapper extends BaseMapper<BuildAutomationDo> {
    /**
     * 读取首次观测的基准提交。
     *
     * @param project 项目标识
     * @return 不设基准时为空引用，等待首次观测时为空字符串
     */
    String baseline(@Param("project") String project);

    /**
     * 将项目置为等待首次观测。
     *
     * @param project 项目标识
     */
    void resetBaseline(@Param("project") String project);

    /**
     * 保存尚未记录的基准提交。
     *
     * @param project 项目标识
     * @param commit 已观测的提交 SHA
     */
    void recordBaseline(@Param("project") String project,
        @Param("commit") String commit);

    /**
     * 关闭仅记录首次候选的策略。
     *
     * @param project 项目标识
     */
    void clearBaseline(@Param("project") String project);

    /**
     * 查询固定提交是否已按此修订处理。
     *
     * @param project 项目标识
     * @param pipeline 流水线修订
     * @param commit 提交 SHA
     * @return 已生成任务标识
     */
    String findRun(@Param("project") String project,
        @Param("pipeline") String pipeline,
        @Param("commit") String commit);

    /**
     * 关联本轮自动构建的提交和任务。
     *
     * @param project 项目标识
     * @param pipeline 流水线修订
     * @param commit 提交 SHA
     * @param task 构建任务标识
     */
    void saveRun(@Param("project") String project,
        @Param("pipeline") String pipeline,
        @Param("commit") String commit,
        @Param("task") String task);
    /**
     * 读取采用当前流水线的最近一次自动入队任务。
     *
     * @param project 项目标识
     * @param pipeline 流水线修订标识
     * @return 最近的构建任务标识
     */
    String latestRun(@Param("project") String project,
        @Param("pipeline") String pipeline);

    /**
     * 查询自动发布要求的 DS920+ 构建号。
     *
     * @param project 项目标识
     * @return 要求验证的版本，未启用时为空
     */
    String publishFirmware(@Param("project") String project);

    /**
     * 启用指定 DSM 构建号的自动发布。
     *
     * @param project 项目标识
     * @param firmware 验证目标版本
     */
    void enablePublish(@Param("project") String project,
        @Param("firmware") String firmware);

    /**
     * 关闭项目的自动发布。
     *
     * @param project 项目标识
     */
    void disablePublish(@Param("project") String project);

    /**
     * 暂停自动构建及发布。
     *
     * @param project 项目标识
     * @return 发生变化的配置数
     */
    int pauseProject(@Param("project") String project);

    /**
     * 撤销项目现有任务的自动发布资格。
     *
     * @param project 项目标识
     */
    void revokeAutomaticTasks(@Param("project") String project);

    Boolean keepLatestQueued(@Param("project") String project);

    void saveQueuePolicy(@Param("project") String project,
        @Param("keepLatest") boolean keepLatest);

    /**
     * 取消尚未领取的自动任务。
     *
     * @param project 项目标识
     * @param task 需要保留的任务，可为空
     * @return 已取消的任务数
     */
    int supersedeQueued(@Param("project") String project,
        @Param("task") String task);
}
