import type { FeedHealth } from "../api/feedHealth";

export function validInterval(minutes: number | "") {
    return (
        minutes === 0 ||
        (typeof minutes === "number" &&
            Number.isInteger(minutes) &&
            minutes >= 15 &&
            minutes <= 10080)
    );
}

export function planSummary(health: FeedHealth, now: number) {
    if (health.running) return "正在巡检，请稍后刷新";
    if (!health.intervalMinutes) return "仅手动复测";
    const interval = "每 " + health.intervalMinutes + " 分钟";
    const next = health.report
        ? health.report.checkedAt + 60000 * health.intervalMinutes
        : null;
    if (next === null || next <= now) return interval + " · 等待调度";
    return interval + " · 下次到期 " + new Date(next).toLocaleString();
}
