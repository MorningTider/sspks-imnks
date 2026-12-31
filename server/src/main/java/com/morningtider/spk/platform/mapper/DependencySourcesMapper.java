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
    /**
     * 在检查目录、出口与代理引用前取得事务写锁。
     *
     * @return 锁定的行数
     */
    int lock();

    /**
     * 按独立的目录修订替换授权副本。
     *
     * @param previous 原目录修订
     * @param digest 新目录摘要
     * @param content 新目录完整内容
     * @param actor 管理员
     * @param time 保存时间
     * @return 影响行数
     */
    int saveCatalog(@Param("previous") long previous,
        @Param("digest") String digest,
        @Param("content") String content,
        @Param("actor") String actor,
        @Param("time") long time);

    /**
     * 路由内容没有改变时只更新绑定，不增加路由修订。
     *
     * @param digest 已复核的目录摘要
     * @return 影响行数
     */
    int bindCatalog(@Param("digest") String digest);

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
