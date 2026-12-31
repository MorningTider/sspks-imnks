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

const path = "/api/admin/upstream/projects";
const workflow = path + "/demo/workflow";
const monitor = {
    scheduled: true,
    revision: "r1",
    monitorOnly: true,
    calendar: { frequency: "HOURLY", minute: 23, zone: "Asia/Shanghai" },
    tagOnly: true,
    steps: [{ id: "source", kind: "RESOURCE", value: "GIT", after: [] }],
};
const suffix = "app_{version}_arm64.spk";

function template(release = false) {
    const steps = release
        ? [
              {
                  id: "source",
                  kind: "RESOURCE",
                  value: "PROJECT_RELEASE",
                  after: [],
                  values: {
                      inputs: [
                          { name: "suffix", type: "STRING", literal: suffix },
                      ],
                      outputs: [],
                  },
              },
          ]
        : [
              ...monitor.steps,
              {
                  id: "build",
                  kind: "BUILD_APPLICATION",
                  value: "",
                  after: ["source"],
              },
              {
                  id: "package",
                  kind: "PACKAGE_SPK",
                  value: "",
                  after: ["build"],
              },
          ];
    return {
        ...monitor,
        monitorOnly: false,
        steps: [
            ...steps,
            {
                id: "verify",
                kind: "VERIFY_SPK",
                value: "7.2",
                after: [steps.at(-1).id],
            },
            { id: "approval", kind: "APPROVAL", value: "", after: ["verify"] },
            { id: "publish", kind: "PUBLISH", value: "", after: ["approval"] },
        ],
    };
}

async function editor(t, draft, { release = false, saved = monitor } = {}) {
    const project = {
        id: "demo",
        name: "demo",
        source: release ? "RELEASE" : "LATEST_TAG",
        releaseAssetSuffix: release ? suffix : "",
        repository: "https://github.com/team/demo",
    };
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        calls.push([url, options.method ?? "GET"]);
        if (url === workflow + "/adaptation-preview")
            return Response.json({
                data: [
                    {
                        stepId: "build",
                        revision: "abc",
                        strategy: "CONTAINER",
                        packages: ["package"],
                    },
                ],
            });
        if (url === workflow) return Response.json({ data: saved });
        if (url === path) return Response.json({ data: [project] });
        if (url === "/api/admin/builds/projects/demo/pipelines")
            return Response.json({ data: [] });
        if (url === workflow + "/template")
            return Response.json({ data: await draft });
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
    assert.equal(state.dirty.value, false);
    calls.length = 0;
    return { state, render, calls };
}

for (const release of [false, true]) {
    const label = release ? "补全成品 SPK 流程" : "补全源码构建流程";
    test(
        label + "仅加载未保存草稿，保留修订、调度与筛选，不执行或发布",
        async (t) => {
            const draft = template(release);
            const { state, render, calls } = await editor(t, draft, {
                release,
            });
            const html = await render();
            assert.ok(html.includes(label));
            await Promise.all([
                state.completeWorkflow(),
                state.completeWorkflow(),
            ]);
            assert.deepEqual(state.configuration.value, draft);
            assert.equal(state.dirty.value, true);
            assert.equal(state.selectedId.value, release ? "source" : "build");
            const updated = await render();
            assert.doesNotMatch(updated, /补全成品 SPK 流程|补全源码构建流程/);
            assert.match(updated, /有未保存的更改/);
            assert.match(
                updated,
                /检查人工审批后手动保存|核对附件规则、套件校验和人工审批后手动保存/,
            );
            assert.match(
                updated,
                /<button type="button" disabled[^>]*>\s*运行流水线/,
            );
            assert.deepEqual(calls, [[workflow + "/template", "GET"]]);
        },
    );
}

test("自定义流程不显示或执行补全", async (t) => {
    const { state, render, calls } = await editor(t, template(), {
        saved: { ...monitor, monitorOnly: false },
    });
    assert.doesNotMatch(await render(), /补全源码构建流程|补全成品 SPK 流程/);
    await state.completeWorkflow();
    assert.equal(calls.length, 0);
});

test("有未保存更改时禁止补全，加载期间的编辑也不会被覆盖", async (t) => {
    const deferred = Promise.withResolvers();
    const { state, render, calls } = await editor(t, deferred.promise);
    state.configuration.value.tagOnly = false;
    assert.match(await render(), /请先保存当前更改/);
    await state.completeWorkflow();
    assert.equal(calls.length, 0);
    state.configuration.value.tagOnly = true;
    const pending = state.completeWorkflow();
    state.configuration.value.steps[0].name = "正在编辑";
    deferred.resolve(template());
    await pending;
    assert.equal(state.configuration.value.steps.length, 1);
    assert.equal(state.configuration.value.steps[0].name, "正在编辑");
    assert.match(state.error.value, /保留当前画布/);
    assert.deepEqual(calls, [[workflow + "/template", "GET"]]);
});

test("服务端修订已变化时保留原流程和已保存状态", async (t) => {
    const { state, calls } = await editor(t, { ...template(), revision: "r2" });
    await state.completeWorkflow();
    assert.match(state.error.value, /修订已变化/);
    assert.deepEqual(state.configuration.value, monitor);
    assert.equal(state.dirty.value, false);
    assert.deepEqual(calls, [[workflow + "/template", "GET"]]);
});

test("BuildKit 主配方、备用配方和矩阵只禁用源码归档，保留依赖归档", async (t) => {
    const saved = template();
    const { state } = await editor(t, saved, { saved });
    state.approvedRevisions.value = [14, 16, 19, 20].map((schemaVersion) => ({
        id: String(schemaVersion),
        schemaVersion,
        template: "shell",
        stages: [
            { executor: schemaVersion === 19 ? "shell" : "buildkit-shell" },
            { executor: "shell", dependencyInput: "deps" },
        ],
    }));
    state.selectNode("build");
    const node = state.selectedStep.value;
    const ports = () => state.fixedInputs.value.map((port) => port.name);
    const deps = { name: "deps", type: "ARCHIVE" };
    const source = { name: "sourceArchive", type: "SOURCE_ARCHIVE" };
    for (const id of ["14", "16", "20"]) {
        node.value = "19";
        node.values = { inputs: [source, deps], outputs: [] };
        assert.deepEqual(ports(), ["sourceArchive", "deps"]);
        node.value = id;
        state.changeBuildRecipe();
        assert.deepEqual(ports(), ["deps"]);
        assert.deepEqual(node.values.inputs, [deps]);
    }
    node.value = "19";
    node.values.inputs.push(source);
    state.changeFallback({ target: { value: "20" } });
    assert.deepEqual(ports(), ["deps"]);
    assert.deepEqual(node.values.inputs, [deps]);
    state.changeFallback({ target: { value: "" } });
    assert.deepEqual(ports(), ["sourceArchive", "deps"]);
    node.settings.variants = [{ revision: "14" }, { revision: "19" }];
    assert.deepEqual(ports(), ["deps"]);
});

test("旧流程中的 BuildKit 源码归档可在保存前解除绑定", async (t) => {
    const saved = template();
    const { state, calls } = await editor(t, saved, { saved });
    state.approvedRevisions.value = [
        { id: "kit", stages: [{ executor: "buildkit-shell" }] },
    ];
    state.selectNode("build");
    const node = state.selectedStep.value;
    node.value = "kit";
    node.values = {
        inputs: [{ name: "sourceArchive", type: "SOURCE_ARCHIVE" }],
        outputs: [],
    };
    await state.saveConfiguration();
    assert.match(state.error.value, /解除源码归档绑定/);
    assert.deepEqual(calls, []);
    state.unbindSourceArchive(node);
    assert.deepEqual(node.values.inputs, []);
});

test("新上游流水线与定时入口默认跟踪新版，已有每次触发和同标签跟踪保持不变", async (t) => {
    const { state, calls } = await editor(t, template());
    state.useConfiguration({ steps: [], revision: null, scheduled: false });
    state.addEntry();
    assert.equal(state.configuration.value.tagOnly, true);
    assert.equal(state.configuration.value.entries[0].newVersionOnly, true);
    const entry = {
        ...state.configuration.value.entries[0],
        newVersionOnly: false,
    };
    state.useConfiguration({ ...monitor, tagOnly: false, entries: [entry] });
    assert.equal(state.configuration.value.tagOnly, false);
    assert.equal(state.configuration.value.entries[0].newVersionOnly, false);
    state.projects.value[0].source = "WORKSPACE";
    state.useConfiguration({ steps: [], revision: null, scheduled: false });
    state.addEntry();
    assert.equal(state.configuration.value.entries[0].newVersionOnly, false);
    assert.deepEqual(calls, []);
});

test("补全成品流程必须选择校验目标，只有旧修订中原有的空目标可沿用", async (t) => {
    const { state, calls, render } = await editor(t, template(true), {
        release: true,
    });
    await state.completeWorkflow();
    await state.saveConfiguration();
    assert.equal(state.selectedId.value, "verify");
    assert.match(state.error.value, /选择校验目标/);
    assert.match(await render(), /请选择校验目标/);
    assert.deepEqual(calls, [[workflow + "/template", "GET"]]);
    state.useConfiguration(template(true));
    assert.match(await render(), /旧修订未指定校验目标/);
});

test("保存时预览服务器判定的适配范围，显示应用归档绑定，取消不写入流程", async (t) => {
    const config = template();
    const { state, calls } = await editor(t, config, { saved: config });
    const { pendingConfirmation, finishAdminConfirmation } =
        await vite.ssrLoadModule("/src/utils/adminConfirmation.ts");
    const promise = state.confirmAdaptation("demo", config);
    await new Promise((resolve) => setImmediate(resolve));
    assert.match(pendingConfirmation.value.message, /同步入口与组包.*package/);
    finishAdminConfirmation(false);
    assert.equal(await promise, false);
    assert.deepEqual(calls, [[workflow + "/adaptation-preview", "POST"]]);
});
