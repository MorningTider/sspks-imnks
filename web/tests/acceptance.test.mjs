import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    acceptanceError,
    canAuthorize,
    canCancel,
    defaultPolicy,
    guidance,
    readPolicy,
    simpleApproval,
    testTargets,
} from "../src/utils/acceptance.ts";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());

const verify = { id: "static", kind: "VERIFY_SPK", after: ["draft"] };
const approval = {
    id: "review",
    kind: "APPROVAL",
    after: [verify.id],
    input: verify.id,
};
const upgrade = {
    ...defaultPolicy(),
    mode: "UPGRADE",
    baseline: "1.0-1",
    deviceId: "test",
    dataPaths: ["data/sample.db"],
    checkBackup: true,
    healthPort: 8080,
    healthPath: "/ready",
};
const task = {
    id: "task",
    state: "AWAITING_AUTH",
    deadline: Date.now() + 600000,
    revision: 4,
    deviceId: "test",
    deviceName: "测试机",
    host: "test.invalid",
    runId: "run",
    nodeId: "accept",
    policy: upgrade,
    packageId: "sample",
    version: "1.1",
    sha256: "a".repeat(64),
    checks: [],
};
function validate(changes = {}, step = {}) {
    return acceptanceError(
        {
            after: [verify.id],
            input: verify.id,
            value: JSON.stringify({ ...upgrade, ...changes }),
            ...step,
        },
        [verify],
    );
}

test("安装和升级的参数检查保留边界并拒绝未绑定的校验来源", () => {
    assert.equal(validate(), "");
    assert.equal(
        validate({
            deviceId: undefined,
            groupName: "lab",
            timeoutSeconds: 120,
            healthPort: 1,
        }),
        "",
    );
    assert.equal(validate({ timeoutSeconds: 3600, healthPort: 65535 }), "");
    assert.equal(
        validate({
            mode: "INSTALL",
            baseline: undefined,
            checkBackup: false,
            dataPaths: [],
        }),
        "",
    );
    for (const policy of [
        { baseline: "newest" },
        { baseline: "" },
        { mode: "INSTALL" },
        { timeoutSeconds: 119 },
        { timeoutSeconds: 3601 },
        { groupName: "both" },
        { deviceId: "" },
        { healthPort: 65536 },
        { healthPort: undefined },
        { healthPath: "//outside" },
        { healthPath: "http://outside" },
        { healthPath: "/../../outside" },
        { healthPath: "/path?x" },
        { healthPath: "/" + "a".repeat(200) },
        { healthPath: undefined },
        { dataPaths: [] },
        { dataPaths: ["/abs"] },
        { dataPaths: ["../data"] },
        { dataPaths: ["a//b"] },
        { dataPaths: [".sspks-flag"] },
        { dataPaths: ["a".repeat(241)] },
        { dataPaths: ["a", "a"] },
        { dataPaths: Array.from({ length: 17 }, (_, i) => String(i)) },
    ])
        assert.notEqual(validate(policy), "", JSON.stringify(policy));
    for (const step of [
        { input: null },
        { after: [] },
        { conditions: { static: "FINISHED" } },
        { routing: { predicates: { static: {} } } },
        { value: "not-json" },
    ])
        assert.notEqual(validate({}, step), "");
    assert.equal(readPolicy('{"mode":"INSTALL","dataPaths":[1]}'), null);
});

test("设备仅限启用并信任 SSH 的测试机，不合格成员使整组不可用", () => {
    const device = {
        environment: "TEST",
        enabled: true,
        credentialConfigured: true,
        fingerprint: "fingerprint",
        groupName: "lab",
        id: "a",
    };
    const blocked = [
        { enabled: false },
        { environment: "PRODUCTION" },
        { fingerprint: null },
        { credentialConfigured: false },
    ];
    for (const override of blocked) {
        const visible = testTargets([
            device,
            { ...device, ...override, id: "b" },
            { ...device, id: "c", groupName: "other" },
        ]);
        assert.deepEqual(visible.groups, ["other"]);
        assert.deepEqual(
            visible.devices.map((d) => d.id),
            ["a", "c"],
        );
    }
});

test("只有待授权且未超时的任务可授权，复核和终态不可取消或重复安装", () => {
    assert.equal(canAuthorize(task, task.deadline - 1), true);
    assert.equal(canAuthorize(task, task.deadline), false);
    for (const state of ["QUEUED", "PREFLIGHT", "INSTALLING", "RECONCILING"]) {
        assert.equal(canAuthorize({ ...task, state }, Date.now()), false);
        assert.equal(canCancel(state), true);
    }
    for (const state of ["PASSED", "CANCELLED", "REVIEW", "FAILED"]) {
        assert.equal(canCancel(state), false);
        assert.equal(canAuthorize({ ...task, state }, Date.now()), false);
    }
    assert.match(guidance("REVIEW"), /请勿直接重复安装/);
    assert.match(guidance("FAILED"), /新建流水线运行/);
});

async function view(path, props = {}, beforeRender) {
    const { default: Page } = await vite.ssrLoadModule(path);
    let state;
    const wrapper = {
        ...Page,
        setup(p, context) {
            state ??= Page.setup(p, context);
            beforeRender?.(state);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    const html = await render();
    return { html, state, render };
}

test("仅简单串行审批支持一键插入，保留原有静态校验和审批绑定", async () => {
    assert.equal(simpleApproval([verify, approval], verify), approval);
    assert.equal(
        simpleApproval(
            [verify, approval, { ...approval, id: "other" }],
            verify,
        ),
        undefined,
    );
    assert.equal(
        simpleApproval(
            [verify, { ...approval, conditions: { static: "FAILED" } }],
            verify,
        ),
        undefined,
    );
    const { state } = await view("/src/pages/AdminWorkflowPage.vue");
    state.configuration.value = { steps: [verify, { ...approval }] };
    state.selectNode(verify.id);
    state.insertAcceptance();
    const [before, inserted, review] = state.configuration.value.steps;
    assert.equal(before.kind, "VERIFY_SPK");
    assert.equal(inserted.kind, "DEVICE_ACCEPTANCE");
    assert.equal(inserted.input, before.id);
    assert.deepEqual(inserted.after, [before.id]);
    assert.equal(review.input, inserted.id);
    assert.deepEqual(review.after, [inserted.id]);
    assert.equal(readPolicy(inserted.value).deviceId, undefined);
    assert.equal(readPolicy(inserted.value).timeoutSeconds, 900);
    assert.equal(state.selectedId.value, inserted.id);
});

test("运行面板只显示当前节点和运行的报告，报告详情区分复核与可授权任务", async (t) => {
    t.mock.method(globalThis, "fetch", async (url, options) => {
        assert.equal(url, "/api/admin/acceptance?runId=run");
        assert.equal(options.method, undefined);
        return Response.json({
            data: [
                task,
                { ...task, id: "b", nodeId: "other", deviceName: "其他节点" },
                { ...task, id: "c", runId: "another", deviceName: "其他运行" },
            ],
        });
    });
    const { state, render } = await view("/src/pages/AdminAcceptancePage.vue", {
        runId: "run",
        nodeId: "accept",
    });
    await state.load();
    const html = await render();
    assert.match(html, /测试机/);
    assert.doesNotMatch(html, /其他节点|其他运行/);
    assert.match(html, /查看并授权/);
    const report = await view("/src/components/AcceptanceTaskDialog.vue", {
        modelValue: true,
        task: {
            ...task,
            state: "REVIEW",
            checks: [
                {
                    item: "主菜单",
                    verdict: "UNKNOWN",
                    actual: "未确认",
                    expected: "已注册",
                },
            ],
        },
        now: Date.now(),
        loading: false,
        loadError: "",
    });
    assert.match(report.html, /请勿直接重复安装/);
    assert.match(report.html, /未确认/);
    assert.doesNotMatch(report.html, /type="password"|取消任务/);
});

test("授权同步清空密码，防止重复提交，绑定设备、制品和任务修订", async (t) => {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { token: "csrf", headerName: "X-CSRF" },
            });
        calls.push(url);
        assert.equal(options.method, "POST");
        assert.equal(options.headers.get("X-CSRF"), "csrf");
        assert.deepEqual(JSON.parse(options.body), {
            password: "local-test",
            host: task.host,
            sha256: task.sha256,
            revision: task.revision,
        });
        return Response.json({ data: { ...task, state: "QUEUED" } });
    });
    const { state, html } = await view(
        "/src/components/AcceptanceTaskDialog.vue",
        {
            modelValue: true,
            task,
            now: Date.now(),
            loading: false,
            loadError: "",
        },
    );
    assert.match(html, /type="password"/);
    assert.ok(html.includes(task.sha256));
    state.password.value = { value: "local-test" };
    await state.authorize();
    assert.equal(calls.length, 0);
    state.confirmed.value = true;
    const pending = state.authorize();
    assert.equal(state.password.value.value, "");
    await Promise.all([pending, state.authorize()]);
    assert.deepEqual(calls, ["/api/admin/acceptance/task/authorize"]);
    assert.equal(state.failure.value, "");
});

test("取消需明确确认，取消请求不携带密码和授权载荷", async (t) => {
    const requests = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { token: "csrf", headerName: "X-CSRF" },
            });
        assert.equal(options.method, "POST");
        assert.equal(options.body, undefined);
        requests.push(url);
        return Response.json({ data: { ...task, state: "CANCELLED" } });
    });
    const { state } = await view("/src/components/AcceptanceTaskDialog.vue", {
        modelValue: true,
        task,
        now: Date.now(),
        loading: false,
        loadError: "",
    });
    await state.confirmCancel();
    assert.equal(requests.length, 0);
    state.beginCancel();
    await state.confirmCancel();
    assert.deepEqual(requests, ["/api/admin/acceptance/task/cancel"]);
    assert.equal(state.failure.value, "");
});

test("节点表单保存本机 HTTP 路径，切换安装方式和范围时不保留原授权对象", async () => {
    const model = {
        id: "install",
        kind: "DEVICE_ACCEPTANCE",
        after: [verify.id],
        input: verify.id,
        value: JSON.stringify(upgrade),
    };
    const path = "/src/components/WorkflowAcceptanceFields.vue";
    const props = { modelValue: model, steps: [verify, model] };
    const { html } = await view(path, props);
    assert.match(html, /基准版本/);
    assert.match(html, /样本文件/);
    // 服务端渲染完成会销毁监听器，在组件仍存活时模拟字段操作。
    await view(path, props, (state) => {
        state.policy.value.mode = "INSTALL";
        state.changeMode();
        state.policy.value.healthPort = "";
        state.changePort();
        state.changeScope();
        state.policy.value.groupName = "lab";
        const changed = readPolicy(model.value);
        assert.equal(changed.baseline, undefined);
        assert.equal(changed.checkBackup, false);
        assert.equal(changed.healthPort, undefined);
        assert.equal(changed.healthPath, undefined);
        assert.equal(changed.deviceId, undefined);
        assert.equal(changed.groupName, "lab");
        state.policy.value.healthPort = 9000;
        state.changePort();
        assert.equal(readPolicy(model.value).healthPath, "/");
    });
});

test("验收通道只允许已配对并单独启用的测试 Agent", () => {
    const paired = { id: "a", enabled: true, environment: "TEST", groupName: "suite", acceptanceChannel:"AGENT" };
    const visible = testTargets([paired,
        {...paired, id:"b", environment:"PRODUCTION"},
        {...paired, id:"c", acceptanceChannel:"UNPAIRED", credentialConfigured:true, fingerprint:"host"},
        {...paired, id:"d", enabled:false}
    ]);
    assert.deepEqual(visible.devices, [paired]);
    assert.deepEqual(visible.groups, []);
});
