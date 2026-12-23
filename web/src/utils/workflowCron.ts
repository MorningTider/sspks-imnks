export const cronPresets = [
    { name: "每 3 小时", cron: "0 0 */3 * * *" },
    { name: "工作日早晚", cron: "0 0 9,18 * * 1-5" },
    { name: "每月末", cron: "0 0 9 L * *" },
];

export const weekdays = ["一", "二", "三", "四", "五", "六", "日"];
const weekdayNames = ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"];
export type CronParts = {
    second: string;
    minute: string;
    hour: string;
    day: string;
    month: string;
    weekday: string;
};

// 只将能无损表示的规则映射为表单选项。其余表达式原样交给高级编辑和服务端。
function selection(token: string, min: number, max: number) {
    if (token === "*") return token;
    const values = new Set<number>();
    for (const part of token.split(",")) {
        if (!/^\d{1,2}(-\d{1,2})?$/.test(part)) return null;
        const [start, end = start] = part.split("-").map(Number);
        if (start < min || end > max || end < start) return null;
        for (let n = start; n <= end; n++) values.add(n);
    }
    return [...values].sort((a, b) => a - b).join(",");
}

function timeField(token: string, max: number) {
    const step = /^\*\/(\d{1,2})$/.exec(token);
    if (!step) return selection(token, 0, max);
    const n = Number(step[1]);
    return n >= 1 && n <= max ? `*/${n}` : null;
}

export function readCron(expression: string): CronParts | null {
    const fields = expression.trim().split(/\s+/);
    if (fields.length === 5) fields.unshift("0");
    if (fields.length !== 6 || !/^[0-5]?\d$/.test(fields[0])) return null;
    const [second, minutes, hours, days, months, weeks] = fields;
    const minute = timeField(minutes, 59);
    const hour = timeField(hours, 23);
    const month = selection(months, 1, 12);
    const day =
        days === "L" ? days : selection(days === "?" ? "*" : days, 1, 31);
    const names = weeks.toUpperCase().replace(/\b[A-Z]{3}\b/g, (name) => {
        const index = weekdayNames.indexOf(name);
        return index < 0 ? name : String(index + 1);
    });
    // Spring 对星期日作为范围起点有特殊处理，保留这类表达式的原文。
    if (/(^|,)0?7-/.test(names)) return null;
    const weekday = selection(names === "?" ? "*" : names, 1, 7);
    if (
        !minute ||
        !hour ||
        !day ||
        !month ||
        !weekday ||
        (day !== "*" && weekday !== "*")
    )
        return null;
    return {
        second: String(Number(second)),
        minute,
        hour,
        day,
        month,
        weekday,
    };
}

export function writeCron(parts: CronParts) {
    const { second, minute, hour, day, month, weekday } = parts;
    const week = weekday === "1,2,3,4,5" ? "1-5" : weekday;
    return [second, minute, hour, day, month, week].join(" ");
}

export function dateMode(parts: CronParts) {
    if (parts.weekday === "1,2,3,4,5") return "workdays";
    if (parts.weekday === "6,7") return "weekend";
    if (parts.weekday !== "*") return "week";
    if (parts.day === "L") return "last";
    return parts.day === "*" ? "daily" : "month";
}

export function describeCron(expression: string) {
    const parts = readCron(expression);
    if (!parts)
        return expression.trim() ? `Cron ${expression.trim()}` : "自定义 Cron";
    const { second, minute, hour, day, month, weekday } = parts;
    const dates = {
        daily: "每天",
        workdays: "工作日",
        weekend: "周末",
        week:
            "每周" +
            weekday
                .split(",")
                .map((n) => weekdays[Number(n) - 1])
                .join("、"),
        month: "每月 " + day.replaceAll(",", "、") + " 日",
        last: "每月最后一天",
    };
    const prefix =
        (month === "*" ? "" : month.replaceAll(",", "、") + " 月 · ") +
        dates[dateMode(parts)];
    const hours = hour.split(",");
    const minutes = minute.split(",");
    if (hour.startsWith("*/") && /^\d+$/.test(minute)) {
        const start =
            "00:" +
            minute.padStart(2, "0") +
            (second === "0" ? "" : ":" + second.padStart(2, "0"));
        return `${prefix}从 ${start} 起，每 ${hour.slice(2)} 小时一次`;
    }
    if (hour === "*" && second === "0") {
        if (minute === "0") return prefix + "每小时整点";
        if (minute === "*") return prefix + "每分钟一次";
        if (minute.startsWith("*/"))
            return `${prefix} · 每小时从整点起，每 ${minute.slice(2)} 分钟一次`;
    }
    if (
        /^\d/.test(hour) &&
        /^\d/.test(minute) &&
        hours.length * minutes.length <= 4
    ) {
        const times = hours.flatMap((h) =>
            minutes.map(
                (m) =>
                    h.padStart(2, "0") +
                    ":" +
                    m.padStart(2, "0") +
                    (second === "0" ? "" : ":" + second.padStart(2, "0")),
            ),
        );
        return prefix + " " + times.join("、");
    }
    const h =
        hour === "*"
            ? "每小时"
            : hour.startsWith("*/")
              ? `从零点起每 ${hour.slice(2)} 小时`
              : hour.replaceAll(",", "、") + " 时";
    const m =
        minute === "*"
            ? "每分钟"
            : minute.startsWith("*/")
              ? `每 ${minute.slice(2)} 分钟`
              : minute.replaceAll(",", "、") + " 分";
    return [prefix, h, m + (second === "0" ? "" : ` ${second} 秒`)].join(" · ");
}
