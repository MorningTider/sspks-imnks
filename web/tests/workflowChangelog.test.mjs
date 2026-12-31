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
const { default: Changelog } = await vite.ssrLoadModule(
    "/src/components/WorkflowChangelogFields.vue",
);
const { default: PackageFields } = await vite.ssrLoadModule(
    "/src/components/WorkflowPackageFields.vue",
);
const { saveWorkflow } = await vite.ssrLoadModule(
    "/src/api/upstreamWorkflow.ts",
);

// 用 Vue 的服务端渲染上下文执行真实表单逻辑，不触发 onMounted 中的网络请求。
async function setupForm(component, props) {
    let state;
    const form = {
        ...component,
        setup(props, context) {
            state = component.setup(props, context);
            return state;
        },
        ssrRender() {},
    };
    await renderToString(h(form, props));
    return state;
}

test("新建生成 SPK 节点默认自动读取上游原文，无需启用 AI", async () => {
    const { default: Page } = await vite.ssrLoadModule(
        "/src/pages/AdminWorkflowPage.vue",
    );
    const editor = await setupForm(Page, {});
    const pack = editor.newNode("PACKAGE_SPK", []);
    assert.equal(pack.settings.changelogMode, "UPSTREAM");
    for (const kind of ["BUILD_APPLICATION", "BUILD_SPK", "VERIFY_SPK"]) {
        assert.equal(
            editor.newNode(kind, []).settings?.changelogMode,
            undefined,
        );
    }
});

test("缺省的旧节点与新节点一致，无需改写已保存的流水线", async () => {
    for (const settings of [
        undefined,
        null,
        { incrementRevision: true },
        { changelogMode: null },
    ]) {
        const step = { kind: "PACKAGE_SPK", settings };
        const before = structuredClone(step);
        const html = await renderToString(h(Changelog, { step }));
        assert.match(html, /<option value="UPSTREAM"[^>]* selected>/);
        assert.match(html, /自动提取公开发行说明或提交标题/);
        assert.match(html, /绑定 Git 凭据或无公开来源时，仅写入套件名称和版本/);
        const form = await renderToString(
            h(PackageFields, {
                projectId: "demo",
                changelogMode: settings?.changelogMode,
            }),
        );
        assert.match(form, /更新日志按本次版本自动生成/);
        assert.match(form, /最终更新日志在打包时生成/);
        assert.doesNotMatch(form, /<input[^>]*data-info-key="changelog"/);
        assert.deepEqual(step, before);
    }
});

test("只有手动和自定义方式显示可填写的日志，自动模式解释生成来源和 AI 数据范围", async () => {
    const revision = {
        id: "revision",
        packageInfoSource: 'changelog="手填内容"',
        packageInfo: 'changelog="旧产物"',
    };
    for (const [mode, label] of Object.entries({
        MANUAL: "更新日志",
        UPSTREAM: null,
        COMMIT: null,
        AI: null,
        AI_CUSTOM: "自定义说明",
    })) {
        const step = { kind: "PACKAGE_SPK", settings: { changelogMode: mode } };
        const control = await renderToString(h(Changelog, { step }));
        assert.match(
            control,
            new RegExp('<option value="' + mode + '"[^>]* selected>'),
        );
        assert.equal(
            control.includes("仅发送公开发行说明或公开提交标题"),
            mode.startsWith("AI"),
        );
        assert.equal(control.includes("追加"), mode === "AI_CUSTOM");
        if (mode === "MANUAL") assert.match(control, /每次打包都会复用/);
        else if (mode === "COMMIT") {
            assert.match(control, /使用本次提交标题（含私有仓库）/);
            assert.match(control, /随套件向用户公开，包括私有仓库/);
            assert.match(control, /锁定的提交 SHA 读取提交信息的第一行/);
            assert.match(control, /仅使用本次绑定的 Git 凭据/);
            assert.match(control, /标题不会发送给 AI/);
            assert.match(control, /读取失败时写入套件名称和版本/);
        } else {
            assert.match(control, /优先读取本次标签的发行说明/);
            assert.match(
                control,
                /构建分支或没有发行说明时，尝试读取本次锁定的提交标题/,
            );
            assert.match(
                control,
                /绑定 Git 凭据或无公开来源时，仅写入套件名称和版本/,
            );
        }
        const html = await renderToString(
            h(PackageFields, {
                projectId: "demo",
                revision,
                changelogMode: mode,
            }),
        );
        assert.equal(html.match(/data-info-key="changelog"/g).length, 1);
        if (label) {
            assert.ok(html.includes(label + "（可选）"));
            assert.match(html, /data-info-key="changelog" value="手填内容"/);
        } else {
            assert.doesNotMatch(html, /<input[^>]*data-info-key="changelog"/);
            assert.match(html, /草稿中的手填内容会保留/);
            assert.match(html, /手填内容/);
        }
        assert.doesNotMatch(html, /旧产物|aria-label="changelog 的值"/);
        assert.equal(
            html.includes("最终更新日志在打包时生成"),
            mode !== "MANUAL",
        );
    }
});

test("切换生成方式和 SPK 修订号互不覆盖，显式手动配置保持有效", async () => {
    const { default: Version } = await vite.ssrLoadModule(
        "/src/components/WorkflowPackageVersionFields.vue",
    );
    const step = {
        kind: "PACKAGE_SPK",
        versionFromTag: true,
        settings: { changelogMode: "MANUAL", incrementRevision: true },
    };
    const control = await setupForm(Changelog, { step });
    const version = await setupForm(Version, { step, source: "TAG" });
    assert.equal(control.mode.value, "MANUAL");
    version.increment.value = false;
    assert.equal(step.settings.changelogMode, "MANUAL");
    version.increment.value = true;
    control.mode.value = "UPSTREAM";
    assert.deepEqual(step.settings, {
        changelogMode: "UPSTREAM",
        incrementRevision: true,
    });
});

test("循环节点显式选用提交标题后才生效，保存流水线保留修订号和各架构配置", async (t) => {
    const settings = {
        changelogMode: "AI_CUSTOM",
        incrementRevision: true,
        variants: [
            { architecture: "armv8", revision: "r1" },
            { architecture: "geminilake", revision: "r2" },
        ],
    };
    const call = {
        projectId: null,
        argument: ["armv8", "geminilake"],
        steps: [{ id: "pack", kind: "PACKAGE_SPK", settings }],
    };
    const { default: LoopFields } = await vite.ssrLoadModule(
        "/src/components/WorkflowLoopFields.vue",
    );
    let applied;
    const props = {
        call,
        mode: "LIST",
        path: [],
        inputs: [],
        outputs: [],
        onApply(mode, updated) {
            applied = updated;
        },
    };
    const loop = await setupForm(LoopFields, props);
    const control = await setupForm(Changelog, {
        step: loop.packages.value[0],
    });
    assert.equal(control.mode.value, "AI_CUSTOM");
    control.mode.value = "COMMIT";
    assert.equal(call.steps[0].settings.changelogMode, "AI_CUSTOM");
    loop.apply();
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf") {
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        }
        assert.equal(path, "/api/admin/upstream/projects/demo/workflow");
        assert.equal(options.method, "PUT");
        return Response.json({ data: JSON.parse(options.body) });
    });
    const saved = await saveWorkflow("demo", {
        steps: [{ id: "loop", kind: "FOR_EACH", call: applied }],
    });
    assert.deepEqual(saved.steps[0].call.steps[0].settings, {
        ...settings,
        changelogMode: "COMMIT",
    });
    const html = await renderToString(
        h(Changelog, { step: saved.steps[0].call.steps[0], inLoop: true }),
    );
    assert.match(html, /<option value="COMMIT"[^>]* selected>/);
    assert.match(html, /随套件向用户公开，包括私有仓库/);
});

test("新校验节点只预填唯一机型，矩阵循环继续继承当前架构", async () => {
    const { default: Page } = await vite.ssrLoadModule(
        "/src/pages/AdminWorkflowPage.vue",
    );
    const editor = await setupForm(Page, {});
    const arm = {
        model: "synology_rtd1296_220j",
        arch: "rtd1296",
        firmware: "7.2-64570",
    };
    editor.defaultTarget.value = { profiles: [arm], firmware: "7.4-90080" };
    const verify = editor.newNode("VERIFY_SPK", []);
    assert.equal(verify.targetArchitecture, arm.arch);
    assert.equal(verify.settings.checks.targetModel, arm.model);
    assert.equal(verify.value, arm.firmware);
    assert.equal(
        editor.newNode("VERIFY_SPK", [], true).targetArchitecture,
        undefined,
    );
    editor.defaultTarget.value.profiles.push({ ...arm, firmware: "7.3-86009" });
    assert.equal(
        editor.newNode("VERIFY_SPK", []).targetArchitecture,
        undefined,
    );
    assert.equal(verify.value, arm.firmware);
});
