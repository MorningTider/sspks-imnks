package com.morningtider.spk.build.mapper;

import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 原子更新项目授权和固定任务输入。 */
@Mapper
public interface BuildEnvironmentMapper {
    /** 存在已开启自动目录的项目时按周期刷新。 */
    boolean usesDirectory();

    /** 查询已冻结的目标平台。 */
    String target(@Param("task") String task);

    /** 检查项目仍存在。 */
    boolean exists(@Param("project") String project);
    /** 未登记返回空值。 */
    String read(@Param("project") String project);
    /** 仅替换前一修订。 */
    int save(@Param("project") String project,
        @Param("plan") BuildEnvironmentPlan plan,
        @Param("candidates") String candidates,
        @Param("actor") String actor,
        @Param("now") long now);
    /** 任务创建后不再修改授权。 */
    void freeze(@Param("task") String task, @Param("plan") String plan);
    /** 重试只读原快照。 */
    String forTask(@Param("task") String task);
}
