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

export function validBudget(mib: number | "") {
    return (
        typeof mib === "number" &&
        Number.isInteger(mib) &&
        mib >= 1 &&
        mib <= 16384
    );
}

export function downloadStatus(report: NonNullable<FeedHealth["report"]>) {
    const batch = report.download;
    if (!batch) return "";
    const reasons: Record<string, string> = {
        COMPLETE: "本轮处理完成",
        TIME: "已用完本次时间",
        COUNT: "已达到单次条目上限",
        LIMITED: "上游限流，已停止本次请求",
        BUDGET: "本次剩余预算不足",
    };
    return `已处理 ${batch.processed} / ${report.candidates} 个候选包 · ${reasons[batch.stop] ?? "本轮未完成"}${batch.stop === "COMPLETE" ? "" : "，下次巡检继续"}`;
}
