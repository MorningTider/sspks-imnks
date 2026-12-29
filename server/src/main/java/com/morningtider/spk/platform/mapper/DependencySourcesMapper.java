package com.morningtider.spk.platform.mapper;

import com.morningtider.spk.platform.entity.DependencySourcesDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 更新全局依赖源策略时比较原修订号。
 */
@Mapper
public interface DependencySourcesMapper {
    /** 一次构建回传的各出口汇总。 */
    record ActivityRow(long reportedAt, String samplesJson) {}

    /** 读取最近的下载统计。 */
    List<ActivityRow> activity();

    /** 同一尝试的重复回执不重复计数。 */
    void saveActivity(@Param("task") String task,
        @Param("attempt") String attempt,
        @Param("time") long time,
        @Param("samples") String samples);

    /** 只保留最近 50 次有统计的尝试。 */
    void pruneActivity();

    /**
     * 获取当前全局策略。
     *
     * @return 当前策略记录
     */
    DependencySourcesDo current();

    /**
     * 仅在修订号相同时替换整份策略并递增修订号。
     *
     * @param revision 原修订号
     * @param catalog 部署授权摘要
     * @param groups 依赖源分组
     * @param actor 当前管理员
     * @param time 修改时间戳
     * @return 更新行数
     */
    int save(@Param("revision") long revision,
        @Param("catalog") String catalog,
        @Param("groups") String groups,
        @Param("actor") String actor,
        @Param("time") long time);
}
