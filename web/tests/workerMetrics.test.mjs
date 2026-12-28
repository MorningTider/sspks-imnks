import assert from "node:assert/strict";
import test from "node:test";
import {
    metricAxis,
    nearestSample,
    sampleWindow,
} from "../src/utils/workerMetrics.ts";
import { poolTrend } from "../src/utils/workerResources.ts";

const GiB = 1024 ** 3;
const series = [0, 14, 15, 30].map((minute, index) => ({
    at: minute * 60_000,
    running: [0, 1, 3, 2][index],
    busy: [0, 0, 1, 1][index],
    cpuPercent: [90, 10, null, 0][index],
    freeBytes: 121 * GiB,
    availableBytes: 0,
    dockerUsedBytes: null,
}));

test("历史窗口截止于最后上报，保留边界点，峰值只取窗口中的有效采样", () => {
    const recent = sampleWindow(series, 15);
    assert.deepEqual(recent, series.slice(2));
    assert.deepEqual(sampleWindow(series, 0), series);
    assert.deepEqual(sampleWindow([], 30), []);
    assert.equal(poolTrend(recent, "cpuPercent", recent[0].at).peak, 0);
    assert.equal(poolTrend(recent, "dockerUsedBytes", recent[0].at), null);
});

test("悬停按真实时间选最近点，断联时不插值，单点和窗口两端均可选中", () => {
    assert.equal(nearestSample([], 0), undefined);
    assert.equal(nearestSample([series[1]], 0.9), series[1]);
    assert.equal(nearestSample(series, -0.1), series[0]);
    assert.equal(nearestSample(series, 0.65), series[2]);
    assert.equal(nearestSample(series, 0.8), series[3]);
    assert.equal(nearestSample(series, 1.1), series[3]);
});

test("进程和繁忙实例使用同一整数坐标，指示点与折线同刻度，CPU 以 100% 为上限", () => {
    const axis = metricAxis(series, "busy");
    assert.deepEqual(axis, metricAxis(series, "running"));
    assert.equal(axis.maximum % axis.steps, 0);
    const graph = poolTrend(series, "busy", series[3].at, axis.maximum);
    assert.equal(graph.marker.y, 45 - 42 / axis.maximum);
    assert.equal(graph.peak, 1);
    assert.equal(metricAxis(series, "cpuPercent").maximum, 100);
    assert.deepEqual(metricAxis(series, "freeBytes"), {
        maximum: 160 * GiB,
        steps: 4,
    });
    assert.ok(metricAxis(series, "availableBytes").maximum > 0);
});
