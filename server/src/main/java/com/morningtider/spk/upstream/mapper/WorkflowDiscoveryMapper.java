package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.dto.WorkflowDiscoveryDto;
import com.morningtider.spk.upstream.entity.WorkflowDiscoveryDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 识别请求按项目去重。耗时的远程操作不在写事务中进行。
 */
@Mapper
public interface WorkflowDiscoveryMapper {
    /**
     * 保存首次请求或重做之前已完成的分析。
     *
     * @param request 识别请求
     * @return 新受理的数量
     */
    int submit(WorkflowDiscoveryDo request);
    /**
     * 读取已受理的回执。
     *
     * @param project 项目标识
     * @return 回执，尚未提交时为空
     */
    WorkflowDiscoveryDto receipt(@Param("project") String project);
    /**
     * 读取可领取的任务。
     *
     * @param now 当前毫秒时间
     * @return 最早的未完成任务
     */
    WorkflowDiscoveryDo next(@Param("now") long now);
    /**
     * 并发领取时只有一个执行者能取得租约。
     *
     * @param id 请求标识
     * @param now 当前毫秒时间
     * @param until 租约到期时间
     * @return 领取数
     */
    int claim(@Param("id") String id,
        @Param("now") long now,
        @Param("until") long until);
    /**
     * 只更新当前领取的任务并清空快照。
     *
     * @param id 请求标识
     * @param until 对应租约
     * @param commit 成功解析的固定提交
     * @param message 失败摘要
     */
    void finish(@Param("id") String id,
        @Param("until") long until,
        @Param("commit") String commit,
        @Param("message") String message);
}
