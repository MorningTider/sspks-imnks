package com.morningtider.spk.upstream.component;

import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto.Frequency;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.scheduling.support.CronExpression;

/**
 * 统一校验固定间隔、日历和自定义 Cron，供计划预览与实际调度共用。
 */
public final class UpstreamWorkflowCalendar {

    private UpstreamWorkflowCalendar() {}

    /**
     * 校验时间选择并生成规范化的日历规则。
     *
     * @param draft 时间选择器提交的配置
     * @return 只包含当前调度方式所需字段的规则，不使用客户端提交的下次执行时间
     */
    public static UpstreamWorkflowCalendarDto compile(UpstreamWorkflowCalendarDto draft) {
        if (draft == null ||
            draft.frequency() == null ||
            draft.frequency() == Frequency.PLATFORM ||
            draft.zone() == null ||
            !ZoneId.getAvailableZoneIds().contains(draft.zone())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CALENDAR_INVALID);
        }
        Frequency frequency = draft.frequency();
        if (frequency == Frequency.INTERVAL) {
            if (draft.intervalMinutes() == null || draft.intervalMinutes() < 1) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INTERVAL_INVALID);
            }
            return new UpstreamWorkflowCalendarDto(frequency,
                null,
                null,
                null,
                null,
                draft.zone(),
                null,
                null,
                draft.intervalMinutes());
        }
        if (frequency == Frequency.CRON) {
            return customCron(draft);
        }
        if (!inRange(draft.minute(), 0, 59)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CALENDAR_INVALID);
        }
        Integer hour = frequency == Frequency.HOURLY ? null : draft.hour();
        if (frequency != Frequency.HOURLY && !inRange(hour, 0, 23)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CALENDAR_INVALID);
        }
        List<Integer> weekdays = null;
        if (frequency == Frequency.WEEKLY) {
            if (draft.weekdays() == null ||
                draft.weekdays().isEmpty() ||
                draft.weekdays().size() > 7 ||
                draft
                    .weekdays()
                    .stream()
                    .anyMatch(day -> !inRange(day, 1, 7))) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CALENDAR_INVALID);
            }
            weekdays = draft.weekdays().stream().distinct().sorted().toList();
        }
        Integer monthDay =
            frequency == Frequency.MONTHLY ? draft.monthDay() : null;
        if (frequency == Frequency.MONTHLY && !inRange(monthDay, 0, 31)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CALENDAR_INVALID);
        }
        String day =
            monthDay == null ? "*" : monthDay == 0 ? "L" : monthDay.toString();
        String week =
            weekdays == null
                ? "*"
                : weekdays
                      .stream()
                      .map(String::valueOf)
                      .collect(Collectors.joining(","));
        String cron =
            "0 " +
            draft.minute() +
            " " +
            (hour == null ? "*" : hour) +
            " " +
            day +
            " * " +
            week;
        return new UpstreamWorkflowCalendarDto(frequency,
            hour,
            draft.minute(),
            weekdays,
            monthDay,
            draft.zone(),
            cron,
            null,
            null);
    }

    private static UpstreamWorkflowCalendarDto customCron(UpstreamWorkflowCalendarDto draft) {
        String input = draft.cron();
        if (input == null || input.length() > 512) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CRON_INVALID);
        }
        String[] fields = input.strip().split("\\s+");
        if (fields.length != 5 && fields.length != 6) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CRON_INVALID);
        }
        String cron =
            (fields.length == 5 ? "0 " : "") + String.join(" ", fields);
        UpstreamWorkflowCalendarDto rule = new UpstreamWorkflowCalendarDto(Frequency.CRON,
            null,
            null,
            null,
            null,
            draft.zone(),
            cron,
            null,
            null);
        // 语法正确的表达式也可能没有实际日期，例如每年 2 月 31 日。
        next(rule, System.currentTimeMillis());
        return rule;
    }

    /**
     * 取得严格晚于指定时刻的下一次触发时间。
     *
     * @param rule 规范化的日历规则
     * @param now Unix 毫秒时间
     * @return 下一次触发的 Unix 毫秒时间
     */
    public static long next(UpstreamWorkflowCalendarDto rule, long now) {
        return advance(rule, now, now);
    }

    /**
     * 推进到当前时间之后的第一个计划时刻。固定间隔以原定时间为准，
     * 跳过停机期间错过的轮次，避免轮询延迟逐次累积。
     *
     * @param rule 规范化的调度规则
     * @param scheduledAt 已保存的计划时间，首次启用时为当前时间
     * @param now 当前 Unix 毫秒时间
     * @return 下一次触发的 Unix 毫秒时间
     */
    public static long advance(UpstreamWorkflowCalendarDto rule,
        long scheduledAt,
        long now) {
        if (rule.frequency() == Frequency.INTERVAL) {
            long period = Duration.ofMinutes(rule.intervalMinutes()).toMillis();
            return now + period - Math.floorMod(now - scheduledAt, period);
        }
        try {
            ZonedDateTime time = Instant.ofEpochMilli(now).atZone(ZoneId.of(rule.zone()));
            ZonedDateTime next = CronExpression.parse(rule.cron()).next(time);
            if (next == null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CRON_INVALID);
            }
            return next.toInstant().toEpochMilli();
        } catch (IllegalArgumentException | DateTimeException exception) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CRON_INVALID,
                exception);
        }
    }

    private static boolean inRange(Integer value, int first, int last) {
        return value != null && value >= first && value <= last;
    }
}
