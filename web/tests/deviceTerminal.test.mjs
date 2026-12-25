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
function api(t, devices, onOpen) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        calls.push(path);
        if (path === terminal + "open" && onOpen) return onOpen();
        if (options.method === "POST") return Response.json({ data: null });
        return Response.json({ data: devices });
    });
    return calls;
}

test("命令行弹窗保留服务器页面，关闭后恢复焦点和滚动位置", async (t) => {
    const { state, render } = await mountWorkbench(t);
    state.user.value = { administrator: true };
    state.showSection("devices");
    const list = await render();
    assert.match(list, /服务器列表/);
    assert.doesNotMatch(list, /命令行/);
    state.openTerminal(second.id);
    assert.equal(state.section.value, "devices");
    assert.equal(state.terminalDevice.value.id, second.id);
    const modal = await render();
    assert.match(modal, /服务器列表/);
    assert.match(modal, /<dialog[^>]*shell-page/);
    assert.match(modal, /登录命令行/);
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

test("服务器列表不展示命令行入口，详情只能打开当前设备的终端", async (t) => {
    globalThis.location = new URL("https://platform.invalid");
    t.after(() => {
        delete globalThis.location;
    });
    const ids = [];
    const { state, render } = await mount("AdminDevicesPage", {
        onOpenTerminal: (id) => ids.push(id),
    });
    state.devices.value = [first, second];
    const list = await render();
    assert.match(list, /添加服务器/);
    assert.match(list, /测试服务器/);
    assert.match(list, /生产服务器/);
    assert.doesNotMatch(list, /命令行|返回服务器列表/);
    state.openTerminal(second.id);
    assert.deepEqual(ids, []);
    state.selectedId.value = first.id;
    const detail = await render();
    assert.match(detail, /打开 测试服务器 的命令行/);
    assert.match(detail, /返回服务器列表/);
    assert.doesNotMatch(detail, /打开 生产服务器 的命令行/);
    state.openTerminal(second.id);
    state.openTerminal(first.id);
    assert.deepEqual(ids, [first.id]);
});

test("仅登录成功后显示终端，可最大化、还原及关闭，Esc 留给远端应用", async (t) => {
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
    assert.match(html, /aria-label="关闭"/);
    assert.doesNotMatch(
        html,
        /<select|测试服务器|class="console"|最近会话|最大化/,
    );
    state.password.value = "test";
    state.confirmed.value = first.host;
    await state.connect();
    assert.deepEqual(calls, ["/api/admin/devices"]);
    state.sessionId.value = "session";
    const connected = await render();
    assert.match(connected, /SSH 终端/);
    assert.match(connected, /class="console"/);
    assert.match(connected, /aria-label="最大化"/);
    assert.match(connected, /点击终端.*pwd.*查看当前目录.*exit.*退出/);
    assert.doesNotMatch(connected, /授权并连接|最近会话|当前工作台管理员密码/);
    state.cancel();
    assert.equal(back.mock.callCount(), 0);
    await state.toggleMaximize();
    assert.match(await render(), /aria-label="还原"/);
    await state.toggleMaximize();
    assert.match(await render(), /aria-label="最大化"/);
    state.back();
    await setImmediate();
    assert.deepEqual(calls, ["/api/admin/devices", terminal + "close"]);
    assert.equal(back.mock.callCount(), 1);
    assert.equal(state.sessionId.value, "");
    assert.equal(state.password.value, "");
    assert.equal(state.confirmed.value, "");
    assert.doesNotMatch(await render(), /class="console"|最近会话/);
});

test("授权失败清空密码与确认内容，重新输入可重试", async (t) => {
    const calls = api(t, [second], () =>
        Response.json({ msg: "拒绝连接" }, { status: 403 }),
    );
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
    });
    await state.reload();
    for (let attempt = 0; attempt < 2; attempt++) {
        state.password.value = "test";
        state.confirmed.value = second.host;
        await state.connect();
        const html = await render();
        assert.match(html, /拒绝连接/);
        assert.match(html, /授权并连接/);
        assert.doesNotMatch(html, /class="console"|最近会话/);
        assert.equal(state.password.value, "");
        assert.equal(state.confirmed.value, "");
    }
    assert.deepEqual(calls, [
        "/api/admin/devices",
        terminal + "open",
        terminal + "open",
    ]);
});

test("等待登录时关闭弹窗，新建立的远端会话立即关闭", async (t) => {
    const result = Promise.withResolvers();
    const calls = api(t, [second], () => result.promise);
    const back = t.mock.fn();
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
        onBack: back,
    });
    await state.reload();
    state.password.value = "test";
    state.confirmed.value = second.host;
    const opening = state.connect();
    await setImmediate();
    assert.equal(state.password.value, "");
    assert.match(await render(), /正在连接 SSH/);
    state.cancel();
    result.resolve(Response.json({ data: { id: "late", host: second.host } }));
    await opening;
    assert.deepEqual(calls, [
        "/api/admin/devices",
        terminal + "open",
        terminal + "close",
    ]);
    assert.equal(back.mock.callCount(), 1);
    assert.equal(state.sessionId.value, "");
    assert.doesNotMatch(await render(), /class="console"/);
});

test("授权提示区分工作台密码和 SSH 凭证，生产机须完整填写主机地址", async () => {
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
    });
    const disabled = /<button[^>]*disabled[^>]*>\s*授权并连接/;
    for (const host of ["production.invalid", "192.0.2.1", "2001:db8::2"]) {
        state.selected.value = { ...second, host };
        state.password.value = "";
        state.confirmed.value = "";
        const blank = await render();
        assert.match(blank, /本人登录 SSPKS 的密码/);
        assert.match(blank, /已保存的群晖凭证/);
        assert.match(blank, disabled);
        state.password.value = "test";
        state.confirmed.value = host.slice(0, -1);
        const incomplete = await render();
        assert.match(incomplete, /请完整输入上方的主机地址，不带端口/);
        assert.doesNotMatch(incomplete, /aria-invalid="true"/);
        assert.match(incomplete, disabled);
        state.confirmed.value = host + ":22";
        const invalid = await render();
        assert.match(invalid, /主机地址不匹配/);
        assert.match(invalid, /aria-invalid="true"/);
        assert.match(invalid, disabled);
        state.confirmed.value = host;
        const valid = await render();
        assert.match(valid, /授权并连接/);
        assert.doesNotMatch(valid, disabled);
    }
});

test("目标移除后刷新清空凭证，不能自动改连列表第一台", async (t) => {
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
    assert.doesNotMatch(await render(), /测试服务器|授权并连接|最近会话/);
    assert.deepEqual(calls, ["/api/admin/devices", "/api/admin/devices"]);
});

test("停用、未配置凭证或未信任指纹时说明原因，禁止连接", async (t) => {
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
        assert.doesNotMatch(
            html,
            /授权并连接|撤销授权|最近会话|class="console"/,
        );
        state.password.value = "test";
        state.confirmed.value = second.host;
        await state.connect();
    }
    assert.deepEqual(calls, Array(3).fill("/api/admin/devices"));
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
    const allowed = await render();
    assert.match(allowed, /测试二/);
    assert.match(allowed, /本人工作台密码/);
    assert.doesNotMatch(allowed, /授权本次生产操作|最近会话/);
    devices.pop();
    await state.checkAccess();
    const html = await render();
    assert.match(html, /设备授权或连接信息已变化/);
    assert.doesNotMatch(html, /测试服务器|授权并连接|最近会话/);
    assert.deepEqual(calls, Array(2).fill("/api/account/device-space"));
});
