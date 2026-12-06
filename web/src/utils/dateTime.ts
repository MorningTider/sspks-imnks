export const platformTimeZone = "Asia/Shanghai";

const dateTime = new Intl.DateTimeFormat("zh-CN", {
    dateStyle: "medium",
    timeStyle: "medium",
    hourCycle: "h23",
    timeZone: platformTimeZone,
});

const time = new Intl.DateTimeFormat("zh-CN", {
    timeStyle: "medium",
    hourCycle: "h23",
    timeZone: platformTimeZone,
});

function format(
    formatter: Intl.DateTimeFormat,
    value: string | number | null | undefined,
) {
    if (value == null || value === "") return "—";
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? "—" : formatter.format(date);
}

export function formatDateTime(value: string | number | null | undefined) {
    return format(dateTime, value);
}

export function formatTime(value: string | number | null | undefined) {
    return format(time, value);
}

export function formatScheduleTime(value: number, zone = platformTimeZone) {
    return format(
        new Intl.DateTimeFormat("zh-CN", {
            dateStyle: "medium",
            timeStyle: "short",
            hourCycle: "h23",
            timeZone: zone,
        }),
        value,
    );
}
