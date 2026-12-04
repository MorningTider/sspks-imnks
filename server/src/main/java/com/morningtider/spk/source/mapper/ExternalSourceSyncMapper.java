package com.morningtider.spk.source.mapper;

import com.morningtider.spk.source.entity.ExternalSourceSyncDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 管理第三方源发现计划并原子领取到期任务。
 */
@Mapper
public interface ExternalSourceSyncMapper {
    /**
     * 查询单个源的发现状态。
     *
     * @param id 套件源标识
     * @return 当前状态
     */
    ExternalSourceSyncDo find(@Param("id") String id);

    /**
     * 列出本轮到期的发现计划。
     *
     * @param now 当前毫秒时间戳
     * @return 到期计划
     */
    List<ExternalSourceSyncDo> due(@Param("now") long now);

    /**
     * 保存发现周期，零表示停用。
     *
     * @param id 套件源标识
     * @param minutes 周期分钟数
     * @param now 当前毫秒时间戳
     */
    void configure(@Param("id") String id,
        @Param("minutes") int minutes,
        @Param("now") long now);

    /**
     * 原子领取任务并设置下次发现时间。
     *
     * @param id 套件源标识
     * @param claimId 领取标识
     * @param now 当前毫秒时间戳
     * @return 受影响的行数
     */
    int claim(@Param("id") String id,
        @Param("claimId") String claimId,
        @Param("now") long now);

    /**
     * 记录当前领取对应的结果。
     *
     * @param state 发现结果
     * @param claimId 领取标识
     * @return 写入的行数
     */
    int finish(@Param("state") ExternalSourceSyncDo state,
        @Param("claimId") String claimId);
}
