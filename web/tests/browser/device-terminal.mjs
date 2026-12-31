import assert from "node:assert/strict";
import { once } from "node:events";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { build } from "vite";

const require = createRequire(import.meta.url);
const { chromium } = require(
    process.env.PLAYWRIGHT_DIR
        ? resolve(process.env.PLAYWRIGHT_DIR)
        : "playwright",
);
const root = fileURLToPath(new URL("../../", import.meta.url));
const { output } = await build({
    root,
    logLevel: "error",
    build: { write: false },
});
const files = new Map(output.map((item) => ["/" + item.fileName, item]));

async function capture(page, name) {
    const folder =
        process.env.TERMINAL_SCREENSHOTS || process.env.SCREENSHOT_DIR;
    if (folder) await page.screenshot({ path: resolve(folder, name + ".png") });
}

// 每个标签页使用独立内存剪贴板，不向浏览器申请系统剪贴板权限。
function mockClipboard() {
    if (Object.hasOwn(navigator, "clipboard")) return;
    let text = "";
    Object.defineProperty(navigator, "clipboard", {
        value: {
            async readText() {
                return text;
            },
            async writeText(value) {
                text = value;
            },
        },
    });
    const exec = document.execCommand.bind(document);
    document.execCommand = (command, ...args) =>
        /^(copy|cut|paste)$/i.test(command) ? false : exec(command, ...args);
}

async function terminalTools(ssh, click, sent) {
    const width = ssh.viewportSize().width;
    const consoleArea = ssh.locator(".console .xterm-screen");
    const menu = ssh.getByRole("menu");
    const item = (name) => menu.getByRole("menuitem", { name });
    const dialog = ssh.getByRole("dialog");
    const clipboard = (text) =>
        ssh.evaluate((value) => navigator.clipboard.writeText(value), text);
    const open = async () => {
        const box = await consoleArea.boundingBox();
        await ssh.mouse.click(box.x + box.width - 6, box.y + box.height - 6, {
            button: "right",
        });
        await menu.waitFor();
    };
    const choose = async (name) => {
        await open();
        await click(item(name));
        await menu.waitFor({ state: "hidden" });
    };
    const fits = (el) =>
        el.evaluate((node) => {
            const { left, top, right, bottom } = node.getBoundingClientRect();
            return (
                left >= 0 &&
                top >= 0 &&
                right <= innerWidth &&
                bottom <= innerHeight &&
                document.documentElement.scrollWidth <= innerWidth
            );
        });
    // 等到下一次无输入的轮询再核对，确保菜单和搜索按键没有送入远端。
    const expectInput = async (expected) => {
        await ssh.waitForRequest(
            (r) =>
                r.url().endsWith("/terminal/exchange") &&
                r.postDataJSON().input === "",
        );
        assert.equal(sent.join(""), expected);
    };

    await open();
    assert.equal(await fits(menu), true);
    assert.equal(await item(/^复制/).isDisabled(), true);
    await capture(ssh, "terminal-context-" + width);
    await ssh.keyboard.press("Escape");
    await menu.waitFor({ state: "hidden" });
    const tool = (name) => ssh.getByRole("button", { name, exact: true });
    async function font(name) {
        if (width < 600) {
            await click(tool("更多操作"));
            assert.equal(await fits(menu), true);
            await click(item(new RegExp("^" + name)));
        } else await click(tool(name));
    }
    const rowHeight = () =>
        ssh
            .locator(".xterm-rows > div")
            .first()
            .evaluate((el) => el.getBoundingClientRect().height);
    const baseHeight = await rowHeight();
    await font("增大字号");
    assert.ok((await rowHeight()) > baseHeight);
    await font("恢复默认字号");
    assert.equal(await rowHeight(), baseHeight);
    await choose(/^全选/);
    await open();
    assert.equal(await item(/^复制/).isEnabled(), true);
    await capture(ssh, "terminal-menu-" + width);
    await click(item(/^复制/));
    await menu.waitFor({ state: "hidden" });
    assert.match(
        await ssh.evaluate(() => navigator.clipboard.readText()),
        /operator@server/,
    );

    await choose(/^查找/);
    const search = ssh.getByLabel("查找终端内容", { exact: true });
    await search.fill("server");
    await search.fill("not-in-this-terminal");
    await ssh.getByText("无匹配", { exact: true }).waitFor();
    await search.fill("server");
    await ssh.getByText("无匹配", { exact: true }).waitFor({ state: "hidden" });
    await capture(ssh, "terminal-search-" + width);
    await search.press("Enter");
    await search.press("Shift+Enter");
    await click(tool("复制"));
    assert.equal(
        await ssh.evaluate(() => navigator.clipboard.readText()),
        "server",
    );
    await search.press("Escape");
    await search.waitFor({ state: "hidden" });
    await ssh.keyboard.press("Control+Shift+f");
    await search.waitFor();
    await search.press("Escape");
    await search.waitFor({ state: "hidden" });
    await expectInput("");

    await clipboard("echo\x03test");
    await choose(/^粘贴/);
    await expectInput("");
    assert.equal(await dialog.count(), 0);

    const line = "echo  中文";
    await clipboard(line);
    await choose(/^粘贴/);
    await expectInput(line);
    assert.equal(await dialog.count(), 0);

    const lines = "pwd\r\nwhoami\r\n";
    await clipboard(lines);
    await choose(/^粘贴/);
    await dialog.waitFor();
    assert.equal(await fits(dialog), true);
    await capture(ssh, "terminal-paste-" + width);
    await click(dialog.getByRole("button", { name: /取消/ }));
    await dialog.waitFor({ state: "hidden" });
    await expectInput(line);
    await clipboard("date\n");
    await click(tool("粘贴"));
    await dialog.waitFor();
    await ssh.keyboard.press("Escape");
    await dialog.waitFor({ state: "hidden" });
    await expectInput(line);

    // Ctrl+V / ⌘V 对应的原生粘贴事件也必须经过预览，不能重复交给 xterm。
    await ssh
        .locator(".console textarea.xterm-helper-textarea")
        .evaluate((input, text) => {
            const clipboardData = new DataTransfer();
            clipboardData.setData("text/plain", text);
            input.dispatchEvent(
                new ClipboardEvent("paste", {
                    bubbles: true,
                    cancelable: true,
                    clipboardData,
                }),
            );
        }, lines);
    await dialog.waitFor();
    await expectInput(line);
    await click(dialog.getByRole("button", { name: /粘贴/ }));
    await dialog.waitFor({ state: "hidden" });
    const pasted = line + "pwd\rwhoami";
    await expectInput(pasted);
    const greeting = consoleArea.getByText(/Connected/);
    await greeting.waitFor();
    await choose(/^清屏/);
    await greeting.waitFor({ state: "hidden" });
    await expectInput(pasted);
    await consoleArea.click();
    await ssh.keyboard.press("Control+c");
    await expectInput(pasted + "\x03");
}

// 页面重载时 Playwright 路由可能随旧文档销毁。由回环服务确认 keepalive 请求实际送达。
async function exercise(context, administrator, server) {
    const origin = "http://127.0.0.1:" + server.address().port;
    const device = {
        id: administrator ? "prod+2" : "lab-1",
        name: administrator ? "生产服务器" : "集成测试服务器",
        host: administrator ? "production.invalid" : "test.invalid",
        port: 22,
        username: "operator",
        status: "ONLINE",
        environment: administrator ? "PRODUCTION" : "TEST",
        enabled: true,
        credentialConfigured: true,
        fingerprint: "SHA256:example-host-identity",
    };
    const base = administrator
        ? "/api/admin/devices"
        : "/api/account/device-space";
    const target = base + "/" + encodeURIComponent(device.id);
    const errors = [];
    const sent = [];
    let pending = "";
    let closed = 0;
    let opened = 0;
    let revoked = false;
    let failNextClose = false;
    await context.addInitScript(mockClipboard);
    context.on("page", (page) =>
        page.on("pageerror", (e) => errors.push(e.message)),
    );
    context.setDefaultTimeout(6500);
    server.on("request", async (request, response) => {
        const path = new URL(request.url, origin).pathname;
        response.setHeader(
            "Content-Security-Policy",
            "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'",
        );
        response.setHeader("Cache-Control", "no-store");
        if (path === "/favicon.ico") return response.writeHead(204).end();
        const asset = files.get(path === "/" ? "/index.html" : path);
        if (asset) {
            response.setHeader(
                "Content-Type",
                asset.type === "chunk"
                    ? "text/javascript"
                    : path.endsWith(".css")
                      ? "text/css"
                      : "text/html; charset=utf-8",
            );
            return response.end(
                asset.type === "chunk" ? asset.code : asset.source,
            );
        }
        const ok = (data) => {
            response.setHeader("Content-Type", "application/json");
            response.end(JSON.stringify({ data }));
        };
        if (path === "/api/account/me")
            return ok({ administrator, username: "tester" });
        if (path === "/api/public/csrf")
            return ok({ headerName: "X-CSRF", token: "fixture" });
        if (path === "/api/admin/packages/page")
            return ok({ items: [], total: 0, page: 1, pageSize: 20 });
        if (
            path === "/api/account/project-space" ||
            path === target + "/preflight"
        )
            return ok([]);
        if (path === target + "/agent")
            return ok({ paired: false, online: false, capabilities: [] });
        if (path === base)
            return ok(
                administrator
                    ? [device]
                    : [
                          {
                              ...device,
                              deviceId: device.id,
                              terminal: !revoked,
                              view: false,
                          },
                      ],
            );
        if (path.startsWith(target + "/terminal/")) {
            assert.equal(request.method, "POST");
            assert.equal(request.headers["x-csrf"], "fixture");
            const chunks = [];
            for await (const bytes of request) chunks.push(bytes);
            const data = JSON.parse(Buffer.concat(chunks).toString());
            if (path.endsWith("/open")) {
                assert.equal(data.productionConfirmed, administrator);
                opened++;
                pending =
                    "Connected to " + device.name + "\r\noperator@server:~$ ";
                return ok({ id: "connection-" + opened, host: device.host });
            }
            assert.equal(data.id, "connection-" + opened);
            if (path.endsWith("/exchange")) {
                if (data.input) sent.push(data.input);
                const output =
                    pending + (data.input === "\x03" ? "^C" : data.input);
                pending = "";
                return ok({
                    output: Buffer.from(output).toString("base64"),
                    ended: data.input === "\x04",
                });
            }
            if (path.endsWith("/close")) {
                closed++;
                if (failNextClose) {
                    failNextClose = false;
                    response.statusCode = 503;
                    return response.end(
                        JSON.stringify({ msg: "模拟关闭失败" }),
                    );
                }
                return ok(null);
            }
        }
        errors.push("意外请求 " + path);
        return response.writeHead(404).end();
    });

    const page = await context.newPage();
    await page.goto(origin + "/?unrelated=1#admin");
    const click = (el) => (administrator ? el.click() : el.tap());
    if (!administrator)
        await click(page.getByRole("button", { name: "展开菜单" }));
    else
        await click(
            page.getByRole("button", { name: "设备与验收", exact: true }),
        );
    await click(
        page.getByRole("button", {
            name: administrator ? "群晖服务器" : "我的设备",
            exact: true,
        }),
    );
    await click(page.locator(".server-entry"));
    const entry = page.locator(".terminal-link[href]");
    await entry.waitFor();
    async function openTab() {
        const [tab] = await Promise.all([
            context.waitForEvent("page"),
            click(entry),
        ]);
        return tab;
    }
    let ssh = await openTab();
    await ssh.locator(".terminal-tab input[type=password]").waitFor();
    assert.equal(
        ssh.url(),
        origin + "/#admin/terminal/" + encodeURIComponent(device.id),
    );
    assert.equal(await ssh.evaluate(() => window.opener === null), true);
    assert.equal(await ssh.locator("aside,dialog[open]").count(), 0);
    assert.equal(opened, 0);
    const width = ssh.viewportSize().width;
    const fits = () =>
        ssh.evaluate(() => document.documentElement.scrollWidth <= innerWidth);
    assert.equal(await fits(), true);
    await ssh.getByPlaceholder("SSPKS 登录密码").dispatchEvent("contextmenu");
    assert.equal(await ssh.getByRole("menu").count(), 0);
    await capture(ssh, "login-" + width);
    const login = async () => {
        await ssh.getByPlaceholder("SSPKS 登录密码").fill("test");
        const submit = ssh.getByRole("button", { name: "授权并连接" });
        if (administrator) {
            assert.equal(await submit.isDisabled(), true);
            await ssh
                .getByPlaceholder("仅填写主机地址，不带端口")
                .fill(device.host);
        }
        await click(submit);
        await ssh
            .locator(".xterm-rows")
            .getByText(/operator@server/)
            .waitFor();
        assert.equal(await fits(), true);
        assert.equal(
            await ssh.evaluate(
                () => document.documentElement.scrollHeight <= innerHeight,
            ),
            true,
        );
    };
    await login();
    assert.equal(await ssh.title(), device.name + " · SSH 终端");
    await capture(ssh, "terminal-" + width);
    assert.equal(await page.locator(".terminal-link").count(), 1);
    assert.equal(await page.locator("dialog[open]").count(), 0);
    await page.bringToFront();
    await click(
        page.getByRole("button", { name: /返回服务器列表|返回我的设备/ }),
    );
    await page.locator(".server-entry").waitFor();
    assert.equal(closed, 0);
    await ssh.bringToFront();
    await terminalTools(ssh, click, sent);
    assert.equal(await fits(), true);
    if (administrator) {
        await ssh.setViewportSize({ width: 768, height: 550 });
        assert.equal(await fits(), true);
        await click(ssh.getByRole("button", { name: "全屏", exact: true }));
        await ssh.getByRole("button", { name: "退出全屏" }).waitFor();
        await ssh.waitForFunction(() =>
            document.activeElement?.matches(".console .xterm-helper-textarea"),
        );
        await ssh.keyboard.press("Shift+F10");
        await ssh.getByRole("menu").waitFor();
        await ssh.keyboard.press("Escape");
        await ssh.getByRole("menu").waitFor({ state: "hidden" });
        await click(ssh.getByRole("button", { name: "退出全屏" }));
    }
    const interrupted = ssh.waitForRequest(
        (r) =>
            r.url().endsWith("/terminal/exchange") &&
            r.postDataJSON().input === "\x03",
    );
    await click(ssh.getByRole("button", { name: "中断 Ctrl+C" }));
    await interrupted;
    await ssh.locator(".xterm-rows").getByText(/\^C/).first().waitFor();
    if (administrator) {
        await click(ssh.getByRole("button", { name: "全屏", exact: true }));
        await ssh.getByRole("button", { name: "退出全屏" }).waitFor();
    }
    const disconnect = () =>
        click(ssh.getByRole("button", { name: "断开连接" }));
    async function expectTabClose(action) {
        const tabClosed = ssh.waitForEvent("close");
        try {
            await action();
        } catch (error) {
            // 触屏的点击回执可能晚于标签页关闭。仍须收到本页的 close 事件。
            if (
                !ssh.isClosed() ||
                !error.message.includes(
                    "Target page, context or browser has been closed",
                )
            )
                throw error;
        }
        await tabClosed;
        assert.deepEqual(context.pages(), [page]);
    }
    await expectTabClose(disconnect);
    assert.equal(closed, 1);
    assert.equal(page.url(), origin + "/?unrelated=1#admin");
    await click(page.locator(".server-entry"));

    // 远端正常退出不再向已结束的会话发送 close。
    ssh = await openTab();
    await login();
    await expectTabClose(() => ssh.keyboard.press("Control+d"));
    assert.equal(closed, 1);
    assert.equal(opened, 2);

    // 浏览器拒绝自动关页时，回到工作台，终端授权页不留在当前历史项。
    ssh = await openTab();
    await login();
    await ssh.evaluate(() => {
        window.close = () => {};
    });
    await disconnect();
    await ssh.waitForURL(origin + "/#admin");
    await ssh.locator(".terminal-tab").waitFor({ state: "detached" });
    assert.equal(await ssh.getByPlaceholder("SSPKS 登录密码").count(), 0);
    assert.equal(closed, 2);
    await ssh.close();

    // 关闭失败保留提示，点击关闭标签页不会再向服务端发送重复的关闭请求。
    ssh = await openTab();
    await login();
    failNextClose = true;
    await disconnect();
    await ssh.getByRole("alert").filter({ hasText: "模拟关闭失败" }).waitFor();
    assert.equal(await ssh.locator("input, .console, .target").count(), 0);
    await expectTabClose(() =>
        click(ssh.getByRole("button", { name: "关闭标签页" })),
    );
    assert.equal(closed, 3);

    // 刷新仍会释放原连接并重新检查权限。
    ssh = await openTab();
    assert.equal(await ssh.getByPlaceholder("SSPKS 登录密码").inputValue(), "");
    await login();
    if (!administrator) revoked = true;
    await ssh.reload();
    if (administrator) await ssh.getByPlaceholder("SSPKS 登录密码").waitFor();
    else await ssh.getByText(/未获命令行授权/).waitFor();
    assert.equal(await ssh.locator(".console").count(), 0);
    assert.equal(opened, 5);
    assert.equal(closed, 4);
    assert.deepEqual(errors, []);
    await capture(ssh, "reloaded-" + width);
    console.log("独立终端标签页通过 · " + width + "px");
}

const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 360]) {
        const context = await browser.newContext({
            viewport: { width, height: 720 },
            isMobile: width < 600,
            hasTouch: width < 600,
        });
        const server = createServer();
        await once(server.listen(0, "127.0.0.1"), "listening");
        try {
            await exercise(context, width === 1280, server);
        } finally {
            await context.close();
            server.close();
            server.closeAllConnections();
        }
    }
} finally {
    await browser.close();
}
