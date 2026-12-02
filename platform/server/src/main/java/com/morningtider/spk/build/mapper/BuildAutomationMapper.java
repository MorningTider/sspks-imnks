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
}
