import assert from "node:assert/strict";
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
const { output } = await build({
    root: fileURLToPath(new URL("../../", import.meta.url)),
    logLevel: "error",
    build: { write: false },
});
const files = new Map(output.map((item) => ["/" + item.fileName, item]));
const settings = "/api/admin/platform/settings";
const dependencySources = settings + "/dependency-sources";
const fixture = new Map([
    [
        settings,
        {
            storageDirectory: "/example",
            maxFileBytes: 1024,
            maxRequestBytes: 4096,
            archiveRecoveryDays: 7,
        },
    ],
    [
        dependencySources,
        {
            revision: 3,
            catalog: "a".repeat(64),
            groups: [],
            proxies: [],
            repositories: [],
            ecosystems: [
                {
                    id: "npm",
                    label: "Node.js",
                    origin: "registry.npmjs.org",
                    prefix: "",
                },
            ],
            requiresReview: false,
        },
    ],
    [
        "/api/admin/build-dependencies",
        {
            enabled: false,
            maxUploadBytes: 0,
            archives: [],
            mirrors: [],
            proxyEnabled: false,
        },
    ],
    [
        "/api/admin/packages/page",
        { items: [], total: 0, page: 1, pageSize: 20 },
    ],
    ["/api/account/project-space", []],
]);

async function verify(browser, width) {
    const mobile = width < 760;
    const context = await browser.newContext({
        viewport: { width, height: 795 },
        hasTouch: mobile,
        isMobile: mobile,
    });
    const page = await context.newPage();
    page.setDefaultTimeout(5000);
    let administrator = true;
    const unexpected = [];
    const calls = [];
    page.on("pageerror", (error) => unexpected.push(error.message));
    await page.route("**/*", (route) => {
        const path = new URL(route.request().url()).pathname;
        const asset = files.get(path === "/" ? "/index.html" : path);
        if (asset)
            return route.fulfill({
                contentType:
                    asset.type === "chunk"
                        ? "text/javascript"
                        : path.endsWith(".css")
                          ? "text/css"
                          : "text/html; charset=utf-8",
                body: asset.type === "chunk" ? asset.code : asset.source,
            });
        if (path === "/favicon.ico") return route.fulfill({ status: 204 });
        calls.push(path);
        if (path === "/api/account/me")
            return route.fulfill({
                json: { data: { username: "tester", administrator } },
            });
        if (fixture.has(path) && route.request().method() === "GET") {
            return route.fulfill({ json: { data: fixture.get(path) } });
        }
        unexpected.push(path);
        return route.fulfill({ status: 404 });
    });
    const visit = (section) =>
        page.goto("https://workspace.invalid/?section=" + section + "#admin");
    const button = (name, root = page) =>
        root.getByRole("button", { name, exact: true });
    const heading = (name) =>
        page.getByRole("heading", { name, level: 1, exact: true }).waitFor();
    const nav = page.getByRole("navigation", { name: "管理功能" });
    const search = page.getByRole("searchbox", { name: "搜索菜单" });
    const click = (item) => (mobile ? item.tap() : item.click());
    async function menu() {
        if (mobile) await click(button("展开菜单"));
        await nav.waitFor();
    }
    const capture = async (name) => {
        assert.ok(
            await page.evaluate(
                () => document.documentElement.scrollWidth <= innerWidth,
            ),
        );
        if (process.env.SCREENSHOT_DIR)
            await page.screenshot({
                path: resolve(
                    process.env.SCREENSHOT_DIR,
                    name + "-" + width + ".png",
                ),
            });
    };
    try {
        await visit("dependencySources");
        await heading("依赖源");
        await button("添加出口").waitFor();
        assert.deepEqual(calls, ["/api/account/me", dependencySources]);
        assert.equal(
            await page.locator(".admin-breadcrumb").innerText(),
            "网络与下载",
        );
        assert.equal(await nav.isVisible(), !mobile);
        await capture("nav");
        await menu();
        assert.equal(
            await nav.locator('[aria-current="page"]').innerText(),
            "依赖源",
        );
        assert.equal(
            await button("网络与下载", nav).getAttribute("aria-expanded"),
            "true",
        );
        await capture("nav-expanded");
        await search.fill("预热");
        await button("镜像缓存", nav).waitFor();
        await search.fill("没有这个菜单");
        await nav.getByRole("status").waitFor();
        await search.press("Escape");
        assert.equal(await search.inputValue(), "");
        if (mobile) await click(button("收起菜单"));

        // 同组面板间暂存草稿，离开时可取消，也可明确放弃。
        await click(button("添加出口"));
        await menu();
        await click(button("构建资源", nav));
        await click(button("依赖归档", nav));
        await heading("依赖归档");
        await menu();
        await search.fill("NuGet 代理");
        await search.press("Enter");
        await heading("依赖源");
        await page.getByText("有未保存的修改。", { exact: false }).waitFor();
        await menu();
        const dialog = page.getByRole("dialog");
        await search.fill("部署信息");
        await search.press("Enter");
        await click(button("取消", dialog));
        await heading("依赖源");
        await search.press("Enter");
        await click(button("放弃修改并离开", dialog));
        await heading("部署信息");
        assert.equal(await nav.isVisible(), !mobile);
        await click(button("依赖源", page.locator("main")));
        await heading("依赖源");
        await button("添加出口").waitFor();
        assert.equal(
            await page.getByText("有未保存的修改。", { exact: false }).count(),
            0,
        );

        await visit("__proto__");
        await heading("安装包列表");
        administrator = false;
        calls.length = 0;
        await visit("dependencySources");
        await heading("项目空间");
        assert.equal(await nav.count(), 0);
        assert.equal(await search.count(), 0);
        assert.ok(!calls.includes(dependencySources));
        assert.deepEqual(unexpected, []);
        console.log("工作台导航通过 · " + width + "px");
    } catch (error) {
        console.error({ width, calls, unexpected });
        throw error;
    } finally {
        await context.close();
    }
}

const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 900, 360]) await verify(browser, width);
} finally {
    await browser.close();
}
