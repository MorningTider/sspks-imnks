package com.morningtider.spk.upstream.vo;

/**
 * 项目上游检测周期。
 *
 * @param intervalMinutes 分钟数，零表示跟随平台
 */
public record UpstreamScheduleVo(int intervalMinutes) {}
