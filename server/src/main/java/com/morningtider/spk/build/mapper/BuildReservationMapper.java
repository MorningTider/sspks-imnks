package com.morningtider.spk.build.mapper;

import com.morningtider.spk.build.entity.BuildReservationDo;
import com.morningtider.spk.build.entity.BuildTaskDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 读写与任务领取事务绑定的构建资源预留。 */
@Mapper
public interface BuildReservationMapper {
    /** 在事务读取策略或时间之前先取得 SQLite 写锁，不改动任何预留。 */
    int acquireWriter();

    /** 同时统计全局、宿主和当前账号的活动租约。 */
    BuildReservationDo.Usage usage(@Param("host") String host,
        @Param("worker") String worker,
        @Param("now") long now);

    /** 读取最近八次带实测数据的历史峰值。 */
    BuildReservationDo.Peak peak(@Param("task") BuildTaskDo task);

    /** 新增构建预留。 */
    void reserve(@Param("attempt") String attempt,
        @Param("budget") BuildReservationDo budget);

    /** 替换镜像任务的旧预留。 */
    void reserveImage(@Param("id") String id,
        @Param("attempt") String attempt,
        @Param("budget") BuildReservationDo budget);

    /** 仅更新仍归当前节点持有的同一次尝试。 */
    int sample(@Param("id") String id,
        @Param("lease") String lease,
        @Param("host") String host,
        @Param("memory") Long memory,
        @Param("cpu") Integer cpu,
        @Param("now") long now);
}
