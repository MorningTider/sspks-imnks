package com.morningtider.spk.feedhealth.service;

import com.morningtider.spk.feedhealth.dto.FeedHealthDto;
import com.morningtider.spk.feedhealth.exception.FeedHealthException;

/**
 * 管理公开目录的独立巡检计划，手动复测仅请求选定的来源。
 */
public interface FeedHealthService {
    /**
     * 查询设置与报告，不发起网络请求。
     *
     * @param id 来源标识
     * @return 已保存的设置与最近报告
     * @throws FeedHealthException 未授权公开聚合或记录损坏
     */
    FeedHealthDto get(String id);

    /**
     * 按上一次读取的修订保存计划。
     *
     * @param id 来源标识
     * @param revision 上次读取到的巡检修订
     * @param model 完整机型标识
     * @param intervalMinutes 间隔分钟数，零表示关闭定时巡检
     * @return 更新后的设置和适用报告
     * @throws FeedHealthException 配置无效或修订已变更
     */
    FeedHealthDto save(String id,
        String revision,
        String model,
        int intervalMinutes);

    /**
     * 更改巡检模式，正数预算代表显式授权完整下载。
     *
     * @param id 来源标识
     * @param revision 计划修订
     * @param model 完整机型标识
     * @param intervalMinutes 间隔分钟数
     * @param budgetMiB 每次完整下载预算，零为抽样，省略时保留已保存的值
     * @return 保存后的计划
     */
    FeedHealthDto save(String id,
        String revision,
        String model,
        int intervalMinutes,
        Integer budgetMiB);

    /**
     * 执行单次管理员复测。
     *
     * @param id 来源标识
     * @param revision 当前巡检修订
     * @return 新的巡检报告
     * @throws FeedHealthException 未获授权、设置冲突或任务繁忙
     */
    FeedHealthDto check(String id, String revision);

    /**
     * 顺序轮询到期来源，保持固定并发上限。
     */
    void runDue();
}
