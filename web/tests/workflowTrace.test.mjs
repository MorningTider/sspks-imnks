import assert from "node:assert/strict";
import { test } from "node:test";
import {
    traceDiagram,
    nodeFailureHint,
    verificationSummaries,
    traceNodeId,
    rejectedNode,
} from "../src/utils/workflowTrace.ts";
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

test("流程完成不代表应用已启动，按校验节点标识展示本次验收说明", () => {
    const run = makeRun();
    run.steps[0].kind = "PACKAGE_SPK";
    run.nodes[0].message = "已组包";
    assert.deepEqual(verificationSummaries(run), []);
    const partial = "同版重放，已验证应用启动和重启。另有 2 项未覆盖。";
    const archive = "仅完成静态校验，未启动应用。";
    run.steps.push(
        { id: "x", kind: "VERIFY_SPK" },
        { id: "y", kind: "VERIFY_SPK" },
        { id: "z", kind: "VERIFY_SPK" },
    );
    run.nodes.push(
        { id: "y", state: "SUCCEEDED", message: partial },
        { id: "z", state: "RUNNING", message: "历史结果" },
        { id: "x", state: "SUCCEEDED", message: archive },
    );
    assert.deepEqual(verificationSummaries(run), [
        { id: "x", message: archive },
        { id: "y", message: partial },
    ]);
    run.nodes[3].state = "SKIPPED";
    run.nodes[4].state = "FAILED";
    run.nodes[4].message = "未满足必测条件";
    run.nodes[5].message = null;
    const summaries = verificationSummaries(run);
    assert.match(summaries[0].message, /缺少.*无法确认/);
    assert.match(summaries[1].message, /跳过/);
    assert.equal(summaries[2].message, "未满足必测条件");
});

test("自动验证仅显示本次绑定修订的服务端结论，普通组包不推断运行成功", () => {
    const run = makeRun();
    run.steps[0] = { id: "app", kind: "BUILD_SPK", value: "generated" };
    const revisions = new Set(["generated"]);
    const message = "本次独立验证通过";
    run.nodes[0].message = message;
    assert.deepEqual(verificationSummaries(run, new Set(["other"])), []);
    assert.deepEqual(verificationSummaries(run, revisions), [{ id: "app", message }]);
    run.nodes[0].message = null;
    assert.match(verificationSummaries(run, revisions)[0].message, /无法确认/);
    run.nodes[0].state = "WAITING";
    assert.deepEqual(verificationSummaries(run, revisions), []);
});

test("组包失败提示优先使用当前构建的静态校验阶段，兼容只有消息的旧记录", () => {
    const node = { state: "FAILED", buildId: "current", message: "组包失败" };
    const task = {
        id: "current",
        state: "FAILED",
        failureStage: "validate-spk",
    };
    const hint = nodeFailureHint("PACKAGE_SPK", node, task);
    assert.match(hint, /本次执行.*静态校验.*重试.*继续.*可能自动发布/);
    assert.equal(
        nodeFailureHint("PACKAGE_SPK", node, { ...task, id: "other" }),
        "",
    );
    assert.equal(nodeFailureHint("BUILD_APPLICATION", node, task), "");
    assert.equal(
        nodeFailureHint("PACKAGE_SPK", { ...node, state: "SUCCEEDED" }, task),
        "",
    );
    const legacy = { ...node, message: "组包失败 · 静态校验 SPK" };
    assert.equal(nodeFailureHint("PACKAGE_SPK", legacy), hint);
    assert.equal(
        nodeFailureHint("PACKAGE_SPK", legacy, {
            ...task,
            failureStage: "prepare-toolchain",
        }),
        "",
    );
});

test("仅发布节点的依赖阻断提示 DSM 运行依赖和重试风险", () => {
    const node = {
        state: "FAILED",
        message: "发布失败 · 依赖未满足 · Runtime · 未找到可见的兼容版本",
    };
    const hint = nodeFailureHint("PUBLISH", node);
    for (const cause of ["群晖下载中心不可用", "群晖下载中心目录超时", "群晖官方下载检查返回 HTTP 503"]) {
        const failed = { ...node, message: node.message + "，" + cause };
        assert.match(nodeFailureHint("PUBLISH", failed), /外部套件源.*无需重新构建.*重试可能直接发布/);
        assert.equal(nodeFailureHint("VERIFY_SPK", failed), "");
    }
    assert.match(
        hint,
        /本次发布.*DSM 运行依赖.*编译器.*套件源.*重试可能直接发布/,
    );
    assert.equal(
        nodeFailureHint("PUBLISH", {
            ...node,
            message: "发布失败 · 必需依赖未满足，请查看依赖分析",
        }),
        hint,
    );
    assert.equal(
        nodeFailureHint("PUBLISH", {
            ...node,
            message: "发布失败 · 需要人工审批",
        }),
        "",
    );
    assert.equal(nodeFailureHint("PUBLISH", { ...node, state: "RUNNING" }), "");
    assert.equal(nodeFailureHint("VERIFY_SPK", node), "");
    assert.equal(nodeFailureHint("PUBLISH", undefined), "");
});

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

test("分支汇合按实际前序着色，未选择分支不连成成功路径", () => {
    const steps = [
        { id: "end", after: ["yes", "no"] },
        { id: "gate", kind: "APPROVAL", after: [] },
        { id: "yes", after: ["gate"], conditions: { gate: "TRUE" } },
        { id: "no", after: ["gate"], conditions: { gate: "FALSE" } },
    ];
    const nodes = [
        { id: "gate", state: "SUCCEEDED", outputs: { approved: true } },
        { id: "yes", state: "SUCCEEDED", incoming: ["gate"] },
        { id: "no", state: "SKIPPED" },
        { id: "end", state: "RUNNING", incoming: ["yes"] },
    ];
    const draw = () => traceDiagram({ steps, nodes, state: "RUNNING" }, 900);
    const diagram = draw();
    const at = (id) => diagram.nodes.find((n) => n.id === id);
    assert.ok(at("gate").x < at("yes").x && at("end").x > at("yes").x);
    assert.equal(at("yes").x, at("no").x);
    assert.notEqual(at("yes").y, at("no").y);
    assert.equal(at("yes").branch, "通过");
    assert.equal(at("no").branch, "拒绝");
    assert.deepEqual(diagram.edges.map((edge) => edge.state).sort(), [
        "passed",
        "running",
        "unused",
        "unused",
    ]);
    nodes[3].state = "FAILED";
    assert.equal(draw().edges.find((e) => e.from === "yes").state, "failed");
    delete nodes[3].incoming;
    assert.ok(
        draw()
            .edges.filter((e) => e.to === "end")
            .every((e) => e.state === "unknown"),
    );
});

test("跨列线绕开中间节点，历史审批拒绝不标成通过", () => {
    const run = makeRun();
    run.steps[0].after = [];
    run.steps[1].after = ["app"];
    run.steps[2].after = ["gate", "app"];
    run.nodes[1].incoming = ["app"];
    run.nodes[1].outputs.approved = false;
    run.nodes[2].incoming = ["gate"];
    const diagram = traceDiagram(run, 350);
    assert.ok(diagram.extent > 350);
    assert.match(
        diagram.edges.find((e) => e.from === "app" && e.to === "publish").d,
        / V .* H .* V /,
    );
    assert.equal(diagram.edges.find((e) => e.to === "gate").state, "rejected");
});
