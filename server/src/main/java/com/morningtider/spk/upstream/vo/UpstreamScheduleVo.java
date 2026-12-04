package com.morningtider.spk.upstream.vo;

/**
 * 项目上游检测周期。
 *
 * @param intervalMinutes 分钟数，零表示跟随平台
 * @param nextCheckAt 下次可检测的 Unix 毫秒时间
 */
public record UpstreamScheduleVo(int intervalMinutes, Long nextCheckAt) {}
