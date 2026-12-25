import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    acceptanceError,
    defaultPolicy,
    simpleApproval,
    verificationInputs,
} from "../src/utils/acceptance.ts";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { matrixCallError, matrixError, readTargets } = await vite.ssrLoadModule(
    "/src/utils/spkMatrix.ts",
);

async function view(path, props = {}) {
    const { default: Page } = await vite.ssrLoadModule(path);
    let state;
    const wrapper = {
        ...Page,
        setup(p, context) {
            state = Page.setup(p, context);
            return state;
        },
    };
    const html = await renderToString(h(wrapper, props));
    return { html, state };
}

const targets = ["x86_64", "arm64"];
const variants = (name) =>
    targets.map((architecture) => ({
        architecture,
        revision: name + "-" + architecture,
    }));
const build = {
    id: "build",
    kind: "BUILD_APPLICATION",
    after: [],
    settings: { variants: variants("app") },
};
const pack = {
    id: "pack",
    kind: "PACKAGE_SPK",
    after: ["build"],
    settings: { variants: variants("pkg") },
};
const verify = { id: "verify", kind: "VERIFY_SPK", after: ["pack"], value: "" };
const call = {
    projectId: null,
    argument: targets,
    steps: [build, pack, verify],
    concurrency: 2,
};
const matrix = {
    id: "loop",
    kind: "FOR_EACH",
    value: "SPK_MATRIX",
    after: [],
    call,
};
const review = { id: "review", kind: "APPROVAL", value: "", after: ["loop"] };
const publish = { id: "publish", kind: "PUBLISH", after: ["review"] };
const gates = targets.map((arch) => ({
    id: "test-" + arch,
    kind: "DEVICE_ACCEPTANCE",
    input: "loop",
    targetArchitecture: arch,
    after: ["loop"],
    value: JSON.stringify({ ...defaultPolicy(), deviceId: "lab-" + arch }),
}));
const revisions = targets.flatMap((arch) => [
    { id: "app-" + arch, template: "script", schemaVersion: 4 },
    {
        id: "pkg-" + arch,
        template: "package",
        packageInfo: 'package="demo"\nversion="1.0-1"\narch="' + arch + '"\n',
    },
]);

test("仅显式矩阵可按架构验收，禁止普通循环或失败分支充当来源", () => {
    assert.equal(matrixCallError(call), "");
    assert.equal(matrixError(matrix, [matrix, review, publish]), "");
    assert.equal(matrixError(matrix, [matrix, ...gates, review, publish]), "");
    assert.match(matrixError(matrix, [matrix, gates[0]]), /arm64/);
    assert.equal(acceptanceError(gates[0], [matrix]), "");
    for (const change of [
        { targetArchitecture: null },
        { targetArchitecture: "unknown" },
        { after: [] },
        { conditions: { loop: "FAILED" } },
    ])
        assert.notEqual(
            acceptanceError({ ...gates[0], ...change }, [matrix]),
            "",
        );
    const old = { ...matrix, value: "" };
    assert.equal(verificationInputs(gates[0], [old]).length, 0);
    assert.equal(simpleApproval([old, review], old), undefined);
    assert.equal(matrixError(old, [old, gates[0]]), "");
    assert.equal(
        simpleApproval([matrix, review, ...Array(21).fill(build)], matrix),
        undefined,
    );
    assert.equal(
        simpleApproval([matrix, review, ...Array(20).fill(build)], matrix),
        review,
    );
});

test("固定目标、独立修订和唯一校验终点缺一不可，校验继承每轮架构", () => {
    for (const changes of [
        { argument: ["arm64"] },
        { argument: ["arm64", "arm64"] },
        { argument: ["x86_64", "noarch"] },
        { argument: Array.from({ length: 17 }, (_, i) => "chip" + i) },
        { concurrency: 17 },
        { concurrency: 0 },
        { input: { stepId: "script", output: "list" } },
        { steps: [build, pack] },
        { steps: [pack, pack, verify] },
        { steps: [build, pack, { ...verify, targetArchitecture: "x86_64" }] },
        {
            steps: [
                build,
                pack,
                { ...verify, settings: { checks: { targetModel: "pinned" } } },
            ],
        },
        {
            steps: [
                build,
                { ...pack, settings: { variants: [variants("pkg")[0]] } },
                verify,
            ],
        },
        { steps: [{ ...build, settings: null }, pack, verify] },
    ])
        assert.notEqual(matrixCallError({ ...call, ...changes }), "");
});

test("循环表单保留旧语义，仅显式勾选后提供按架构插入，拒绝同包覆盖和版本不一致", async () => {
    const applied = [];
    const props = {
        mode: "LIST",
        call,
        closed: true,
        inputs: [],
        outputs: [],
        path: [],
        revisions,
        canInsert: true,
        onApply: (...args) => applied.push(args),
        onInsertAcceptance: () => applied.push("insert"),
    };
    const path = "/src/components/WorkflowLoopFields.vue";
    const old = await view(path, props);
    assert.doesNotMatch(old.html, /应用并按架构插入/);
    old.state.apply();
    assert.equal(applied[0][2], false);
    const { state, html } = await view(path, { ...props, matrix: true });
    assert.match(html, /应用并按架构插入实机验收/);
    assert.match(html, /从组包配置添加/);
    state.list.value = "[]";
    state.addTarget(targets[0]);
    state.addTarget(targets[0]);
    state.apply();
    assert.match(state.error.value, /2 至 16/);
    state.addTarget(targets[1]);
    state.recipes.value["pack/arm64"] = "pkg-x86_64";
    state.apply();
    assert.match(state.error.value, /重叠/);
    state.recipes.value["pack/arm64"] = "pkg-arm64";
    state.apply(true);
    assert.equal(applied[1][0], "LIST");
    assert.deepEqual(applied[1][1].argument, targets);
    assert.equal(applied[1][1].steps[2].targetArchitecture, null);
    assert.equal(applied[1][2], true);
    assert.equal(applied[2], "insert");
    const invalid = structuredClone(revisions);
    invalid[3].packageInfo = invalid[3].packageInfo.replace("1.0-1", "1.0-2");
    const other = await view(path, {
        ...props,
        matrix: true,
        revisions: invalid,
    });
    other.state.apply();
    assert.match(other.state.error.value, /固定版本号必须相同/);
});

test("工作流一键插入逐架构验收，审批仍引用整组，删除连线时清除架构", async () => {
    const { state } = await view("/src/pages/AdminWorkflowPage.vue");
    state.configuration.value = {
        steps: structuredClone([{ ...matrix, value: "" }, review, publish]),
    };
    state.selectNode(matrix.id);
    state.applyLoop("LIST", call, true);
    state.insertAcceptance();
    const [loop, first, second, approval, release] =
        state.configuration.value.steps;
    assert.equal(loop.value, "SPK_MATRIX");
    for (const [index, gate] of [first, second].entries()) {
        assert.equal(gate.kind, "DEVICE_ACCEPTANCE");
        assert.equal(gate.targetArchitecture, targets[index]);
        assert.equal(gate.input, loop.id);
        assert.deepEqual(gate.after, [loop.id]);
        assert.equal(JSON.parse(gate.value).deviceId, undefined);
    }
    assert.equal(approval.input, loop.id);
    assert.deepEqual(approval.after, [loop.id, first.id, second.id]);
    assert.deepEqual(release.after, [approval.id]);
    assert.equal(state.selectedId.value, first.id);
    state.disconnectNodes(loop.id, first.id);
    assert.equal(first.input, null);
    assert.equal(first.targetArchitecture, null);
    state.connectNodes(loop.id, first.id);
    assert.equal(first.input, loop.id);
    assert.equal(first.targetArchitecture, null);
});

test("实机配置只允许矩阵中声明的架构，切换单包来源后清除目标", async () => {
    const gate = { ...gates[0], after: [matrix.id, verify.id] };
    const { state, html } = await view(
        "/src/components/WorkflowAcceptanceFields.vue",
        { modelValue: gate, steps: [matrix, verify, gate] },
    );
    assert.match(html, /验收架构/);
    assert.deepEqual(state.architectures.value, targets);
    gate.input = verify.id;
    state.changeSource();
    assert.equal(gate.targetArchitecture, null);
    assert.equal(acceptanceError(gate, [verify]), "");
});

test("运行详情按架构匹配结果，固件为空时明确显示区间校验，重复制品不误选", async () => {
    const output = targets.map((architecture) => ({
        architecture,
        artifactId: "file-" + architecture,
        childRunId: "child-" + architecture,
        verifierId: "verify",
        firmware: "",
        model: null,
    }));
    assert.deepEqual(readTargets([null, {}, ...output]), output);
    const run = {
        steps: [matrix, ...gates],
        nodes: [
            { id: "loop", outputs: { targets: [output[1], ...output] } },
            { id: gates[0].id, state: "WAITING" },
            { id: gates[1].id, state: "FAILED" },
        ],
    };
    const { html } = await view("/src/components/WorkflowMatrixResults.vue", {
        matrix,
        run,
    });
    assert.match(html, /file-x86_64/);
    assert.match(html, /检查 DSM 版本范围/);
    assert.match(html, /查看 x86_64 子运行/);
    assert.match(html, /等待设备验收/);
    assert.match(html, /失败/);
    assert.doesNotMatch(html, /file-arm64/);
    assert.match(html, /暂未取得该架构的唯一制品/);
});
