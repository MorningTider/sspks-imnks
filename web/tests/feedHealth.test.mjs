import test from "node:test";
import assert from "node:assert/strict";
import {
    downloadStatus,
    planSummary,
    validBudget,
    validInterval,
} from "../src/utils/feedHealth.ts";

test("巡检仅允许手动或 15 分钟到 7 天的整数分钟", () => {
    for (const minutes of [0, 15, 180, 10080])
        assert.equal(validInterval(minutes), true);
    for (const minutes of ["", -1, 1, 14, 15.5, 10081])
        assert.equal(validInterval(minutes), false);
});

test("按保存计划和上次完成时间展示状态，停止后保留报告但不再预测到期时间", () => {
    const health = { intervalMinutes: 180, report: null, running: false };
    assert.match(planSummary(health, 0), /等待调度/);
    health.report = { checkedAt: 1000 };
    const next = 1000 + 180 * 60000;
    assert.match(planSummary(health, next - 1), /下次到期/);
    assert.match(planSummary(health, next), /等待调度/);
    health.intervalMinutes = 0;
    assert.equal(planSummary(health, next), "仅手动复测");
    health.running = true;
    assert.match(planSummary(health, next), /正在巡检/);
});

test("完整下载只接受限定整数预算，分批报告区分继续与完成", () => {
    for (const budget of [1, 1024, 16384])
        assert.equal(validBudget(budget), true);
    for (const budget of ["", 0, -1, 1.5, 16385])
        assert.equal(validBudget(budget), false);
    const report = {
        candidates: 15,
        download: { processed: 3, stop: "BUDGET" },
    };
    assert.match(downloadStatus(report), /3 \/ 15.*预算不足.*继续/);
    report.download = { processed: 15, stop: "COMPLETE" };
    assert.match(downloadStatus(report), /15 \/ 15.*完成/);
    assert.equal(downloadStatus({ download: null }), "");
});
