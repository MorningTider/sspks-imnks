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
const entry = resolve(root, "tests/browser/test-build-environment.js");
const [{ output }] = await build({
    root,
    configFile: false,
    plugins: [
        vue(),
        {
            name: "environment-page",
            enforce: "pre",
            resolveId(id) {
                if (id === entry) return entry;
            },
            load(id) {
                if (id === entry)
                    return [
                        'import Page from "/src/pages/AdminBuildEnvironmentsPage.vue";',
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
        lib: { entry, name: "EnvironmentsPage", formats: ["iife"] },
        rollupOptions: {
            external: ["vue"],
            output: { globals: { vue: "Vue" } },
        },
    },
});

// 只挂载工作台真实组件与本地合成响应，检查镜像聚合、受保护的回收和项目授权。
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
        const toolchains = "/api/admin/toolchains";
        const endpoint = "/api/admin/build-images/lifecycle";
        const policy = toolchains + "/projects/alpha/environment";
        const image = "sha256:" + "a".repeat(64);
        const actualImageId = "sha256:" + "b".repeat(64);
        const projectName = "长项目名" + "release".repeat(12);
        const lock = {
            projectId: "alpha",
            projectName,
            revisionId: "rev",
            position: 0,
            name: "准备工具",
            template: "script",
            image,
            lock: "linux/amd64;bash=5.2;python=3.12",
            status: "CURRENT",
        };
        window.attempts = [];
        let queued = false;
        window.fetch = async (url, options = {}) => {
            const ok = (data) => Response.json({ data });
            if (url === "/api/public/csrf")
                return ok({ headerName: "X-Test", token: "csrf" });
            if (url === toolchains)
                return ok({
                    templates: [],
                    automaticTemplates: [],
                    registries: [],
                    locks: [
                        lock,
                        {
                            ...lock,
                            status: "WORKFLOW_DELETED",
                            position: 1,
                            name: "历史构建",
                        },
                    ],
                });
            if (url === toolchains + "/mirrors")
                return ok({ selected: "@official", mirrors: {}, managed: [] });
            if (url === toolchains + "/cache")
                return ok({
                    entries: 0,
                    fresh: 0,
                    stale: 0,
                    route: "direct",
                    offlineHours: 2,
                    ttlMinutes: 10,
                });
            if (url === "/api/admin/build-images") {
                const ready = {
                    id: "1",
                    image:
                        "registry.example.com/team/node@sha256:" +
                        "3".repeat(64),
                    actualImageId,
                    targetPlatform: "linux/amd64",
                    state: "SUCCEEDED",
                };
                return ok({
                    registries: ["registry.example.com"],
                    images: [ready, { ...ready, id: "2", state: "FAILED" }],
                });
            }
            if (url === endpoint)
                return ok({
                    retentionDays: 7,
                    pools: [
                        {
                            pool: "pool",
                            hostId: "huge-host".repeat(8),
                            status: "READY",
                            containers: 1,
                            cacheBytes: 0,
                            sampledAt: Date.now(),
                        },
                    ],
                    projects: [
                        {
                            projectId: "alpha",
                            projectName,
                            images: [image],
                            observedImages: [actualImageId],
                            tasks: 4,
                            activeTasks: 1,
                            locks: 2,
                            currentLocks: 1,
                            containers: 1,
                            runningContainers: 1,
                            residualContainers: 0,
                            containerDetails: [
                                {
                                    id: "c".repeat(64),
                                    imageId: image,
                                    taskId: "task-" + "8".repeat(30),
                                    state: "running",
                                    role: "builder",
                                },
                            ],
                            cacheHits: 6,
                            cacheMisses: 2,
                            imageBytes: 1024 ** 3,
                            backupBytes: null,
                        },
                    ],
                    images: [
                        {
                            image: actualImageId,
                            actualImageId,
                            projects: 0,
                            locks: 0,
                            currentLocks: 0,
                            activeTasks: 0,
                            preparedAt: 1700000000000,
                            protectedBy: [],
                            eligible: !queued,
                            bytes: 1024 ** 3,
                            backupBytes: 0,
                            state: queued ? "QUEUED" : null,
                        },
                    ],
                });
            if (url === endpoint + "/reclaim" && options.method === "POST") {
                window.attempts.push("reclaim");
                queued = true;
                return ok({ state: "QUEUED", message: "已交给 Worker 复核。" });
            }
            if (url.startsWith("/api/admin/builds/history?"))
                return ok({
                    projects: [{ id: "alpha", name: projectName }],
                    items: [],
                    total: 0,
                    page: 1,
                    pageSize: 20,
                });
            if (url === policy) {
                if (options.method === "PUT") {
                    window.attempts.push("authorize");
                    window.authorized = JSON.parse(options.body);
                    return ok({ ...JSON.parse(options.body), revision: 1 });
                }
                return ok({
                    revision: 0,
                    enabled: false,
                    baseImage: image,
                    candidates: [],
                    generate: false,
                });
            }
            throw new Error("unexpected request: " + url);
        };
        Vue.createApp({
            components: {
                ...EnvironmentsPage,
                PopupMenu: EnvironmentsPage.Menu,
            },
        }).mount("#app");
    });
    const click = (el) => (touch ? el.tap() : el.click());
    const button = (name) => page.getByRole("button", { name, exact: true });
    const fits = async () =>
        assert.deepEqual(
            await page.evaluate(() =>
                [
                    document.documentElement,
                    ...document.querySelectorAll(
                        ".recent,.schedule-table,details[open],dialog",
                    ),
                ]
                    .filter((elem) => elem.scrollWidth > elem.clientWidth + 1)
                    .map((elem) => [
                        elem.tagName,
                        elem.className,
                        elem.clientWidth,
                        elem.scrollWidth,
                    ]),
            ),
            [],
        );
    await click(
        page.locator("summary").filter({ hasText: "流水线版本锁定记录" }),
    );
    await fits();
    const status = page.getByRole("combobox", { name: "版本锁状态" });
    await click(status);
    if (touch)
        await click(
            page
                .locator("#platform-select-menu")
                .getByRole("option", { name: "流水线已删除" }),
        );
    else {
        await status.press("End");
        await status.press("Enter");
    }
    assert.equal(await status.inputValue(), "WORKFLOW_DELETED");
    assert.equal(await page.getByText("准备工具", { exact: true }).count(), 0);
    await click(button("Docker 资源"));
    await click(page.locator("summary").filter({ hasText: "引用 1" }));
    await fits();
    await click(page.getByRole("button", { name: /查看长项目名.*的容器明细/ }));
    const dialog = page.getByRole("dialog");
    await dialog.getByText(/BuildKit 后台/).waitFor();
    await dialog.getByText("c".repeat(64)).waitFor();
    await fits();
    if (touch) await click(dialog.getByRole("button", { name: "关闭" }));
    else await page.keyboard.press("Escape");
    await dialog.waitFor({ state: "hidden" });
    await click(button("回收镜像"));
    await fits();
    await click(button("取消"));
    assert.deepEqual(await page.evaluate(() => window.attempts), []);
    await click(button("回收镜像"));
    await click(button("提交回收"));
    await page.getByText("排队中", { exact: true }).waitFor();
    await click(page.getByRole("button", { name: /查看长项目名.*的构建任务/ }));
    await click(page.locator("summary").filter({ hasText: "项目环境适配" }));
    await click(page.getByRole("checkbox", { name: /允许此项目/ }));
    const candidate = page.getByRole("textbox", { name: /候选镜像 ID/ });
    await candidate.fill("sha256:" + "f".repeat(64));
    await click(button("刷新"));
    assert.equal(await candidate.inputValue(), "sha256:" + "f".repeat(64));
    await click(button("查看预热镜像"));
    await click(button("加入候选"));
    await page.getByText("已添加", { exact: true }).waitFor();
    await fits();
    const source = page.getByRole("textbox", { name: /候选 2 的镜像来源/ });
    assert.equal(
        await source.inputValue(),
        "registry.example.com/team/node@sha256:" + "3".repeat(64),
    );
    await click(button("添加要求"));
    await page.getByRole("textbox", { name: "工具或系统库 1" }).fill("node");
    await page.getByRole("textbox", { name: "版本范围 1" }).fill(">=28");
    await click(button("添加要求"));
    await page
        .getByRole("textbox", { name: "工具或系统库 2" })
        .fill("lib:openssl");
    await click(page.getByRole("checkbox", { name: /仅当项目提高版本要求/ }));
    await fits();
    await click(button("保存授权"));
    await click(
        page.getByRole("dialog").getByRole("button", { name: "保存授权" }),
    );
    await page.getByText("已保存环境授权。").waitFor();
    assert.deepEqual(await page.evaluate(() => window.authorized.catalog), {
        sources: {
            ["sha256:" + "b".repeat(64)]:
                "registry.example.com/team/node@sha256:" + "3".repeat(64),
        },
        requirements: { node: ">=28", "lib:openssl": "*" },
        allowUpgrade: true,
    });
    assert.deepEqual(await page.evaluate(() => window.attempts), [
        "reclaim",
        "authorize",
    ]);
    assert.deepEqual(errors, []);
}
const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH,
});
try {
    for (const width of [1280, 900, 360]) {
        const touch = width === 360;
        const page = await browser.newPage({
            viewport: { width, height: 720 },
            offline: true,
            hasTouch: touch,
            isMobile: touch,
        });
        await exercise(page, touch);
        await page.close();
        console.log("构建环境交互通过 · " + width + "px");
    }
} finally {
    await browser.close();
}
