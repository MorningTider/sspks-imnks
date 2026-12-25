import { test, after } from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { setImmediate } from "node:timers/promises";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";

const server = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    ssr: { noExternal: [/^@xterm\//] },
    optimizeDeps: { noDiscovery: true },
});
after(() => server.close());

async function mount(name, props) {
    const { default: page } = await server.ssrLoadModule(
        "/src/pages/" + name + ".vue",
    );
    let state;
    const wrapper = {
        ...page,
        setup(p, ctx) {
            state ??= page.setup(p, ctx);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}

const first = {
    id: "a",
    name: "测试服务器",
    environment: "TEST",
    status: "ONLINE",
    enabled: true,
    host: "test.invalid",
    port: 22,
    username: "user",
    credentialConfigured: true,
    fingerprint: "fingerprint",
};
const second = {
    ...first,
    id: "b+2",
    name: "生产服务器",
    host: "production.invalid",
    environment: "PRODUCTION",
};
const terminal = "/api/admin/devices/b%2B2/terminal/";
function api(t, devices) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        calls.push(path);
        if (path === terminal + "history")
            return Response.json({
                data: [
                    {
                        id: "audit",
                        actor: "admin",
                        target: second.name,
                        outcome: "OPEN",
                    },
                ],
            });
        if (options.method === "POST") return Response.json({ data: null });
        return Response.json({ data: devices });
    });
    return calls;
}

test("命令行归属服务器列表，返回列表恢复焦点和滚动位置", async (t) => {
    const { state, render } = await mountWorkbench(t);
    state.user.value = { administrator: true };
    state.showSection("devices");
    const list = await render();
    assert.match(list, /服务器列表/);
    assert.doesNotMatch(list, /命令行/);
    state.openTerminal(second.id);
    assert.equal(state.section.value, "devices");
    assert.match(await render(), /返回服务器列表/);
    await state.returnToDevices();
    assert.equal(state.terminalDevice.value, null);
    assert.equal(document.activeElement.focus.mock.callCount(), 1);
    assert.deepEqual(window.scrollTo.mock.calls.at(-1).arguments, [0, 220]);
    state.openTerminal(first.id);
    state.showSection("account");
    assert.equal(state.terminalDevice.value, null);
});

async function mountWorkbench(t) {
    globalThis.window = {
        location: { search: "" },
        scrollY: 220,
        scrollTo: t.mock.fn(),
    };
    globalThis.document = {
        activeElement: { isConnected: true, focus: t.mock.fn() },
    };
    t.after(() => {
        delete globalThis.document;
        delete globalThis.window;
    });
    return mount("AdminPage");
}

test("每台服务器有自己的命令行入口，设备选择不影响命令行目标", async () => {
    const ids = [];
    const { state, render } = await mount("AdminDevicesPage", {
        onOpenTerminal: (id) => ids.push(id),
    });
    state.devices.value = [first, second];
    const html = await render();
    assert.match(html, /打开 测试服务器 的命令行/);
    assert.match(html, /打开 生产服务器 的命令行/);
    state.selectedId.value = first.id;
    state.openTerminal(second.id);
    assert.deepEqual(ids, [second.id]);
    assert.equal(state.selectedId.value, first.id);
});

test("生产机需输入对应主机确认，审计和断开仅作用于当前设备", async (t) => {
    const calls = api(t, [first, second]);
    const back = t.mock.fn();
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
        onBack: back,
    });
    await state.reload();
    const html = await render();
    assert.match(html, /生产服务器/);
    assert.match(html, /输入 production.invalid 授权本次生产操作/);
    assert.doesNotMatch(html, /<select|测试服务器/);
    state.password.value = "test";
    state.confirmed.value = first.host;
    await state.connect();
    assert.deepEqual(calls, ["/api/admin/devices", terminal + "history"]);
    state.sessionId.value = "session";
    assert.match(await render(), /断开并返回服务器列表/);
    await state.disconnect();
    assert.equal(calls[2], terminal + "close");
    assert.match(await render(), /返回服务器列表/);
    state.back();
    assert.equal(back.mock.callCount(), 1);
});

test("目标移除后刷新清空凭证和审计，不能自动改连列表第一台", async (t) => {
    const devices = [first, second];
    const calls = api(t, devices);
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
    });
    await state.reload();
    await setImmediate();
    state.password.value = "test";
    state.confirmed.value = second.host;
    devices.pop();
    await state.reload();
    assert.equal(state.selected.value, undefined);
    assert.equal(state.password.value, "");
    assert.equal(state.confirmed.value, "");
    assert.deepEqual(state.history.value, []);
    assert.doesNotMatch(await render(), /测试服务器|授权并连接|最近会话/);
    assert.deepEqual(calls, [
        "/api/admin/devices",
        terminal + "history",
        "/api/admin/devices",
    ]);
});

test("停用、未配置凭证或未信任指纹的设备允许查看和撤销会话，禁止连接", async (t) => {
    const devices = [];
    const calls = api(t, devices);
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
    });
    for (const [patch, reason] of [
        [{ enabled: false }, /已停用/],
        [{ credentialConfigured: false }, /尚未配置 SSH/],
        [{ fingerprint: null }, /尚未信任 SSH/],
    ]) {
        devices[0] = { ...second, ...patch };
        await state.reload();
        await setImmediate();
        const html = await render();
        assert.match(html, reason);
        assert.match(html, /撤销授权/);
        assert.doesNotMatch(html, /授权并连接/);
        state.password.value = "test";
        state.confirmed.value = second.host;
        await state.connect();
    }
    assert.ok(!calls.includes(terminal + "open"));
});

test("成员的测试机授权撤销后不显示其他设备或管理员审计", async (t) => {
    const devices = [
        { ...first, deviceId: first.id, terminal: true },
        { ...first, deviceId: second.id, name: "测试二", terminal: true },
    ];
    const calls = api(t, devices);
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
        member: true,
    });
    await state.reload();
    assert.match(await render(), /测试二/);
    devices.pop();
    await state.checkAccess();
    const html = await render();
    assert.match(html, /设备授权或连接信息已变化/);
    assert.doesNotMatch(html, /测试服务器|授权并连接|最近会话/);
    assert.deepEqual(calls, Array(2).fill("/api/account/device-space"));
});
