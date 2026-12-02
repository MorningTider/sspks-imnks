package com.morningtider.spk.source.service;

import com.morningtider.spk.source.dto.ExternalSourceSyncDto;

/**
 * 配置及执行仅发现模式的第三方源定时同步。
 */
public interface ExternalSourceSyncService {
    /**
     * 获取给定源的计划和最近结果。
     *
     * @param id 套件源标识
     * @return 同步状态
     */
    ExternalSourceSyncDto state(String id);

    /**
     * 保存发现周期。
     *
     * @param id 套件源标识
     * @param minutes 周期分钟数，零表示停用
     * @return 更新后的同步状态
     */
    ExternalSourceSyncDto configure(String id, int minutes);

    /**
     * 执行当前到期的同步计划。
     *
     * @param now 当前毫秒时间戳
     */
    void runDue(long now);
}
