package com.morningtider.spk.upstream.mapper;

import com.morningtider.spk.upstream.entity.ReleaseStatusDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 持久化上游版本及重发批次，不保存仓库凭据或下载链接。 */
@Mapper
public interface ReleaseTrackingMapper {
    /** 读取一个项目的最新跟踪状态。 */
    ReleaseStatusDo find(@Param("project") String project);

    /** 切换到非标签来源时清除旧状态。 */
    void clear(@Param("project") String project);

    /** 回填缺失项目，并复查没有关联过运行的历史重发提示。 */
    List<String> missing();

    /** 取同一仓库的历史成功根运行，只返回候选字段。 */
    List<String> successful(@Param("project") String project,
        @Param("repository") String repository);

    /** 保存与本次观测同事务的状态。 */
    void save(ReleaseStatusDo state);

    /** 关联已入队运行及其不可变输入。 */
    void bind(@Param("run") String run, @Param("s") ReleaseStatusDo state);

    /** 查找同一次重发、同一入口下已处理或在途的运行。 */
    String matched(@Param("s") ReleaseStatusDo state,
        @Param("entry") String entry,
        @Param("resources") String resources);

    /** 发布时再次核对根运行及观察到的内容。 */
    boolean stale(@Param("run") String run);

    /** 查询关联运行是否属于同标签重发批次。 */
    boolean reissued(@Param("run") String run);
}
