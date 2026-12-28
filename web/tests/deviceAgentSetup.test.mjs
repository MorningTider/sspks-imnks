import { after, test } from "node:test";
import assert from "node:assert/strict";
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
const { default: component } = await server.ssrLoadModule(
    "/src/components/DeviceAgentPanel.vue",
);

const device = {
    id: "a+b",
    name: "示例设备",
    enabled: true,
    environment: "PRODUCTION",
    username: "demo",
    host: "nas.invalid",
    port: 1022,
    credentialConfigured: true,
    fingerprint: "trusted",
};
const url = "/api/admin/devices/a%2Bb/agent";
const waiting = { paired: false, online: false, capabilities: [] };
const offline = { ...waiting, paired: true };
const active = () => ({
    ...offline,
    online: true,
    lastSeenAt: Date.now(),
    snapshotAt: Date.now(),
});
async function panel(
    t,
    { initial = waiting, target = device, post, blocked = false } = {},
) {
    globalThis.location = new URL("https://platform.invalid");
    t.after(() => {
        delete globalThis.location;
    });
    const requests = [];
    const status = { current: initial };
    t.mock.method(globalThis, "fetch", async (path, { method, body }) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        requests.push({ path, method, body: body && JSON.parse(body) });
        if (method === "POST") return post(status);
        assert.equal(path, url);
        if (status.current instanceof Error) throw status.current;
        return Response.json({ data: status.current });
    });
    const onSync = t.mock.fn();
    const onSnapshot = t.mock.fn();
    let state;
    const wrapper = {
        ...component,
        setup(p, ctx) {
            state ??= component.setup(p, ctx);
            return state;
        },
    };
    const render = () =>
        renderToString(
            h(wrapper, { device: target, blocked, onSync, onSnapshot }),
        );
    await render();
    await state.reload();
    return { state, render, requests, onSync, onSnapshot, status };
}

test("一键配置须管理员显式确认，双击只发起一次，成功后采用当前设备新快照", async (t) => {
    const result = Promise.withResolvers();
    const { state, requests, render, onSync } = await panel(t, {
        initial: { ...waiting, expiresAt: Date.now() + 60000 },
        post: () => result.promise,
    });
    const summary = await render();
    assert.match(summary, />\s*一键配置\s*<\/button>/);
    assert.doesNotMatch(summary, /sspks_agent.py|type="password"/);
    state.openSetup();
    await state.confirmSetup();
    assert.deepEqual(
        requests.map((r) => r.method),
        ["GET"],
    );
    const dialog = await render();
    assert.match(dialog, /生产 · 示例设备/);
    assert.match(dialog, /demo@nas.invalid · 1022/);
    assert.match(dialog, /~\/.sspks-agent\/a\+b\//);
    assert.match(dialog, /未使用的配对码将失效/);
    assert.match(dialog, /当前工作台管理员密码/);
    assert.match(dialog, /确认配置并启动/);
    assert.equal(dialog.match(/<input\b/g).length, 1);
    assert.match(dialog, /type="password"/);

    state.setupPassword.value = "test";
    const submit = state.confirmSetup();
    assert.equal(state.setupPassword.value, "");
    assert.equal(state.working.value, true);
    await state.confirmSetup();
    await state.reload();
    result.resolve(Response.json({ data: active() }));
    await submit;
    assert.equal(requests.length, 2);
    assert.deepEqual(requests[1], {
        method: "POST",
        path: url + "/setup",
        body: {
            environment: "PRODUCTION",
            productionConfirmed: true,
            fingerprint: "trusted",
            username: "demo",
            host: device.host,
            port: 1022,
            password: "test",
        },
    });
    assert.equal(onSync.mock.callCount(), 1);
    assert.equal(onSync.mock.calls[0].arguments[0].id, device.id);
    const online = await render();
    assert.match(online, /采用 Agent 快照/);
    assert.doesNotMatch(online, /一键配置|重新启动|type="password"/);
});

test("未信任 SSH、未启用、忙碌、在线均不会触发写入，手动配对仍可用", async (t) => {
    const { state, requests, render, status } = await panel(t, {
        target: { ...device, credentialConfigured: false, fingerprint: null },
        post: () =>
            Response.json({
                data: { code: "code", expiresAt: Date.now() + 60000 },
            }),
    });
    state.openSetup();
    assert.equal(state.setupOpen.value, false);
    state.expanded.value = true;
    assert.match(await render(), /生成配对码/);
    await state.pair();
    assert.equal(requests.at(-1).path, url + "/pair");
    assert.match(await render(), /一次性配对码/);
    state.toggle();
    assert.equal(state.ticket.value, undefined);
    status.current = active();
    await state.reload();
    state.expanded.value = true;
    assert.match(await render(), /解除配对/);
    for (const fixture of [
        { target: { ...device, fingerprint: null } },
        { target: { ...device, enabled: false } },
        { initial: active() },
        { blocked: true },
    ]) {
        const view = await panel(t, fixture);
        view.state.openSetup();
        assert.equal(view.state.setupOpen.value, false);
        assert.deepEqual(
            view.requests.map((r) => r.method),
            ["GET"],
        );
    }
});

test("测试设备仅在离线时可重新启动，明确提示手动配对客户端需自行启动", async (t) => {
    const { state, requests, render, onSync } = await panel(t, {
        initial: offline,
        target: {
            ...device,
            environment: "TEST",
            lastSyncAt: Date.now() + 5000,
        },
        post: () => Response.json({ data: active() }),
    });
    assert.match(await render(), />\s*重新启动\s*<\/button>/);
    state.openSetup();
    const dialog = await render();
    assert.match(dialog, /测试 · 示例设备/);
    assert.match(dialog, /手动配对的客户端请在 NAS 上启动/);
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.equal(requests.at(-1).body.productionConfirmed, false);
    assert.equal(onSync.mock.callCount(), 0);
    assert.match(await render(), /等待新快照/);
});

test("失败后重新读取状态并允许重新授权，不回显密钥或重复发送密码", async (t) => {
    let attempt = 0;
    const { state, requests, render, onSync } = await panel(t, {
        post: () =>
            ++attempt === 1
                ? Response.json(
                      { msg: "不要回显 mock-secret" },
                      { status: 403 },
                  )
                : Response.json({ data: active() }),
    });
    state.openSetup();
    state.setupPassword.value = "mock-secret";
    await state.confirmSetup();
    assert.equal(state.setupPassword.value, "");
    assert.equal(state.working.value, false);
    assert.doesNotMatch(await render(), /mock-secret/);
    assert.match(await render(), /重试/);
    await state.confirmSetup();
    assert.deepEqual(
        requests.map((r) => r.method),
        ["GET", "POST", "GET"],
    );
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.equal(onSync.mock.callCount(), 1);
});

test("配置响应丢失后仅查询状态，在线也不自动采纳未确认的快照", async (t) => {
    const { state, requests, render, onSync } = await panel(t, {
        post: (status) => {
            status.current = active();
            throw new TypeError("lost");
        },
    });
    state.openSetup();
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.deepEqual(
        requests.map((r) => r.method),
        ["GET", "POST", "GET"],
    );
    assert.equal(onSync.mock.callCount(), 0);
    assert.match(await render(), /Agent 已在线/);
    state.openSetup();
    assert.equal(state.setupOpen.value, false);
});

test("配置与状态查询都断线时，需先刷新状态才可再授权", async (t) => {
    const { state, status, requests, render } = await panel(t, {
        post: (status) => {
            status.current = new TypeError("offline");
            throw status.current;
        },
    });
    state.openSetup();
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.match(await render(), /请先刷新状态/);
    state.openSetup();
    assert.equal(state.setupOpen.value, false);
    status.current = waiting;
    await state.reload();
    state.openSetup();
    assert.equal(state.setupOpen.value, true);
    assert.deepEqual(
        requests.map((r) => r.method),
        ["GET", "POST", "GET", "GET"],
    );
});

test("取消授权立即清空工作台密码，重新打开不会沿用或发出写请求", async (t) => {
    const { state, requests } = await panel(t);
    state.openSetup();
    state.setupPassword.value = "test";
    state.closeSetup();
    state.openSetup();
    assert.equal(state.setupPassword.value, "");
    await state.confirmSetup();
    assert.deepEqual(
        requests.map((r) => r.method),
        ["GET"],
    );
});

test("已配对但启动失败时保留诊断，后续只提供重新启动", async (t) => {
    const { state, render, onSync } = await panel(t, {
        post: (status) => {
            status.current = offline;
            return Response.json(
                { msg: "未收到 Agent 的新清单" },
                { status: 502 },
            );
        },
    });
    state.openSetup();
    state.setupPassword.value = "test";
    await state.confirmSetup();
    const html = await render();
    assert.match(html, /未收到 Agent 的新清单/);
    assert.match(html, />\s*重新启动\s*<\/button>/);
    assert.doesNotMatch(html, /type="password"|>\s*一键配置\s*<\/button>/);
    assert.equal(onSync.mock.callCount(), 0);
});

test("只读检查不发送管理员密码或写入请求，失败后可以再次检查", async (t) => {
    let denied = true;
    const { state, render, requests, onSync } = await panel(t, {
        post: () =>
            denied
                ? Response.json(
                      { code: "1", msg: "家目录不可用" },
                      { status: 502 },
                  )
                : Response.json({ code: "0", data: null }),
    });
    await state.checkEnvironment();
    assert.equal(requests.length, 1);
    state.openSetup();
    state.setupPassword.value = "test-password";
    await state.checkEnvironment();
    assert.match(await render(), /家目录不可用/);
    denied = false;
    await state.checkEnvironment();
    assert.match(await render(), /Python 和目录权限检查通过/);
    assert.equal(state.setupFailure.value, "");
    assert.equal(requests.length, 3);
    for (const request of requests.slice(1)) {
        assert.equal(request.path, url + "/check");
        assert.equal(request.method, "POST");
        assert.equal(request.body, undefined);
    }
    assert.equal(onSync.mock.callCount(), 0);
    state.closeSetup();
    assert.equal(state.checked.value, false);
});

function directoryFailure(errorCode) {
    return Response.json(
        { code: "1", errorCode, msg: "Agent 目录权限需要收紧" },
        { status: 409 },
    );
}

test("检查发现空目录后只有明确勾选并重新授权才会收紧权限", async (t) => {
    let step = 0;
    const { state, requests, render, onSync } = await panel(t, {
        post: () => {
            if (++step === 1) return directoryFailure("0100048");
            if (step === 2) return directoryFailure("0100049");
            return Response.json({ data: active() });
        },
    });
    state.openSetup();
    await state.checkEnvironment();
    assert.equal(state.repairEmpty.value, false);
    const html = await render();
    assert.match(
        html,
        /type="checkbox".*空 Agent 目录.*0700.*不修改家目录、符号链接或已有文件/s,
    );
    assert.match(html, /确认配置并启动/);
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.equal(requests[2].path, url + "/setup");
    assert.equal(state.setupPassword.value, "");
    assert.equal(state.repairEmpty.value, false);
    assert.equal(state.canRepairEmpty.value, true);
    state.repairEmpty.value = true;
    assert.match(await render(), /收紧空目录权限并启动/);
    await state.confirmSetup();
    assert.equal(requests.length, 4);
    state.setupPassword.value = "new-password";
    await state.confirmSetup();
    assert.deepEqual(requests.at(-1), {
        path: url + "/setup?repairEmpty=true",
        method: "POST",
        body: { ...requests[2].body, password: "new-password" },
    });
    assert.equal(state.repairEmpty.value, false);
    assert.equal(state.canRepairEmpty.value, false);
    assert.equal(onSync.mock.callCount(), 1);
});

test("复查、关闭和重复失败都清空空目录修复选择", async (t) => {
    const { state, requests, render } = await panel(t, {
        post: () => directoryFailure("0100048"),
    });
    state.openSetup();
    await state.checkEnvironment();
    state.repairEmpty.value = true;
    await state.checkEnvironment();
    assert.equal(state.repairEmpty.value, false);
    state.repairEmpty.value = true;
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.equal(state.repairEmpty.value, false);
    assert.equal(state.setupPassword.value, "");
    state.repairEmpty.value = true;
    state.closeSetup();
    state.openSetup();
    assert.equal(state.repairEmpty.value, false);
    assert.doesNotMatch(await render(), /type="checkbox"/);
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.deepEqual(
        requests.filter((r) => r.method === "POST").map((r) => r.path),
        [
            url + "/check",
            url + "/check",
            url + "/setup?repairEmpty=true",
            url + "/setup",
        ],
    );
});

test("仅按空目录错误码和未配对状态提供修复，其他错误与重启不附加参数", async (t) => {
    for (const [initial, errorCode] of [
        [waiting, "0100028"],
        [waiting, undefined],
        [waiting, 100048],
        [offline, "0100048"],
    ]) {
        const { state, requests, render } = await panel(t, {
            initial,
            post: () => directoryFailure(errorCode),
        });
        state.openSetup();
        await state.checkEnvironment();
        assert.doesNotMatch(await render(), /type="checkbox"/);
        state.repairEmpty.value = true;
        state.setupPassword.value = "test";
        await state.confirmSetup();
        assert.equal(requests[2].path, url + "/setup");
        assert.doesNotMatch(await render(), /type="checkbox"/);
    }
});

test("暂停刷新后，过期心跳不会继续显示在线或允许采用快照", async (t) => {
    const initial = active();
    const { state, status, render, requests } = await panel(t, { initial });
    assert.match(await render(), /在线/);
    const count = requests.length;
    state.now.value = initial.lastSeenAt + 181_000;
    const stale = await render();
    assert.match(stale, /心跳状态待刷新/);
    assert.doesNotMatch(stale, />在线/);
    assert.equal(state.ready.value, false);
    assert.equal(requests.length, count);
    status.current = active();
    await state.refresh();
    assert.match(await render(), /在线/);
    assert.equal(state.ready.value, true);
});

const sha256 = "be".repeat(32);
const checkButton = />\s*检查版本\s*<\/button>/;
const upgradeButton = />\s*一键升级采集脚本\s*<\/button>/;
const testDevice = { ...device, environment: "TEST" };
function collector(state, snapshotAt = null) {
    return Response.json({ data: { state, snapshotAt, sha256 } });
}
test("生产设备检查脚本需单独授权，发现更新后不会自动升级或切换来源", async (t) => {
    const { state, requests, render, onSync, onSnapshot } = await panel(t, {
        initial: { ...active(), snapshotAt: null },
        target: { ...device, snapshot: { source: "SSH" } },
        post: () => collector("UPDATE_AVAILABLE"),
    });
    const summary = await render();
    assert.match(summary, checkButton);
    assert.match(summary, upgradeButton);
    assert.doesNotMatch(summary, /type="password"/);
    state.openCollector("check");
    const dialog = await render();
    assert.match(dialog, /生产 · 示例设备/);
    assert.match(dialog, /demo@nas.invalid · 1022/);
    assert.match(dialog, /SSH 指纹 trusted/);
    assert.match(dialog, /~\/.sspks-agent\/a\+b\/inventory.sh/);
    assert.match(dialog, /只比较脚本版本，不写入文件/);
    assert.doesNotMatch(dialog, /检查安装环境|收紧空目录/);
    state.setupPassword.value = "mock-password";
    await state.confirmSetup();
    assert.equal(requests.length, 1);
    state.productionConfirmed.value = true;
    state.repairEmpty.value = true;
    await state.confirmSetup();
    assert.equal(state.setupPassword.value, "");
    assert.equal(state.productionConfirmed.value, false);
    assert.deepEqual(requests[1], {
        method: "POST",
        path: url + "/collector/check",
        body: {
            username: device.username,
            host: device.host,
            port: device.port,
            environment: "PRODUCTION",
            productionConfirmed: true,
            fingerprint: "trusted",
            password: "mock-password",
        },
    });
    await state.reload();
    const checked = await render();
    assert.match(checked, /有可用更新/);
    assert.match(checked, upgradeButton);
    assert.match(checked, new RegExp(sha256));
    state.openCollector("upgrade");
    await state.confirmSetup();
    state.setupPassword.value = "another-password";
    await state.confirmSetup();
    state.productionConfirmed.value = true;
    state.closeSetup();
    assert.equal(state.setupPassword.value, "");
    assert.equal(state.productionConfirmed.value, false);
    assert.deepEqual(
        requests.map((r) => r.method),
        ["GET", "POST", "GET", "GET"],
    );
    assert.equal(onSync.mock.callCount(), 0);
    assert.equal(onSnapshot.mock.callCount(), 0);
});

test("可直接升级，双击只提交一次，收到验证快照后仅读取已采用的 Agent 清单", async (t) => {
    const result = Promise.withResolvers();
    const sample = Date.now() - 60_000;
    const target = {
        ...testDevice,
        snapshot: { source: "AGENT" },
        connectedHost: "Agent",
        lastSyncAt: sample,
        lastAttemptAt: sample,
        status: "ONLINE",
    };
    const { state, status, requests, render, onSync, onSnapshot } = await panel(
        t,
        {
            target,
            initial: { ...active(), snapshotAt: sample },
            post: () => result.promise,
        },
    );
    state.openCollector("upgrade");
    const dialog = await render();
    assert.match(dialog, /版本不同时才替换采集脚本/);
    assert.doesNotMatch(dialog, /type="checkbox"/);
    state.setupPassword.value = "test";
    const submit = state.confirmSetup();
    assert.equal(state.setupPassword.value, "");
    assert.match(await render(), /正在核对脚本/);
    await state.confirmSetup();
    await state.reload();
    status.current = active();
    result.resolve(collector("UPDATED", status.current.snapshotAt));
    await submit;
    assert.deepEqual(
        requests.map((r) => r.method),
        ["GET", "POST", "GET"],
    );
    assert.equal(requests[1].path, url + "/collector/upgrade");
    assert.equal(requests[1].body.productionConfirmed, false);
    assert.equal(requests[1].body.fingerprint, device.fingerprint);
    const updated = await render();
    assert.match(updated, /采集脚本已升级.*新快照/s);
    assert.match(updated, checkButton);
    assert.doesNotMatch(updated, upgradeButton);
    assert.equal(onSync.mock.callCount(), 0);
    assert.deepEqual(
        onSnapshot.mock.calls.map((c) => c.arguments),
        [[device.id]],
    );
});

test("检查或直接升级遇到相同版本时隐藏升级按钮，重新检查有更新时恢复", async (t) => {
    for (const action of ["check", "upgrade"]) {
        let result = "CURRENT";
        const { state, render, requests } = await panel(t, {
            initial: active(),
            post: () => collector(result),
        });
        state.openCollector(action);
        state.setupPassword.value = "test";
        state.productionConfirmed.value = true;
        await state.confirmSetup();
        assert.equal(requests.at(-2).path, url + "/collector/" + action);
        assert.equal(requests.at(-2).body.productionConfirmed, true);
        await state.reload();
        const html = await render();
        assert.match(html, /已是平台当前版本，未修改文件/);
        assert.doesNotMatch(html, /采集脚本已升级|新快照/);
        assert.match(html, checkButton);
        assert.doesNotMatch(html, upgradeButton);

        result = "UPDATE_AVAILABLE";
        state.openCollector("check");
        state.setupPassword.value = "test";
        state.productionConfirmed.value = true;
        await state.confirmSetup();
        assert.match(await render(), upgradeButton);
    }
});

test("升级断线或响应不完整时不以在线状态推断成功，不重发请求或泄露密码", async (t) => {
    for (const [post, message] of [
        [
            () => {
                throw new TypeError("断线");
            },
            /无法确认升级结果/,
        ],
        [() => collector("UPDATED"), /请重新检查版本/],
        [
            () => Response.json({ msg: "mock-password" }, { status: 403 }),
            /无法确认升级结果/,
        ],
        [
            () =>
                Response.json(
                    { msg: "非受管目录", errorCode: "0100051" },
                    { status: 409 },
                ),
            /非受管目录/,
        ],
    ]) {
        const { state, render, requests, onSync } = await panel(t, {
            initial: active(),
            target: testDevice,
            post,
        });
        state.openCollector("upgrade");
        state.setupPassword.value = "mock-password";
        await state.confirmSetup();
        const html = await render();
        assert.match(html, message);
        assert.doesNotMatch(html, /采集脚本已升级|mock-password/);
        assert.match(html, upgradeButton);
        assert.equal(onSync.mock.callCount(), 0);
        assert.deepEqual(
            requests.map((r) => r.method),
            ["GET", "POST", "GET"],
        );
    }
});

test("仅已配对、在线、启用、已信任且空闲的设备可打开采集脚本授权", async (t) => {
    for (const fixture of [
        { initial: waiting },
        { initial: offline },
        { initial: { ...active(), lastSeenAt: Date.now() - 181_000 } },
        { target: { ...device, enabled: false } },
        { target: { ...device, credentialConfigured: false } },
        { target: { ...device, fingerprint: null } },
        { blocked: true },
    ]) {
        const { state, requests } = await panel(t, {
            initial: active(),
            ...fixture,
        });
        state.openCollector("check");
        state.openCollector("upgrade");
        assert.equal(state.setupOpen.value, false);
        assert.equal(requests.length, 1);
    }
});

test("授权时心跳过期会阻止提交，重新配对后不沿用上一客户端的检查结果", async (t) => {
    const initial = { ...active(), pairedAt: Date.now() - 60000 };
    const { state, render, requests, status } = await panel(t, {
        initial,
        target: testDevice,
        post: () => collector("UPDATE_AVAILABLE"),
    });
    state.openCollector("check");
    state.setupPassword.value = "test";
    state.now.value = initial.lastSeenAt + 181_000;
    await state.confirmSetup();
    assert.equal(requests.length, 1);
    assert.match(await render(), /关闭弹窗并刷新 Agent 状态/);
    state.closeSetup();
    await state.reload();
    state.openCollector("check");
    state.setupPassword.value = "test";
    await state.confirmSetup();
    assert.match(await render(), /有可用更新/);
    status.current = { ...active(), pairedAt: Date.now() };
    await state.reload();
    assert.doesNotMatch(await render(), /有可用更新|SHA-256/);
});

test("已采用的 Agent 收到新清单自动读取，纯心跳不触发同步，不写设备", async (t) => {
    const sample = Date.now() - 60000;
    const target = {
        ...device,
        snapshot: { source: "AGENT" },
        connectedHost: "Agent",
        status: "ONLINE",
        lastSyncAt: sample,
        lastAttemptAt: sample,
        error: null,
    };
    const { onSync, onSnapshot, status, state, render, requests } = await panel(
        t,
        { initial: { ...active(), snapshotAt: sample }, target },
    );
    assert.match(await render(), /清单自动同步/);
    assert.doesNotMatch(await render(), /采用 Agent 快照/);
    await state.refresh();
    assert.equal(onSnapshot.mock.callCount(), 0);
    status.current = active();
    await state.refresh();
    assert.match(await render(), /新快照待同步/);
    assert.deepEqual(
        onSnapshot.mock.calls.map((c) => c.arguments),
        [[device.id]],
    );
    assert.equal(onSync.mock.callCount(), 0);
    assert.ok(requests.every((r) => r.method === "GET"));
});
for (const [reason, overrides] of Object.entries({
    SSH: { snapshot: { source: "SSH" } },
    连接重设: { lastAttemptAt: null },
    连接失败: { status: "OFFLINE", error: "SSH 失败" },
})) {
    test(reason + " 不会自动切换清单来源", async (t) => {
        const sample = Date.now() - 60000;
        const target = {
            ...device,
            snapshot: { source: "AGENT" },
            connectedHost: "Agent",
            status: "ONLINE",
            lastSyncAt: sample,
            lastAttemptAt: sample,
            error: null,
            ...overrides,
        };
        const { render, onSnapshot, onSync } = await panel(t, {
            initial: active(),
            target,
        });
        assert.equal(onSnapshot.mock.callCount(), 0);
        assert.equal(onSync.mock.callCount(), 0);
        assert.match(await render(), /采用 Agent 快照/);
    });
}
