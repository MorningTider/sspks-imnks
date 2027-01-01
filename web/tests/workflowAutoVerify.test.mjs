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
const { default: Page } = await vite.ssrLoadModule(
    "/src/pages/AdminWorkflowPage.vue",
);
const { listPipelines } = await vite.ssrLoadModule("/src/api/buildTasks.ts");

const projects = "/api/admin/upstream/projects";
const first = {
    id: "alpha",
    source: "BRANCH",
    repository: "https://github.com/dev-team/an-app.git",
};
const second = {
    id: "beta",
    source: "TAG",
    repository: "https://github.com/another/repo",
};
const definition = {
    revision: "saved",
    scheduled: false,
    tagOnly: true,
    steps: [
        { id: "source", kind: "RESOURCE", value: "GIT", after: [] },
        { id: "build", kind: "BUILD_SPK", value: "managed", after: ["source"] },
    ],
};
const run = {
    id: "run-test",
    revision: definition.revision,
    steps: definition.steps,
    state: "QUEUED",
    nodes: [],
    nextStep: 0,
    createdAt: Date.now(),
};
const managed = {
    id: "managed",
    template: "auto-verify",
    approvedBy: "operator",
};
const manual = {
    id: "another",
    template: "shell",
    approvedBy: "operator",
    stages: [],
};

async function editor(
    t,
    project,
    { saved = false, conflict, missingReload } = {},
) {
    const projectPath = projects + "/" + project.id;
    const api = projectPath + "/workflow";
    const pipelines = "/api/admin/builds/projects/" + project.id + "/pipelines";
    const calls = [];
    const success = (data) => Response.json({ data });
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return success({ headerName: "X-CSRF", token: "test" });
        calls.push([url, options.method ?? "GET", options.body]);
        if (url === projects) return success([project]);
        if (url === api + "/adaptation-preview")
            return success([
                {
                    stepId: "build",
                    revision: "managed",
                    strategy: "AUTO_VERIFY",
                    packages: [],
                },
            ]);
        if (url === api) {
            if (options.method === "PUT")
                return success({
                    ...JSON.parse(options.body),
                    revision: "next",
                });
            if (saved && missingReload)
                return Response.json({ msg: "配置读取失败" }, { status: 503 });
            return success(
                saved
                    ? definition
                    : { revision: null, scheduled: false, steps: [] },
            );
        }
        if (url === pipelines)
            return success(saved ? [manual, managed] : [manual]);
        if (url === projects + "/auto-verify") {
            saved = true;
            return success({ projectId: project.id, run });
        }
        if (url === api + "/auto-verify") {
            if (conflict)
                return Response.json({ msg: "已有流程" }, { status: 409 });
            saved = true;
            return success(run);
        }
        if (url === api + "/runs") return success({ ...run, id: "new-run" });
        throw new Error("未预期的请求 " + url);
    });
    let state;
    const wrapper = {
        ...Page,
        setup(props, context) {
            state ??= Page.setup(props, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper));
    await render();
    await state.openProject(project.id);
    assert.equal(state.error.value, "");
    calls.length = 0;
    return { state, render, calls, api };
}

for (const project of [first, second]) {
    test(
        project.id + " 一次点击创建并启动，刷新修订后进入正式运行详情",
        async (t) => {
            const { state, render, calls, api } = await editor(t, project);
            const html = await render();
            assert.match(html, /创建并运行自动验证/);
            assert.match(html, /隔离环境/);
            assert.match(html, /不安装、不发布/);
            await Promise.all([
                state.createVerification(),
                state.createVerification(),
            ]);
            assert.equal(state.error.value, "");
            assert.deepEqual(
                calls.filter(([, method]) => method === "POST"),
                [[api + "/auto-verify", "POST", undefined]],
            );
            assert.deepEqual(state.configuration.value, definition);
            assert.equal(state.dirty.value, false);
            assert.equal(state.selectedRun.value.id, "run-test");
            assert.equal(state.historyChanged.value, 1);
            assert.match(await render(), /刷新运行/);
            state.backToEditor();
            state.triggerSelected.value = false;
            state.selectNode("build");
            const locked = await render();
            assert.match(locked, /自动验证配方/);
            assert.doesNotMatch(
                locked,
                /展开构建与测试|创建并运行自动验证|使用模板|配置生成 SPK/,
            );
            assert.deepEqual(state.approvedRevisions.value, [manual]);
            assert.deepEqual(await listPipelines(project.id), [manual]);
            await state.runNow();
            assert.equal(state.selectedRun.value.id, "new-run");
        },
    );
}

test("新建项目只提交仓库地址，禁止包含查询参数或凭证", async (t) => {
    const { state, calls, render } = await editor(t, second);
    state.projectId.value = "";
    state.openVerificationDialog();
    assert.match(await render(), /公开 GitHub 仓库地址/);
    for (const url of [
        "http://github.com/dev/event",
        "https://user@github.com/dev/event",
        second.repository + "?query=yes",
    ]) {
        state.verificationRepository.value = url;
        await state.createVerification();
    }
    assert.equal(calls.length, 0);
    state.verificationRepository.value = second.repository;
    await state.createVerification();
    assert.deepEqual(
        calls.filter(([, method]) => method === "POST"),
        [
            [
                projects + "/auto-verify",
                "POST",
                JSON.stringify({ repository: second.repository }),
            ],
        ],
    );
    assert.equal(state.verificationDialog.value, false);
    assert.equal(state.projectId.value, second.id);
    assert.equal(state.selectedRun.value.id, run.id);
});

test("已有流程保留定时设置，不重新提交初始化请求", async (t) => {
    const { state, render, calls } = await editor(t, first, { saved: true });
    assert.match(await render(), /定期检测新版/);
    assert.doesNotMatch(await render(), /创建并运行自动验证/);
    await state.createVerification();
    assert.deepEqual(calls, []);
});

test("仅更新触发计划时预览自动验证范围，保留只读节点和配方", async (t) => {
    const { pendingConfirmation, finishAdminConfirmation } =
        await vite.ssrLoadModule("/src/utils/adminConfirmation.ts");
    const { state, calls } = await editor(t, first, { saved: true });
    state.configuration.value.scheduled = true;
    state.configuration.value.calendar = {
        frequency: "HOURLY",
        minute: 23,
        zone: "Asia/Shanghai",
    };
    const saving = state.saveConfiguration();
    await new Promise((resolve) => setImmediate(resolve));
    assert.match(
        pendingConfirmation.value.message,
        /重新识别入口.*隔离验证.*不发布/,
    );
    finishAdminConfirmation(true);
    await saving;
    assert.equal(state.error.value, "");
    assert.equal(state.configuration.value.revision, "next");
    assert.deepEqual(state.configuration.value.steps, definition.steps);
    assert.deepEqual(
        calls.map(([, method]) => method),
        ["POST", "PUT"],
    );
});

test("未保存改动、带凭证、非公开 GitHub 和独立项目均不自动接入", async (t) => {
    const { state, render, calls } = await editor(t, first);
    state.configuration.value.scheduled = true;
    await state.createVerification();
    state.configuration.value.scheduled = false;
    for (const variant of [
        { credentialId: "key" },
        { githubCredentialId: "api" },
        { source: "WORKSPACE" },
        { source: "RELEASE" },
        { repository: "https://github.com.example.net/team/demo" },
    ]) {
        state.projects.value = [{ ...first, ...variant }];
        assert.doesNotMatch(await render(), /创建并运行自动验证/);
        await state.createVerification();
    }
    assert.deepEqual(calls, []);
});

test("服务端拒绝覆盖时展示原因，保留本地画布", async (t) => {
    const { state, calls } = await editor(t, second, { conflict: true });
    await state.createVerification();
    assert.match(state.error.value, /已有流程/);
    assert.equal(state.configuration.value.revision, null);
    assert.equal(state.selectedRun.value, undefined);
    assert.equal(calls.length, 1);
});

test("已启动后读取失败，不以过期画布再次创建", async (t) => {
    const { state, calls, render } = await editor(t, second, {
        missingReload: true,
    });
    await state.createVerification();
    await state.createVerification();
    assert.match(await render(), /已启动/);
    assert.match(state.error.value, /配置读取失败/);
    assert.doesNotMatch(await render(), /创建并运行自动验证/);
    assert.equal(calls.filter(([, method]) => method === "POST").length, 1);
});
