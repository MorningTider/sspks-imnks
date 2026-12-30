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
        let settings = {
            revision: 1,
            environments: [],
            protectedIds: [],
            services: {},
            runtime: {},
        };
        const languages = { revision: 0, defaults: {}, rules: [], presets: [] };
        window.fetch = async (url, options = {}) => {
            const ok = (data) => Response.json({ data });
            if (url === "/api/public/csrf")
                return ok({ headerName: "X-Test", token: "csrf" });
            if (url === "/api/admin/platform/settings/automation") {
                if (options.method === "PUT") {
                    settings = JSON.parse(options.body);
                    settings.revision++;
                    languages.presets = settings.environments
                        .filter(
                            (env) =>
                                env.executor === "shell" &&
                                env.platform &&
                                env.tools?.zig === "0.13.0" &&
                                !env.dependency,
                        )
                        .map((env) => env.name);
                }
                return ok(settings);
            }
            if (url === toolchains + "/languages") {
                if (options.method === "PUT")
                    Object.assign(languages, JSON.parse(options.body), {
                        revision: 1,
                    });
                return ok(languages);
            }
            if (url === toolchains)
                return ok({
                    templates: languages.rules.map((rule) => rule.template),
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
            if (url === policy + "/directory") {
                const empty = {
                    entries: 0,
                    failures: 0,
                    syncing: false,
                    platforms: [],
                };
                if (options.method === "POST") {
                    window.attempts.push("directory");
                    return ok({ ...empty, syncing: true });
                }
                if (!window.attempts.includes("directory")) return ok(empty);
                const versions = [
                    "python 3.13.2",
                    "python 3.12.16",
                    "python 3.11.15",
                    "python 3.10.20",
                    "python 3.9.25",
                ];
                if (window.authorized?.catalog?.autoResolve)
                    versions.unshift("python 3.14.1");
                return ok({
                    entries: versions.length * 2,
                    failures: 1,
                    syncing: false,
                    platforms: ["linux/amd64", "linux/arm64"],
                    convertedAt: 1788267610000,
                    sources: [
                        {
                            template: "python",
                            origin: "hub.docker.com",
                            proxied: false,
                            versions: {
                                "linux/amd64": versions,
                                "linux/arm64": versions,
                            },
                            failure: null,
                        },
                        {
                            template: "dotnet",
                            origin: "mcr.microsoft.com",
                            proxied: true,
                            versions: {},
                            failure: "0040095",
                        },
                    ],
                });
            }
            if (url === policy) {
                if (options.method === "PUT") {
                    window.attempts.push("authorize");
                    window.authorized = JSON.parse(options.body);
                    return ok({
                        ...window.authorized,
                        revision: window.authorized.revision + 1,
                    });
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
                        ".recent,.schedule-table,details[open],details[open] > ul > li,dialog",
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
    // 用当前修订补齐镜像。推荐配置需保留手填项，目录同步和项目授权分别提交。
    const previous = await page.evaluate(() => window.authorized);
    const example = page.locator("summary").filter({ hasText: "配置示例" });
    if (touch) await click(example);
    else await example.press("Enter");
    await page.getByText("pyproject.toml", { exact: true }).waitFor();
    await fits();
    await click(example);
    const base = page.getByRole("textbox", { name: /当前固定的执行镜像 ID/ });
    await base.fill("");
    await click(button("填入推荐配置"));
    await page.getByText(/暂无可用版本/).waitFor();
    const report = page.locator("summary").filter({
        hasText: "查看各工具的版本与查询出口",
    });
    assert.equal(await report.count(), 0);
    await fits();
    assert.equal(await base.inputValue(), previous.baseImage);
    assert.ok(
        await base.evaluate((el) => el.scrollHeight <= el.clientHeight + 1),
    );
    assert.equal(await page.locator("input[type=checkbox]:checked").count(), 6);
    await click(button("同步可信目录"));
    await button("同步中…").waitFor();
    assert.ok(await button("同步中…").isDisabled());
    await fits();
    await click(button("刷新目录状态"));
    await page.getByText(/10 项 ·/).waitFor();
    await page.getByText(/1 项失败/).waitFor();
    if (touch) await click(report);
    else await report.press("Enter");
    const rows = page
        .getByRole("region", { name: "可信工具目录" })
        .getByRole("listitem");
    await rows.first().waitFor();
    assert.equal(await rows.count(), 2);
    const direct = await rows.first().innerText();
    assert.match(direct, /python · hub\.docker\.com（直连）/);
    assert.match(direct, /linux\/amd64 · python 3\.13\.2、python 3\.12\.16/);
    assert.match(direct, /linux\/arm64 · python 3\.13\.2、python 3\.12\.16/);
    const proxy = await rows.last().innerText();
    assert.match(proxy, /dotnet · mcr\.microsoft\.com（经代理）/);
    assert.match(proxy, /同步失败 · 0040095/);
    assert.doesNotMatch(proxy, /等待同步|python/);
    await fits();
    await click(report);
    await rows.first().waitFor({ state: "hidden" });
    const sources = page
        .locator("summary")
        .filter({ hasText: "自动选型如何使用镜像源" });
    await click(sources);
    await page
        .getByText(/服务连接与代理 → 网络出口 → Docker 镜像拉取/)
        .waitFor();
    await fits();
    await click(sources);
    await fits();
    const trial = page.getByRole("checkbox", {
        name: /真实项目试构建 用项目源码/,
    });
    await click(trial);
    await click(button("保存授权"));
    await page
        .getByRole("alert")
        .filter({ hasText: "需要启用真实项目试构建" })
        .waitFor();
    await click(trial);
    await click(button("保存授权"));
    await fits();
    await click(button("取消"));
    assert.deepEqual(await page.evaluate(() => window.attempts), [
        "reclaim",
        "authorize",
        "directory",
    ]);
    await click(button("保存授权"));
    await click(dialog.getByRole("button", { name: "保存授权" }));
    await page.getByText("已保存环境授权。").waitFor();
    await page.getByText(/12 项 ·/).waitFor();
    await click(report);
    await rows
        .first()
        .getByText(/linux\/amd64 · python 3\.14\.1/)
        .waitFor();
    await fits();
    assert.deepEqual(await page.evaluate(() => window.authorized), {
        ...previous,
        revision: previous.revision + 1,
        generate: true,
        catalog: {
            ...previous.catalog,
            autoResolve: true,
            adaptDockerfile: true,
            trialBuild: true,
        },
    });
    assert.deepEqual(await page.evaluate(() => window.attempts), [
        "reclaim",
        "authorize",
        "directory",
        "authorize",
    ]);
    // 从空预设开始，跨分区返回时重新读取选项，保存后直接预选新工具。
    await click(button("语言与工具规则"));
    await click(button("新增编译工具"));
    const rule = page.getByRole("dialog");
    await click(rule.getByRole("button", { name: "前往环境预设" }));
    await click(button("添加环境"));
    await page
        .getByRole("textbox", { name: "名称", exact: true })
        .fill("zig-offline");
    await page
        .getByRole("combobox", { name: "目标架构" })
        .selectOption("linux/amd64");
    await page
        .getByRole("textbox", { name: "固定镜像" })
        .fill("sha256:" + "d".repeat(64));
    await page.getByRole("textbox", { name: /工具版本/ }).fill("zig=0.13.0");
    await click(button("保存预设"));
    await page.getByText(/预设已保存/).waitFor();
    await click(button("语言与工具规则"));
    await click(button("新增编译工具"));
    await rule.getByRole("textbox", { name: "工具可执行文件" }).fill("zig");
    await rule
        .getByRole("combobox", { name: "探测参数" })
        .selectOption("version");
    await rule.getByRole("textbox", { name: "标记文件" }).fill("build.zig");
    await rule
        .getByRole("combobox", { name: "编译镜像预设" })
        .selectOption("zig-offline");
    await click(button("保存规则"));
    await click(button("去工具目录预览"));
    assert.equal(
        await page.getByRole("combobox", { name: "构建模板" }).inputValue(),
        "custom:zig:version",
    );
    await page.getByRole("textbox", { name: "zig 版本要求" }).waitFor();
    await fits();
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
