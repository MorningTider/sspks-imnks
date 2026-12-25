package com.morningtider.spk.feedhealth.vo;

import com.morningtider.spk.feedhealth.dto.FeedHealthDto;
import com.morningtider.spk.feedhealth.dto.FeedHealthDto.Report;

/**
 * 供管理页面展示的巡检计划与最新结果，隐藏租约和候选目录。
 */
public record FeedHealthVo(String revision,
    String model,
    int intervalMinutes,
    int budgetMiB,
    boolean running,
    Report report) {
    /**
     * 返回公开统计和有限的异常示例。
     *
     * @param dto 服务层巡检设置与报告
     * @return 管理界面展示数据
     */
    public static FeedHealthVo from(FeedHealthDto dto) {
        return new FeedHealthVo(dto.revision(),
            dto.model(),
            dto.intervalMinutes(),
            dto.budgetMiB(),
            dto.running(),
            dto.report());
    }
}
