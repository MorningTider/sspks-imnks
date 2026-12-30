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

test("终端粘贴保留单行内容，预览所有换行形式和制表符，去掉尾部换行", async () => {
    const { planTerminalPaste } = await server.ssrLoadModule(
        "/src/utils/terminalPaste.ts",
    );
    assert.deepEqual(planTerminalPaste("  echo 中文  "), {
        text: "  echo 中文  ",
        confirm: false,
        trimmed: false,
    });
    for (const nl of ["\r", "\n", "\r\n"]) {
        assert.deepEqual(planTerminalPaste("pwd" + nl), {
            text: "pwd",
            confirm: true,
            trimmed: true,
        });
        assert.deepEqual(planTerminalPaste("pwd" + nl + nl + "ls" + nl + nl), {
            text: "pwd\n\nls",
            confirm: true,
            trimmed: true,
        });
        assert.ok(planTerminalPaste(nl).error);
    }
    assert.ok(planTerminalPaste("a\tb").confirm);
});

test("终端拒绝含不可见控制指令或超出队列长度的粘贴，提示不回显内容", async () => {
    const { planTerminalPaste, terminalInputLimit } =
        await server.ssrLoadModule("/src/utils/terminalPaste.ts");
    for (const extra of [
        "\0",
        "\x1b[201~",
        "\x03",
        "\x04",
        "\x7f",
        "\x9b",
        "\u202e",
        "\u2067",
        "x".repeat(terminalInputLimit),
    ]) {
        const result = planTerminalPaste("fixture" + extra);
        assert.ok(result.error);
        assert.doesNotMatch(JSON.stringify(result), /fixture/);
    }
});

test("终端地址只携带设备 ID，过期或错误地址不能切换到其他设备", async () => {
    const { terminalHref, readTerminalId } = await server.ssrLoadModule(
        "/src/utils/terminalRoute.ts",
    );
    const url = new URL(
        terminalHref(second.id),
        "https://work.invalid/?run=abc#admin",
    );
    assert.equal(url.href, "https://work.invalid/#admin/terminal/b%2B2");
    assert.equal(readTerminalId(url.hash), second.id);
    for (const hash of [
        "#admin",
        "#admin/terminal/",
        "#admin/terminal/%",
        "#admin/terminal/%2F",
        "#admin/terminal/..",
        "#admin/terminal/b%2B2?x=abc",
    ]) {
        assert.equal(readTerminalId(hash), "");
    }
});

test("独立终端页等待工作台登录，使用登录后的真实角色和目标设备", async (t) => {
    globalThis.window = { location: { search: "" } };
    t.after(() => {
        delete globalThis.window;
    });
    for (const administrator of [true, false]) {
        const { state, render } = await mount("AdminPage", {
            terminalDeviceId: first.id,
        });
        state.sessionChecked.value = true;
        assert.match(await render(), /登录工作台/);
        state.user.value = { administrator };
        const terminalPage = await render();
        assert.match(terminalPage, /登录命令行/);
        assert.doesNotMatch(terminalPage, /<aside|服务器列表<|<dialog|已连接/);
    }
});

test("服务器列表不展示命令行入口，详情只能打开当前设备的终端", async (t) => {
    globalThis.location = new URL("https://platform.invalid");
    t.after(() => {
        delete globalThis.location;
    });
    const { state, render } = await mount("AdminDevicesPage");
    state.devices.value = [first, second];
    const list = await render();
    assert.match(list, /添加服务器/);
    assert.match(list, /测试服务器/);
    assert.match(list, /生产服务器/);
    assert.doesNotMatch(list, /命令行|返回服务器列表/);
    assert.doesNotMatch(list, /#admin\/terminal/);
    state.selectedId.value = first.id;
    const detail = await render();
    assert.match(detail, /打开 测试服务器 的命令行/);
    assert.match(detail, /返回服务器列表/);
    assert.doesNotMatch(detail, /打开 生产服务器 的命令行/);
    assert.match(detail, /href="\.\/#admin\/terminal\/a"/);
    assert.match(detail, /target="_blank" rel="noopener noreferrer"/);
    state.busy.value = "读取设备";
    assert.doesNotMatch(await render(), /#admin\/terminal/);
});

test("主动退出只关闭一次 SSH，清空敏感信息并关闭独立标签页", async (t) => {
    const calls = api(t, [first, second]);
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
    });
    await state.reload();
    const html = await render();
    assert.match(html, /生产服务器/);
    assert.match(html, /输入 production.invalid 授权本次生产操作/);
    assert.doesNotMatch(html, /<dialog/);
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
    assert.match(connected, /断开连接/);
    assert.match(connected, /右键.*pwd.*查看当前目录.*exit.*退出/);
    for (const title of [
        "复制",
        "粘贴",
        "查找",
        "清屏",
        "回到底部",
        "增大字号",
        "更多操作",
        "中断 Ctrl\\+C",
    ]) {
        assert.match(connected, new RegExp('aria-label="' + title + '"'));
    }
    assert.doesNotMatch(connected, /授权并连接|最近会话|当前工作台管理员密码/);
    const close = t.mock.fn();
    globalThis.window = { close, closed: true };
    t.after(() => {
        delete globalThis.window;
    });
    const exiting = state.endConnection();
    assert.doesNotMatch(await render(), /登录命令行|授权并连接|生产服务器/);
    await state.endConnection();
    await exiting;
    state.leavePage();
    assert.equal(close.mock.callCount(), 1);
    assert.deepEqual(calls, ["/api/admin/devices", terminal + "close"]);
    assert.equal(state.sessionId.value, "");
    assert.equal(state.password.value, "");
    assert.equal(state.confirmed.value, "");
    assert.doesNotMatch(
        await render(),
        /class="console"|登录命令行|授权并连接|type="password"/,
    );
});

test("关闭请求失败时明确提示未能确认，保留退出选项且不再展示授权表单", async (t) => {
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
    });
    t.mock.method(globalThis, "fetch", async (path) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "fixture" },
            });
        assert.equal(path, terminal + "close");
        return Response.json({ msg: "设备服务不可用" }, { status: 503 });
    });
    state.selected.value = second;
    state.sessionId.value = "session";
    await state.endConnection();
    const html = await render();
    assert.match(html, /无法确认.*设备服务不可用/);
    assert.match(html, /关闭标签页/);
    assert.doesNotMatch(
        html,
        /登录命令行|授权并连接|生产服务器|type="password"/,
    );
    assert.equal(state.sessionId.value, "");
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

test("等待登录时离开终端页，新建立的远端会话立即关闭", async (t) => {
    const result = Promise.withResolvers();
    const calls = api(t, [second], () => result.promise);
    const { state, render } = await mount("AdminTerminalPage", {
        initialDeviceId: second.id,
    });
    await state.reload();
    state.password.value = "test";
    state.confirmed.value = second.host;
    const opening = state.connect();
    await setImmediate();
    assert.equal(state.password.value, "");
    assert.match(await render(), /正在连接 SSH/);
    state.leavePage();
    result.resolve(Response.json({ data: { id: "late", host: second.host } }));
    await opening;
    assert.deepEqual(calls, [
        "/api/admin/devices",
        terminal + "open",
        terminal + "close",
    ]);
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

test("离开终端页使用已准备的受保护请求，不必等待第二次验证令牌请求", async (t) => {
    const client = await server.ssrLoadModule("/src/api/deviceTerminal.ts");
    const sent = [];
    t.mock.method(globalThis, "fetch", async (path, options) => {
        sent.push({ path, options });
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "fixture" },
            });
        return Response.json({ data: null });
    });
    const close = await client.prepareTerminalClose(
        second.id,
        "isolated",
        "member",
    );
    assert.equal(sent.length, 1);
    const pending = close();
    assert.equal(sent.length, 2);
    assert.equal(
        sent[1].path,
        "/api/account/device-space/b%2B2/terminal/close",
    );
    assert.equal(sent[1].options.keepalive, true);
    assert.equal(sent[1].options.headers.get("X-CSRF"), "fixture");
    assert.deepEqual(JSON.parse(sent[1].options.body), { id: "isolated" });
    await pending;
});
