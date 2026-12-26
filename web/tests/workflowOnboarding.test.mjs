import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());

const page = "/src/pages/AdminWorkflowPage.vue";
const fields = "/src/components/WorkflowOnboardingFields.vue";
const library = "/api/admin/upstream/workflow-node-types";
const rule = {
    matchFiles: ["build.sh", "src/entry.py"],
    architecture: "armv8",
    artifactPath: "dist",
    startCommand: "./dist/server",
    dataDirectory: "app/data",
    readyCommand: "./dist/check",
    port: 8080,
    dependencyArchiveSha256: "a".repeat(64),
};

async function view(path, props = {}) {
    const { default: Component } = await vite.ssrLoadModule(path);
    let state;
    const wrapper = {
        ...Component,
        setup(params, ctx) {
            state ??= Component.setup(params, ctx);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    const html = await render();
    return { state, html, render };
}

function mockLibrary(t, failure) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        const body = JSON.parse(options.body);
        calls.push({ url, method: options.method, body });
        if (failure) return Response.json(failure, { status: 400 });
        return Response.json({ data: { ...body, id: "sample" } });
    });
    return calls;
}

function form(draft, hasPorts = false) {
    return view(fields, {
        modelValue: draft.onboarding,
        "onUpdate:modelValue": (value) => (draft.onboarding = value),
        hasPorts,
        workDirectory: "app",
        disabled: false,
    });
}

test("节点库通过创建、编辑和关闭规则只更新模板，已有草稿保留脚本副本", async (t) => {
    const calls = mockLibrary(t);
    const { state, render } = await view(page);
    state.projectId.value = "sample";
    state.openNodeDialog();
    const draft = state.templateDraft.value;
    draft.name = "通用构建";
    draft.script = {
        image: "sha256:" + "a".repeat(64),
        workDirectory: "app",
        command: "sh build.sh",
    };
    const initial = await form(draft);
    assert.match(await render(), /配置值端口/);
    assert.doesNotMatch(initial.html, /归档产物路径/);
    initial.state.toggleRule({ target: { checked: true } });
    assert.deepEqual(draft.onboarding.matchFiles, [""]);
    Object.assign(draft.onboarding, structuredClone(rule));
    const rendered = await render();
    assert.match(rendered, /归档产物路径/);
    assert.doesNotMatch(rendered, /配置值端口/);
    await state.changeNodeLibrary(false);
    assert.equal(state.libraryError.value, "");
    assert.equal(calls[0].url, library);
    assert.equal(calls[0].method, "POST");
    assert.deepEqual(calls[0].body.contract.onboarding, rule);
    const key = "custom:sample";
    assert.match(
        state.libraryItems.value.find((item) => item.key === key).description,
        /接入规则.*armv8.*2 个文件/,
    );

    state.configuration.value = { steps: [] };
    state.addNode(key, { x: 50, y: 10 });
    const step = state.configuration.value.steps[0];
    assert.equal(step.script.command, "sh build.sh");
    assert.equal("onboarding" in step, false);
    state.openNodeDialog(key);
    const edited = state.templateDraft.value;
    assert.deepEqual(edited.onboarding, rule);
    edited.onboarding.matchFiles[0] = "build.py";
    edited.script.command = "python build.py";
    assert.deepEqual(state.nodeTemplates.value[0].contract.onboarding, rule);
    const { state: inputs } = await form(edited);
    inputs.setPort({ target: { value: "" } });
    await state.changeNodeLibrary(false);
    assert.equal(calls[1].url, library + "/sample");
    assert.equal(calls[1].method, "PUT");
    assert.deepEqual(calls[1].body.contract.onboarding, {
        ...rule,
        matchFiles: ["build.py", "src/entry.py"],
        port: null,
    });
    assert.equal(step.script.command, "sh build.sh");
    state.openNodeDialog(key);
    const reset = await form(state.templateDraft.value);
    reset.state.toggleRule({ target: { checked: false } });
    await state.changeNodeLibrary(false);
    assert.equal(calls.length, 3);
    assert.equal(calls[2].body.contract.onboarding, null);
    assert.equal(calls[2].body.script.command, "python build.py");
    state.openNodeDialog(key);
    assert.equal(state.templateDraft.value.onboarding, null);
});

test("服务端拒绝接入规则时原样显示原因，保留编辑内容供修正", async (t) => {
    const msg = "请核对匹配文件、目标架构和产物路径";
    mockLibrary(t, { msg, errorCode: "0030102" });
    const { state, render } = await view(page);
    state.projectId.value = "sample";
    state.openNodeDialog();
    state.templateDraft.value.onboarding = structuredClone(rule);
    await state.changeNodeLibrary(false);
    assert.equal(state.libraryError.value, msg);
    assert.equal(state.nodeDialog.value, true);
    assert.equal(state.libraryBusy.value, false);
    assert.deepEqual(state.templateDraft.value.onboarding, rule);
    assert.ok((await render()).includes(msg));
});

test("规则限制一至四个相对文件且禁止重复，保留命令、目录和确认提示", async (t) => {
    const calls = mockLibrary(t);
    const { state } = await view(page);
    state.openNodeDialog();
    const draft = state.templateDraft.value;
    draft.onboarding = structuredClone(rule);
    const { state: inputs, html } = await form(draft);
    assert.match(html, /管理员确认.*不.*改写/);
    assert.match(html, /app\/data/);
    assert.match(html, /dist\/check/);
    const path = new RegExp("^(?:" + inputs.relativePath + ")$", "v");
    assert.match("build-scripts/@main+1/foo bar", path);
    for (const invalid of [
        ".",
        "../main",
        "a/./b",
        "a/.Git/b",
        "a//b",
        "/abs",
        "a/ b",
        "a/",
    ])
        assert.doesNotMatch(invalid, path);
    inputs.removeFile(1);
    inputs.removeFile(0);
    assert.equal(draft.onboarding.matchFiles.length, 1);
    for (let i = 0; i < 4; i++) inputs.addFile();
    assert.equal(draft.onboarding.matchFiles.length, 4);
    draft.onboarding.matchFiles = ["build.sh", "build.sh"];
    await state.changeNodeLibrary(false);
    assert.match(state.libraryError.value, /匹配文件不能重复/);
    assert.equal(calls.length, 0);
});

test("值和文件的任一输入或输出都会禁用规则，普通节点仍保留原端口", async (t) => {
    const calls = mockLibrary(t);
    const { state } = await view(page);
    const port = { name: "flag", type: "BOOLEAN" };
    for (const contract of [
        { inputs: [port], defaults: { flag: false } },
        { outputs: [port] },
        { fileInputs: ["input"] },
        { fileOutput: true },
    ]) {
        const template = {
            id: "sample",
            name: "普通节点",
            script: {
                image: "sha256:" + "c".repeat(64),
                workDirectory: ".",
                command: "date",
            },
            contract: {
                inputs: [],
                outputs: [],
                fileInputs: [],
                fileOutput: false,
                defaults: {},
                ...contract,
            },
        };
        state.nodeTemplates.value = [template];
        state.openNodeDialog("custom:sample");
        const draft = state.templateDraft.value;
        assert.equal(state.templateHasPorts.value, true);
        const blocked = await form(draft, state.templateHasPorts.value);
        assert.match(blocked.html, /type="checkbox"[^>]*disabled/);
        blocked.state.toggleRule({ target: { checked: true } });
        assert.equal(draft.onboarding, undefined);
        draft.onboarding = structuredClone(rule);
        await state.changeNodeLibrary(false);
        assert.match(state.libraryError.value, /值端口或文件交接/);
        draft.onboarding = undefined;
        await state.changeNodeLibrary(false);
        assert.deepEqual(calls.at(-1).body, template);
    }
    assert.equal(calls.length, 4);
});
