package com.morningtider.spk.upstream.component;

import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto.Frequency;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.scheduling.support.CronExpression;

/**
 * 将时间选择器保存的规则转换成含时区的 Spring Cron。
 */
public final class UpstreamWorkflowCalendar {

    private UpstreamWorkflowCalendar() {}

    /**
     * 校验时间选择并生成规范化的日历规则。
     *
     * @param draft 时间选择器提交的配置
     * @return 规范化配置及生成的 Cron
     */
    public static UpstreamWorkflowCalendarDto compile(UpstreamWorkflowCalendarDto draft) {
        Frequency frequency = draft.frequency();
        if (frequency == null ||
            frequency == Frequency.PLATFORM ||
            !inRange(draft.minute(), 0, 59) ||
            draft.zone() == null ||
            !ZoneId.getAvailableZoneIds().contains(draft.zone())) {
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
            null);
    }

    /**
     * 取得严格晚于指定时刻的下一次触发时间。
     *
     * @param rule 规范化的日历规则
     * @param now Unix 毫秒时间
     * @return 下一次触发的 Unix 毫秒时间
     */
    public static long next(UpstreamWorkflowCalendarDto rule, long now) {
        ZonedDateTime time = Instant.ofEpochMilli(now).atZone(ZoneId.of(rule.zone()));
        ZonedDateTime next = CronExpression.parse(rule.cron()).next(time);
        return Objects.requireNonNull(next).toInstant().toEpochMilli();
    }

    private static boolean inRange(Integer value, int first, int last) {
        return value != null && value >= first && value <= last;
    }
}
