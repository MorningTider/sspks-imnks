package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.dto.WorkflowOnboardingDto;
import com.morningtider.spk.upstream.entity.WorkflowOnboardingDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 同一项目的未完成接入请求不可覆盖。
 */
@Mapper
public interface WorkflowOnboardingMapper {
    /**
     * 仅在没有处理中任务时保存新请求。
     *
     * @param task 提交的请求记录
     * @return 保存的记录数
     */
    int submit(WorkflowOnboardingDo task);
    /**
     * 同一请求重复提交时比较已保存内容。
     *
     * @param project 当前项目标识
     * @return 项目最近的请求
     */
    WorkflowOnboardingDo read(@Param("project") String project);
    /**
     * 读取回执，不加载脚本和配方。
     *
     * @param project 当前项目标识
     * @return 不含请求正文的接入回执
     */
    WorkflowOnboardingDto receipt(@Param("project") String project);
    /**
     * 按提交顺序查找尚未应用的任务。
     *
     * @return 最早的待处理任务，无任务时为空
     */
    WorkflowOnboardingDo next();
    /**
     * 在初始化事务中锁定该请求。
     *
     * @param id 记录标识
     * @return 领取数，未领取到时为零
     */
    int claim(@Param("id") String id);
    /**
     * 完成时清除正文，只能更新仍属于当前请求的记录。
     *
     * @param id 记录标识
     * @param error 失败摘要，成功时为空
     * @return 更新数，已被替换时为零
     */
    int finish(@Param("id") String id, @Param("error") String error);
}
