package com.morningtider.spk.upstream.service;

/**
 * 管理项目检测周期和到期状态。
 */
public interface UpstreamScheduleService {
    /**
     * 获取项目单独配置的检测间隔。
     *
     * @param id 项目标识
     * @return 分钟数，零表示跟随平台
     */
    int interval(String id);

    /**
     * 设置项目检测周期。
     *
     * @param id 项目标识
     * @param minutes 分钟数，零表示跟随平台
     * @return 保存后的分钟数
     */
    int setInterval(String id, int minutes);

    /**
     * 尝试领取当前调度轮次的项目检测。
     *
     * @param id 项目标识
     * @param now 当前 Unix 毫秒时间
     * @return 项目是否可以在本轮检测
     */
    boolean claim(String id, long now);
}
