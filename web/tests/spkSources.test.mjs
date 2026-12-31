import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";

const server = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => server.close());

const { sourceLabel } = await server.ssrLoadModule("/src/api/spkSources.ts");
const { default: History } = await server.ssrLoadModule(
    "/src/components/SpkOriginHistory.vue",
);

function history(data) {
    return renderToString(
        h(
            {
                ...History,
                setup(props, context) {
                    const state = History.setup(props, context);
                    state.data.value = data;
                    return state;
                },
            },
            { artifactId: "artifact" },
        ),
    );
}

const task = { manualUpload: false, taskId: "task-12", commitSha: "c0ffee" };
const manual = { ...task, manualUpload: true };

async function view(path) {
    const { default: component } = await server.ssrLoadModule(path);
    let state;
    const wrapper = {
        ...component,
        setup(props, context) {
            state ??= component.setup(props, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper));
    await render();
    return { state, render };
}

const restricted = {
    version: 2,
    allowManualUpload: false,
    requireWorkflowBuild: true,
    rules: [
        {
            packageId: "fixture",
            projectId: null,
            revision: null,
            kinds: ["BUILD"],
        },
    ],
};

test("发布证据按套件独立校验，兼容未提供新字段的服务", async () => {
    const { state, render } = await view(
        "/src/components/SpkSourcePolicyPanel.vue",
    );
    state.apply({ ...restricted });
    assert.doesNotMatch(await render(), /新增发布要求/);
    state.apply({ ...restricted, releaseRules: [] });
    state.addReleaseRule();
    assert.equal(state.invalidRelease.value, true);
    const [rule] = state.policy.value.releaseRules;
    rule.packageId = "sample";
    assert.equal(state.invalidRelease.value, false);
    state.addReleaseRule();
    state.policy.value.releaseRules[1].packageId = " sample ";
    assert.equal(state.invalidRelease.value, true);
    state.deleteReleaseRule(1);
    assert.match(await render(), /首发验证全新安装/);
    assert.equal(state.invalidRelease.value, false);
});

test("版本详情区分同版重放、跨版缺证和实机状态", async () => {
    const rendered = await history({
        known: true,
        events: [],
        releaseEvidence: {
            mode: "FIRST_OR_CROSS",
            scope: "REPLAY",
            baseline: "1.0",
            previousVersion: null,
            status: "PASSED",
            devicePassed: false,
            passed: ["install", "restart"],
            missing: ["cross", "device"],
        },
    });
    assert.match(rendered, /同版重放/);
    assert.match(rendered, /缺少.*跨版本升级.*实机验收/);
    assert.match(rendered, /1\.0/);
    assert.doesNotMatch(rendered, /已满足本项要求/);
});

test("流水线模式仅在独立开关开启时允许上传新草稿，旧开关互不替代", async (t) => {
    let data = { ...restricted, allowManualUpload: true };
    t.mock.method(globalThis, "fetch", async () => Response.json({ data }));
    const { state, render } = await view("/src/pages/AdminUploadPage.vue");
    await state.loadPolicy();
    assert.doesNotMatch(await render(), /type="file"/);
    assert.match(await render(), /前往安装包列表/);
    data = { ...restricted, allowManualDraftUpload: true };
    await state.loadPolicy();
    const draft = await render();
    assert.match(draft, /受限草稿/);
    assert.match(draft, /type="file"/);
    assert.match(draft, /新版本/);
    data.requireWorkflowBuild = false;
    await state.loadPolicy();
    assert.doesNotMatch(await render(), /type="file"/);
    data.allowManualUpload = true;
    await state.loadPolicy();
    const normal = await render();
    assert.match(normal, /type="file"/);
    assert.doesNotMatch(normal, /受限草稿/);
});

test("直传新草稿沿用管理员上传接口，保留被来源策略拒绝的文件", async (t) => {
    const uploaded = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        assert.equal(url, "/api/admin/packages");
        assert.equal(options.method, "POST");
        assert.equal(options.headers.get("X-CSRF"), "test");
        const file = options.body.get("file");
        uploaded.push(file.name);
        if (file.name === "fixture.spk")
            return Response.json(
                { msg: "来源策略禁止此操作", errorCode: "0010026" },
                { status: 403 },
            );
        return Response.json({ data: { state: "DRAFT" } });
    });
    const { state, render } = await view("/src/pages/AdminUploadPage.vue");
    const files = ["example.spk", "fixture.spk"].map(
        (name) => new File(["test"], name),
    );
    state.choose({ target: { files } });
    await state.upload();
    assert.deepEqual(uploaded, []);
    state.policy.value = { ...restricted, allowManualDraftUpload: true };
    await state.upload();
    assert.deepEqual(uploaded, ["example.spk", "fixture.spk"]);
    const result = await render();
    assert.match(result, /example.spk · 通过 · 受限草稿/);
    assert.match(result, /fixture.spk · 失败 · 来源策略禁止此操作/);
    assert.deepEqual(state.selected.value, [files[1]]);
});

test("保存受限草稿开关保留白名单与修订，切换模式不自动放开普通上传", async (t) => {
    const confirm = await server.ssrLoadModule(
        "/src/utils/adminConfirmation.ts",
    );
    const { state, render } = await view(
        "/src/components/SpkSourcePolicyPanel.vue",
    );
    state.apply({ ...restricted });
    assert.doesNotMatch(await render(), /受限草稿/);
    state.apply({ ...restricted, allowManualDraftUpload: false });
    assert.match(await render(), /受限草稿/);
    state.policy.value.allowManualDraftUpload = true;
    let saved;
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf") {
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        }
        assert.equal(options.method, "PUT");
        assert.equal(options.headers.get("X-CSRF"), "test");
        saved = JSON.parse(options.body);
        return Response.json({ data: { ...saved, version: 3 } });
    });
    const saving = state.save();
    confirm.finishAdminConfirmation(true);
    await saving;
    assert.deepEqual(saved, { ...restricted, allowManualDraftUpload: true });
    state.policy.value.requireWorkflowBuild = false;
    state.resetUploadMode();
    assert.equal(state.policy.value.allowManualUpload, false);
    assert.equal(state.policy.value.allowManualDraftUpload, false);
    assert.doesNotMatch(await render(), /受限草稿/);
    state.policy.value.allowManualDraftUpload = true;
    const unrestricted = state.save();
    confirm.finishAdminConfirmation(true);
    await unrestricted;
    assert.equal(saved.requireWorkflowBuild, false);
    assert.equal(saved.allowManualDraftUpload, false);
});

test("可信导入默认关闭，仅在允许管理员上传受限草稿时可单独授权", async (t) => {
    const confirm = await server.ssrLoadModule(
        "/src/utils/adminConfirmation.ts",
    );
    const { state, render } = await view(
        "/src/components/SpkSourcePolicyPanel.vue",
    );
    const drafts = { ...restricted, allowManualDraftUpload: true };
    state.apply(drafts);
    assert.doesNotMatch(await render(), /允许逐包审核可信导入/);
    state.apply({ ...drafts, allowTrustedImports: false });
    assert.match(await render(), /允许逐包审核可信导入/);
    let saved;
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        saved = JSON.parse(options.body);
        return Response.json({ data: saved });
    });
    state.policy.value.allowTrustedImports = true;
    const saving = state.save();
    assert.match(
        confirm.pendingConfirmation.value.message,
        /使先前的可信导入授权失效/,
    );
    confirm.finishAdminConfirmation(true);
    await saving;
    assert.deepEqual(saved, { ...drafts, allowTrustedImports: true });
    state.policy.value.allowManualDraftUpload = false;
    state.resetTrustedImports();
    assert.equal(state.policy.value.allowTrustedImports, false);
    assert.doesNotMatch(await render(), /允许逐包审核可信导入/);
    state.apply({
        ...drafts,
        allowTrustedImports: true,
        requireWorkflowBuild: false,
    });
    const changing = state.save();
    confirm.finishAdminConfirmation(true);
    await changing;
    assert.equal(saved.allowTrustedImports, false);
    assert.equal(saved.allowManualDraftUpload, false);
    assert.equal(saved.allowManualUpload, false);
});

test("版本列表优先展示首次来源，缺少凭据时区分手动上传、成功任务和无记录", () => {
    assert.equal(sourceLabel("BUILD", manual), "平台构建");
    assert.equal(sourceLabel("MANUAL", task), "手动上传");
    assert.equal(sourceLabel("UNKNOWN", manual), "历史手动上传记录");
    assert.equal(sourceLabel("UNKNOWN", task), "历史构建关联");
    assert.equal(sourceLabel("UNKNOWN"), "未记录来源");
    assert.equal(sourceLabel(), "未记录来源");
});

test("历史任务显示提交和缺失凭据提示，手动上传记录与任务可以同时追溯", async () => {
    for (const evidence of [task, manual]) {
        const html = await history({
            known: false,
            events: [],
            legacyEvidence: evidence,
        });
        assert.match(
            html,
            evidence.manualUpload ? /历史手动上传记录/ : /历史构建关联/,
        );
        assert.match(html, /成功构建任务 task-12/);
        assert.match(html, /提交 c0ffee/);
        assert.match(html, /缺少首次入库凭据/);
        if (evidence.manualUpload)
            assert.match(html, /重新开放上传不会补齐凭据/);
        assert.doesNotMatch(html, /平台构建|未记录来源/);
    }
});

test("无记录不推测来源，已有首次记录不显示历史推断", async () => {
    const missing = await history({ known: false, events: [] });
    assert.match(missing, /未记录来源/);
    assert.doesNotMatch(missing, /历史构建|手动上传|缺少首次入库凭据/);
    const known = await history({
        known: true,
        events: [
            { initial: true, kind: "BUILD", trigger: "CRON", recordedAt: 1 },
        ],
        legacyEvidence: manual,
    });
    assert.match(known, /首次入库 · 平台构建 · 定时/);
    assert.doesNotMatch(known, /历史手动上传记录|task-12|未记录来源/);
});
