export const platformTimeZone = "Asia/Shanghai";

const dateTime = new Intl.DateTimeFormat("sv-SE", {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
    timeZone: platformTimeZone,
});

export function formatDateTime(value: string | number | null | undefined) {
    if (value == null || value === "") return "—";
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? "—" : dateTime.format(date);
}

export function splitTimedLog(line: string) {
    const match =
        /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2}))\s+([\s\S]*)$/.exec(
            line,
        );
    return match ? { at: match[1], message: match[2] } : { message: line };
}

export function formatElapsedTime(value?: number | null) {
    if (value == null) return "—";
    if (value > 0 && value < 1000) return value + " 毫秒";
    const total = Math.floor(value / 1000);
    const hours = Math.floor(total / 3600);
    const minutes = Math.floor(total / 60) % 60;
    const seconds = total % 60;
    return [
        hours ? hours + " 小时" : "",
        minutes ? minutes + " 分" : "",
        seconds + " 秒",
    ]
        .filter(Boolean)
        .join(" ");
}

export function elapsedBetween(start?: number | null, end?: number | null) {
    return start != null && end != null && end >= start ? end - start : null;
}
