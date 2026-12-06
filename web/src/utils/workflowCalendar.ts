import type { WorkflowCalendar } from "../api/upstreamWorkflow";

export const calendarWeekdays = ["一", "二", "三", "四", "五", "六", "日"];

export function defaultCalendar(): WorkflowCalendar {
    return {
        frequency: "DAILY",
        hour: 9,
        minute: 0,
        weekdays: [1],
        monthDay: 1,
        zone: Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC",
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

export function calendarDate(value: number, zone?: string | null) {
    return new Intl.DateTimeFormat("zh-CN", {
        dateStyle: "medium",
        timeStyle: "short",
        hourCycle: "h23",
        timeZone: zone ?? undefined,
    }).format(value);
}
