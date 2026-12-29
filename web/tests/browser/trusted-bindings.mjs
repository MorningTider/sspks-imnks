import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import { fileURLToPath } from "node:url";
import vue from "@vitejs/plugin-vue";
import { build } from "vite";

const require = createRequire(import.meta.url);
const { chromium } = require(
    process.env.PLAYWRIGHT_DIR
        ? resolve(process.env.PLAYWRIGHT_DIR)
        : "playwright",
);
const root = fileURLToPath(new URL("../../", import.meta.url));
const entry = resolve(root, "tests/browser/test-bindings.js");
const [{ output }] = await build({
    root,
    configFile: false,
    plugins: [
        vue(),
        {
            name: "bindings-page",
            enforce: "pre",
            resolveId(id) {
                if (id === entry) return entry;
            },
            load(id) {
                if (id === entry)
                    return [
                        'import Page from "/src/pages/AdminAutoAcceptancePage.vue";',
                        'import Confirm from "/src/components/AdminConfirmDialog.vue";',
                        'import Menu from "/src/components/PlatformSelectMenu.vue";',
                        "export default {Page,Confirm,Menu};",
                    ].join("\n");
            },
        },
    ],
    logLevel: "error",
    build: {
        write: false,
        lib: { entry, name: "BindingsPage", formats: ["iife"] },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" } },
        },
    },
});

// 只挂载工作台真实组件与本地合成响应，测试没有项目时的完整页面流程。
async function exercise(page, touch) {
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.setDefaultTimeout(4000);
    await page.setContent(`<!doctype html>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <div id="app"><div class="admin-shell" style="display:block">
        <main><page></page></main></div><confirm></confirm><popup-menu></popup-menu></div>`);
    await page.addStyleTag({ path: resolve(root, "src/style.css") });
    await page.addStyleTag({
        content: output.find((f) => f.fileName.endsWith(".css")).source,
    });
    await page.addScriptTag({
        path: require.resolve("vue/dist/vue.global.prod.js"),
    });
    await page.addScriptTag({
        content: output.find((f) => f.type === "chunk").code,
    });
    await page.evaluate(() => {
        const endpoint = "/api/admin/verification-bindings";
        const path = endpoint + "/web-service";
        const row = {
            packageId: "web-service",
            phase: "verify",
            rule: "web",
            source: "BASELINE",
            platform: "linux/arm64",
            protocol: "HTTP",
        };
        const fields = [
            {
                path: "port",
                label: "服务端口",
                group: "HTTP 请求",
                type: "integer",
                minimum: 1,
                maximum: 65535,
            },
            {
                path: "health",
                label: "健康检查",
                group: "HTTP 请求",
                type: "string",
            },
        ];
        const records = [{ port: 8443, health: "/check" }];
        let activeRevision = 1;
        window.attempts = [];
        window.fetch = async (url, options = {}) => {
            const ok = (data) => Response.json({ data });
            if (url === "/api/public/csrf")
                return ok({ headerName: "X-Test", token: "csrf" });
            if (
                url === "/api/admin/upstream/projects" ||
                url === "/api/admin/verification-templates"
            )
                return ok([]);
            if (url === endpoint)
                return ok([
                    { ...row, activeRevision, latestRevision: records.length },
                    { ...row, packageId: "ops", source: "OPERATOR" },
                ]);
            if (!url.startsWith(path)) throw new Error("unexpected path");
            if (options.method === "PUT") {
                window.attempts.push("put");
                records.push(JSON.parse(options.body).values);
            }
            if (url.endsWith("/approve")) {
                window.attempts.push("approve");
                activeRevision = records.length;
            }
            if (url.endsWith("/restore")) {
                window.attempts.push("restore");
                records.push(records[0]);
            }
            const history = records
                .map((_, i) => ({
                    revision: i + 1,
                    author: "author",
                    createdAt: 1798560400000,
                    approvedBy: i < activeRevision ? "reviewer" : null,
                    approvedAt: i < activeRevision ? 1798560500000 : null,
                    restoredFrom: i === 2 ? 1 : null,
                }))
                .reverse();
            return ok({
                packageId: row.packageId,
                activeRevision,
                latestRevision: records.length,
                fields,
                history,
                values: url.includes("?revision=1")
                    ? records[0]
                    : records.at(-1),
            });
        };
        Vue.createApp({
            components: { ...BindingsPage, PopupMenu: BindingsPage.Menu },
        }).mount("#app");
    });
    const click = (el) => (touch ? el.tap() : el.click());
    const button = (name) => page.getByRole("button", { name, exact: true });
    await click(button("受信绑定"));
    await click(button("管理模板 web-service"));
    assert.equal(
        await page.getByRole("button", { name: "管理模板 ops" }).count(),
        0,
    );
    const port = page.getByRole("spinbutton", { name: /服务端口/ });
    await port.fill("9001");
    await click(button("验收模板"));
    await click(button("受信绑定 · 未保存"));
    assert.equal(await port.inputValue(), "9001");
    await click(button("刷新列表"));
    await click(button("取消"));
    assert.equal(await port.inputValue(), "9001");
    await click(button("保存待审批修订"));
    await click(button("审批并启用"));
    await click(button("批准并启用"));
    await page.getByText("修订 2 已审批生效。").waitFor();
    const picker = page.getByRole("combobox", { name: /查看修订/ });
    await click(picker);
    if (touch)
        await click(
            page
                .locator("#platform-select-menu")
                .getByRole("option", { name: /修订 1/ }),
        );
    else {
        await picker.press("End");
        await picker.press("Enter");
    }
    await click(button("回滚为新草稿"));
    await click(button("创建回滚草稿"));
    await page.getByText("已创建回滚草稿，审批通过后生效。").waitFor();
    assert.equal(await port.inputValue(), "8443");
    assert.equal(await picker.inputValue(), "3");
    assert.deepEqual(await page.evaluate(() => window.attempts), [
        "put",
        "approve",
        "restore",
    ]);
    assert.ok(
        await page.evaluate(
            () => document.documentElement.scrollWidth <= innerWidth,
        ),
    );
    assert.deepEqual(errors, []);
}
const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 360]) {
        const touch = width === 360;
        const page = await browser.newPage({
            viewport: { width, height: 720 },
            hasTouch: touch,
            isMobile: touch,
        });
        await exercise(page, touch);
        await page.close();
        console.log("受信模板交互通过 · " + width + "px");
    }
} finally {
    await browser.close();
}
