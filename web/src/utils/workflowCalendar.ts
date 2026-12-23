import type { WorkflowCalendar } from "../api/upstreamWorkflow";
import { platformTimeZone } from "./dateTime";
import { describeCron, weekdays as calendarWeekdays } from "./workflowCron";

export { calendarWeekdays };

export const intervalUnits = [
    { minutes: 1, label: "分钟" },
    { minutes: 60, label: "小时" },
    { minutes: 1440, label: "天" },
] as const;

export function intervalUnit(minutes: number) {
    return intervalUnits.reduce((best, unit) =>
        minutes % unit.minutes === 0 ? unit : best,
    );
}

export function calendarError(rule?: WorkflowCalendar | null) {
    if (rule?.frequency === "WEEKLY" && !rule.weekdays?.length) {
        return "请至少选择一个触发星期。";
    }
    if (rule?.frequency === "INTERVAL") {
        const minutes = rule.intervalMinutes ?? 0;
        if (!Number.isInteger(minutes) || minutes < 1)
            return "请输入正整数间隔。";
        if (minutes > 2147483647) return "间隔不能超过 2147483647 分钟。";
    }
    if (rule?.frequency === "CRON") {
        const cron = rule.cron ?? "";
        if (!cron.trim()) return "请输入 Cron 表达式。";
        if (cron.length > 512) return "Cron 表达式不能超过 512 个字符。";
        const fields = cron.trim().split(/\s+/);
        if (fields.length !== 5 && fields.length !== 6) {
            return "请填写五段或六段 Cron 表达式。";
        }
    }
    return "";
}

export function defaultCalendar(): WorkflowCalendar {
    return {
        frequency: "DAILY",
        hour: 9,
        minute: 0,
        weekdays: [1],
        monthDay: 1,
        zone: platformTimeZone,
    };
}

export function twoDigits(value: number) {
    return String(value).padStart(2, "0");
}

export function calendarLabel(
    rule?: WorkflowCalendar | null,
    interval?: number | null,
) {
    if (!rule || rule.frequency === "PLATFORM") {
        return !rule && interval ? `每 ${interval} 分钟` : "跟随平台调度";
    }
    const time = `${twoDigits(rule.hour ?? 9)}:${twoDigits(rule.minute ?? 0)}`;
    switch (rule.frequency) {
        case "INTERVAL": {
            const minutes = rule.intervalMinutes;
            if (!minutes || calendarError(rule)) return "固定间隔";
            const unit = intervalUnit(minutes);
            return `每隔 ${minutes / unit.minutes} ${unit.label}`;
        }
        case "CRON":
            return describeCron(rule.cron ?? "");
        case "HOURLY":
            return `每小时第 ${twoDigits(rule.minute ?? 0)} 分`;
        case "DAILY":
            return `每天 ${time}`;
        case "WEEKLY": {
            const weekdays = rule.weekdays ?? [];
            const selection = weekdays.join(",");
            if (selection === "1,2,3,4,5") return `工作日 ${time}`;
            if (selection === "6,7") return `周末 ${time}`;
            const days = weekdays
                .map((day) => calendarWeekdays[day - 1])
                .join("、");
            return days ? `每周${days} ${time}` : "请选择星期";
        }
        case "MONTHLY":
            return rule.monthDay === 0
                ? `每月最后一天 ${time}`
                : `每月 ${rule.monthDay ?? 1} 日 ${time}`;
    }
}
