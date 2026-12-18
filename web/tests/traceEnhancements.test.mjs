import assert from "node:assert/strict";
import { test } from "node:test";
import { cacheReport, diagnoseLog } from "../src/utils/buildLog.ts";
import {
    nodeDurations,
    runSummary,
    summarizeGroups,
    compareSteps,
    changedLog,
} from "../src/utils/traceMetrics.ts";
import { chooseRecipe, recoveryPlan } from "../src/utils/recipeSelection.ts";
import { parseInputs, layerCache } from "../src/utils/containerRecipes.ts";

test("首次接入可生成同环境冷构建，不改变提交、运行时和分发参数", () => {
    const body =
        "python3 -I /sspks-native.py Dockerfile fixed app app.py --runtime python";
    assert.deepEqual(recoveryPlan(layerCache + body, "primary"), {
        environment: "primary",
        command: body,
        cold: true,
    });
    assert.equal(
        recoveryPlan(layerCache + body, "primary", "second").environment,
        "second",
    );
    assert.equal(recoveryPlan(layerCache + "custom", "primary"), undefined);
    assert.equal(recoveryPlan("custom", "primary", "other").cold, false);
});
test("唯一根服务可包含子模块，独立服务冲突时停止", () => {
    const root = {
        launch: "./sspks-run",
        runtime: "elf",
        workDirectory: ".",
        executor: "buildkit-shell",
    };
    const sub = { executor: "npm", workDirectory: "ui" };
    assert.equal(chooseRecipe([root, sub], [], false).item, root);
    assert.equal(
        chooseRecipe([root, { ...root, workDirectory: "service" }], [], false)
            .item,
        undefined,
    );
    assert.equal(chooseRecipe([root, sub], [], true).item, undefined);
});
test("只接受明确的同套件可写目录迁移", () => {
    assert.deepEqual(parseInputs("", "", "rw:./new=./old").files, [
        "rw:./new=./old",
    ]);
    for (const value of [
        "rw:./a=/etc",
        "rw:./a=./../old",
        "./a=./b",
        "rw:./data=./sspks-data/old",
        "rw:./a rw:./a",
    ])
        assert.throws(() => parseInputs("", "", value));
});
test("诊断只选择失败阶段的证据，跳过 Dockerfile 回显", () => {
    const lines = [
        "network is unreachable",
        "#1 [1/2] RUN echo EACCES",
        "npm error code EACCES",
    ];
    assert.equal(diagnoseLog(lines, 1, 3).line, 2);
    assert.equal(diagnoseLog(lines, 1, 3).category, "文件权限");
    assert.equal(diagnoseLog(lines, 1, 2), undefined);
    assert.deepEqual(
        cacheReport([
            "#1 CACHED",
            "#2 DONE 0.3s",
            "#3 [2/4] RUN echo CACHED",
            "cache",
        ]),
        { hits: 1, total: 2 },
    );
});
test("耗时显示重试全程，保留历史估计和缺失值", () => {
    const t = Date.parse("2026-12-18T00:00:00Z");
    const log = [
        "2026-12-18T00:00:00Z 节点开始执行 · 第 1 次",
        "2026-12-18T00:00:03Z 节点开始执行 · 第 2 次",
    ];
    const rows = nodeDurations(
        {
            createdAt: t,
            nodes: [
                { id: "1", state: "SUCCEEDED", completedAt: t + 4000, log },
                {
                    id: "2",
                    state: "RUNNING",
                    log: ["2026-12-18T00:00:01Z 启动"],
                },
                { id: "3", state: "SKIPPED", log: [] },
            ],
        },
        t + 5000,
    );
    assert.equal(rows[0].span, 4000);
    assert.equal(rows[0].width, 80);
    assert.equal(rows[1].estimate, true);
    assert.equal(rows[2].span, undefined);
});
test("活动和取消的运行不计入分母，拒绝不计成功", () => {
    const summary = runSummary([
        { state: "SUCCEEDED", timing: { executionMs: 1000 } },
        { state: "SUCCEEDED", outcome: { label: "审批拒绝" } },
        { state: "FAILED", timing: { executionMs: 2000 } },
        { state: "CANCELLED" },
        { state: "RUNNING" },
    ]);
    assert.equal(summary.count, 3);
    assert.equal(summary.success, 1);
    assert.equal(summary.rejected, 1);
    assert.equal(summary.average, 1500);
});
test("运行对比按节点 ID 匹配，不返回原脚本，日志片段有上限", () => {
    const x = {
        steps: [{ id: "a", script: "sensitive" }, { id: "b" }],
        nodes: [],
    };
    const y = {
        steps: [{ id: "a", script: "changed" }, { id: "c" }],
        nodes: [],
    };
    const diff = compareSteps(x, y);
    assert.deepEqual(
        diff.map((x) => x.fields),
        [["脚本"], ["移除"], ["新增"]],
    );
    assert.ok(!JSON.stringify(diff).includes("sensitive"));
    const log = changedLog(
        "head\nold\ntail",
        "head\n" + "more\n".repeat(30) + "tail",
    );
    assert.equal(log.line, 2);
    assert.deepEqual(log.left, ["old"]);
    assert.equal(log.right.length, 12);
});

test("监控跨页加权，排除取消和活动运行，拒绝单列且缺少耗时不补零", () => {
    const group = (day, result, amount, timed = 0, executionMs = 0, reason = null) =>
        ({ day, result, amount, timed, executionMs, reason });
    const summary = summarizeGroups([
        group("2026-12-18", "CANCELLED", 3),
        group("2026-12-17", "RUNNING", 1),
        group("2026-12-17", "SUCCEEDED", 25, 20, 20000),
        group("2026-12-17", "REJECTED", 1),
        group("2026-12-18", "FAILED", 2, 2, 2000, "BUILD_APPLICATION"),
        group("2026-12-18", "FAILED", 3, 1, 3300, "BUILD_SPK"),
    ]);
    assert.deepEqual([summary.success, summary.count, summary.rejected, summary.average],
        [25, 31, 1, 1100]);
    assert.deepEqual(summary.reasons, [["构建失败", 5]]);
    assert.deepEqual(summary.days.map(day => day.count), [26, 5]);
    assert.equal(summarizeGroups([]).average, undefined);
});

test("依赖校验和版本冲突分别定位", () => {
    assert.equal(diagnoseLog(["npm error code EINTEGRITY"], 0, 1).category, "依赖校验失败");
    assert.equal(diagnoseLog(["ERROR: ResolutionImpossible"], 0, 1).category, "依赖冲突");
});
