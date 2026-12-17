import assert from "node:assert/strict";
import { test } from "node:test";
import { traceNodeId, rejectedNode } from "../src/utils/workflowTrace.ts";
import { indexBuildLog, logLevel, markMatches } from "../src/utils/buildLog.ts";

function makeRun() {
    return {
        steps: [
            { id: "app", kind: "BUILD_APPLICATION" },
            { id: "gate", kind: "APPROVAL" },
            { id: "publish", kind: "PUBLISH" },
        ],
        nodes: [
            { id: "app", buildId: "build", state: "SUCCEEDED" },
            { id: "gate", state: "SUCCEEDED", outputs: { approved: true } },
            { id: "publish", state: "SUCCEEDED" },
        ],
        state: "SUCCEEDED",
        nextStep: 3,
    };
}

test("审批拒绝走完分支时，定位被拒绝节点，审批通过则显示构建输出", () => {
    const run = makeRun();
    assert.equal(traceNodeId(run), "app");
    run.nodes[1].outputs.approved = false;
    run.nodes[2].state = "SKIPPED";
    assert.equal(rejectedNode(run, run.nodes[1]), true);
    assert.equal(traceNodeId(run), "gate");
    delete run.nodes[1].outputs.approved;
    assert.equal(rejectedNode(run, run.nodes[1]), false);
});

test("从实际节点状态定位，不依赖顺序游标猜测并行分支", () => {
    const run = makeRun();
    run.nextStep = 0;
    run.state = "RUNNING";
    run.nodes[2].state = "RUNNING";
    assert.equal(traceNodeId(run), "publish");
    run.nodes[1].state = "WAITING";
    assert.equal(traceNodeId(run), "gate");
    run.nodes[0].state = "FAILED";
    assert.equal(traceNodeId(run), "app");
    assert.equal(traceNodeId({ ...run, steps: [], nodes: [] }), "");
});

test("中英文日志分级，忽略成功统计和指令回显中的错误字样", () => {
    for (const line of [
        "0 errors, 0 warnings",
        "错误 0，失败 0",
        "No errors",
        "timeout 120 s",
        "Warnings: 0",
        "0 failed",
    ])
        assert.equal(logLevel(line), "info", line);
    for (const line of [
        "10错误",
        "0 errors, exit code: 9",
        "错误 1",
        "Permission denied",
        "npm ERR! EACCES",
        "Traceback (most recent call last)",
    ])
        assert.equal(logLevel(line), "error", line);
    assert.equal(logLevel("WARN 已重试"), "warning");
    assert.equal(logLevel("依赖检查通过"), "success");
    assert.equal(logLevel("#12 [app 1/4] RUN echo failure"), "phase");
});

test("日志搜索支持中文和带正则符号的字面量，保留原文与大小写", () => {
    assert.deepEqual(markMatches("日志 [a.+] / [A.+]", "[A.+]"), [
        "日志 ",
        "[a.+]",
        " / ",
        "[A.+]",
        "",
    ]);
    assert.deepEqual(markMatches("<b>构建失败</b>", "构建失败"), [
        "<b>",
        "构建失败",
        "</b>",
    ]);
    assert.deepEqual(markMatches("构建失败", ""), ["构建失败"]);
});

test("预览与归档筛选限定在同一阶段，合并上下文仍能按原始行号跨页定位", () => {
    for (const duration of ["", " (300 ms)"]) {
        const lines = [
            "--- fetch-source" + duration + " ---",
            "failed: hit",
            "--- build-spk" + duration + " ---",
            "WARN hit",
            "hit",
            "failed",
            ...Array(220).fill("filler"),
            "ERROR hit",
            "--- validate-spk" + duration + " ---",
            "hit",
        ];
        const data = indexBuildLog(
            lines.join("\r\n"),
            "hit",
            true,
            "build-spk",
        );
        assert.deepEqual(
            data.hits.map((i) => data.matches[i]),
            [3, 4, 226],
        );
        assert.equal(data.count, 3);
        assert.deepEqual(
            data.errors.map((i) => data.matches[i]),
            [5, 226],
        );
        assert.deepEqual(
            data.warnings.map((i) => data.matches[i]),
            [3],
        );
        assert.equal(data.matches.at(-1), 226);
        assert.equal(
            indexBuildLog(lines.join("\n"), "", false, "missing").matches
                .length,
            0,
        );
    }
});
