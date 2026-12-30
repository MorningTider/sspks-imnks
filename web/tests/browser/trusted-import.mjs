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
const entry = resolve(root, "tests/browser/test-trusted-import.js");
const [{ output }] = await build({
    root,
    configFile: false,
    plugins: [
        vue(),
        {
            name: "trusted-import-page",
            enforce: "pre",
            resolveId(id) {
                if (id === entry) return entry;
            },
            load(id) {
                if (id === entry)
                    return [
                        'import Page from "/src/components/PackageVersionDialog.vue";',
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
        lib: { entry, name: "ImportPage", formats: ["iife"] },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" } },
        },
    },
});

// 仅挂载真实版本详情弹窗和合成响应，不连接平台或设备。
async function exercise(page, touch) {
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.setDefaultTimeout(4000);
    await page.setContent(`<!doctype html>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <div id="app"><div class="admin-shell" style="display:block">
        <main><page :artifact="artifact"></page></main></div><confirm></confirm><popup-menu></popup-menu></div>`);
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
        const endpoint = "/api/admin/packages/manual/trusted-import";
        const artifact = {
            id: "manual",
            package_id: "example",
            display_name: "测试",
            version: "1.2.3",
            arch: "x86_64",
            sha256: "ac".repeat(32),
            sources: ["MANUAL"],
            state: "DRAFT",
            size_bytes: 3000,
        };
        const target = {
            model: "example-model",
            arch: "r1000",
            firmware: "7.2-60000",
        };
        const review = {
            id: "check1",
            actor: "tester",
            createdAt: 1800000000000,
            scope: "REPLAY",
            checks: [{ id: "deps", status: "PASSED", detail: "依赖满足" }],
        };
        let current = null;
        window.attempts = [];
        window.fetch = async (url, options = {}) => {
            const ok = (data) => Response.json({ data });
            if (url === "/api/public/csrf")
                return ok({ headerName: "X-Test", token: "csrf" });
            if (url.startsWith("/api/admin/packages/versions?"))
                return ok([
                    artifact,
                    {
                        ...artifact,
                        id: "historic",
                        version: "1.1.0",
                        sources: ["UNKNOWN"],
                    },
                    {
                        ...artifact,
                        id: "older",
                        version: "1.0.0",
                        sources: ["UNKNOWN"],
                        legacy_evidence: { manualUpload: true, taskId: null },
                    },
                    {
                        ...artifact,
                        id: "linked",
                        version: "0.8.0",
                        sources: ["UNKNOWN"],
                        legacy_evidence: {
                            manualUpload: true,
                            taskId: "task1",
                        },
                    },
                ]);
            if (!url.startsWith(endpoint) && !options.method) return ok([]);
            const input = options.body ? JSON.parse(options.body) : null;
            window.attempts.push([url.slice(endpoint.length), input]);
            if (url === endpoint + "/verify")
                current = { ...review, ...input, status: "RUNNING" };
            if (url === endpoint && current?.status === "RUNNING")
                current.status = "VERIFIED";
            if (url === endpoint + "/approve") current.status = "APPROVED";
            if (url === endpoint + "/revoke") current.status = "REVOKED";
            return ok({
                enabled: true,
                eligible: true,
                current,
                history: [],
                targets: [target],
            });
        };
        Vue.createApp({
            components: { ...ImportPage, PopupMenu: ImportPage.Menu },
            data: () => ({ artifact }),
        }).mount("#app");
    });
    const click = (el) => (touch ? el.tap() : el.click());
    const button = (name) => page.getByRole("button", { name, exact: true });
    const trust = page.locator("details.trusted-import");
    const fits = async () => {
        assert.ok(
            await trust.evaluate((el) => el.scrollWidth <= el.clientWidth + 1),
        );
    };
    await trust.waitFor();
    assert.deepEqual(await page.evaluate(() => window.attempts), []);
    await click(trust.locator("summary"));
    await fits();
    const digest = page.getByLabel("独立取得的 SHA-256");
    assert.equal(await digest.inputValue(), "");
    await page
        .getByLabel("可信来源（HTTPS）")
        .fill("https://example.org/checksums");
    await digest.fill("ac".repeat(32));
    assert.ok(await button("提交隔离核验").isDisabled());
    const picker = page.getByRole("combobox", { name: /核验目标/ });
    await click(picker);
    if (touch)
        await click(
            page
                .locator("#platform-select-menu")
                .getByRole("option", { name: /example-model/ }),
        );
    else {
        await picker.press("End");
        await picker.press("Enter");
    }
    await click(button("提交隔离核验"));
    await click(button("取消"));
    await click(button("提交隔离核验"));
    await click(button("确认核验"));
    await trust.getByText("核验中", { exact: true }).waitFor();
    await click(trust.getByRole("button", { name: "刷新状态", exact: true }));
    await click(button("批准可信导入"));
    await click(button("确认批准"));
    await trust.getByText("已授权", { exact: true }).waitFor();
    await fits();
    await click(button("撤销授权"));
    await click(button("确认撤销"));
    await trust.getByText("已撤销", { exact: true }).waitFor();
    assert.equal(await digest.inputValue(), "");
    await fits();
    await click(page.getByRole("button", { name: /1\.1\.0/ }));
    await trust.waitFor({ state: "detached" });
    await click(page.getByRole("button", { name: /1\.0\.0/ }));
    await trust.waitFor();
    assert.equal(await trust.evaluate((el) => el.open), false);
    await click(page.getByRole("button", { name: /0\.8\.0/ }));
    await trust.waitFor({ state: "detached" });
    const attempts = await page.evaluate(() => window.attempts);
    assert.deepEqual(
        attempts.map((a) => a[0]),
        ["", "/verify", "", "/approve", "/revoke"],
    );
    assert.equal(attempts[1][1].model, "example-model");
    for (const [, input] of attempts)
        if (input) assert.equal(input.confirmed, true);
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
        console.log("可信导入交互通过 · " + width + "px");
    }
} finally {
    await browser.close();
}
