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
                        'import Fields from "/src/components/ServicePolicyFields.vue";',
                        "export default {Page,Confirm,Menu,Fields};",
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
        <main><div v-show="!network"><page :panel="panel" @change="panel=$event" @navigate="navigate"></page></div>
        <form v-if="network" @submit.prevent="unexpectedSubmit">
        <fields v-model="services" section="network"></fields>
        <button type="button" @click="network=false">返回镜像缓存</button>
        </form></main></div><confirm></confirm><popup-menu></popup-menu></div>`);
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
        window.imageRequests = [];
        window.catalogWrites = [];
        window.catalog = {
            managed: true,
            revision: 1,
            registries: [
                "registry.example.com",
                "docker.io",
                "primary.example",
                "backup.example",
            ],
            mirrors: [
                {
                    id: "edge",
                    host: "primary.example",
                    authHost: null,
                    cdnHost: null,
                    fallbacks: ["secondary"],
                },
                {
                    id: "secondary",
                    host: "backup.example",
                    authHost: null,
                    cdnHost: null,
                    fallbacks: ["edge"],
                },
            ],
            proxies: [],
        };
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
            if (url === "/api/admin/platform/settings/network/catalog") {
                if (options.method === "PUT") {
                    if (options.headers.get("X-Test") !== "csrf")
                        return Response.json(
                            { msg: "CSRF missing" },
                            { status: 403 },
                        );
                    const draft = JSON.parse(options.body);
                    window.catalogWrites.push(draft);
                    if (draft.revision !== window.catalog.revision)
                        return Response.json(
                            { msg: "冲突", errorCode: "0040162" },
                            { status: 409 },
                        );
                    window.catalog = { ...draft, revision: draft.revision + 1 };
                }
                return ok(window.catalog);
            }
            if (url === "/api/admin/platform/settings/services")
                return ok({
                    connections: [],
                    networkChecks: [],
                    imageMirrors: window.catalog.mirrors.map((m) => m.id),
                    proxies: window.catalog.proxies.map((p) => p.id),
                });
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
            if (url === "/api/admin/builds/environment")
                return ok({ executor: "WORKER" });
            if (
                [
                    "/api/admin/builds/workers",
                    "/api/admin/builds/worker-pools",
                    "/api/admin/platform/settings/warnings",
                ].includes(url)
            )
                return ok([]);
            if (url === toolchains + "/cache")
                return ok({
                    entries: 0,
                    fresh: 0,
                    stale: 0,
                    route: "direct",
                    offlineHours: 2,
                    ttlMinutes: 10,
                });
            if (url === "/api/admin/build-images/offline") {
                const uploaded = options.headers.get("X-Build-Image-Id");
                window.imageRequests.push({
                    image: uploaded,
                    targetPlatform: options.headers.get("X-Build-Platform"),
                    size: options.body.size,
                });
                return ok({
                    id: "4",
                    image: uploaded,
                    state: "QUEUED",
                    targetPlatform: "linux/arm64",
                    updatedAt: Date.now(),
                });
            }
            if (url === "/api/admin/build-images") {
                if (options.method === "POST") {
                    const body = JSON.parse(options.body);
                    window.imageRequests.push(body);
                    if (body.image === "team/app:missing")
                        return Response.json(
                            { msg: "找不到指定标签", errorCode: "0040151" },
                            { status: 404 },
                        );
                    if (!body.image.includes("@"))
                        await new Promise(
                            (resolve) => (window.resume = resolve),
                        );
                    return ok({
                        id: "3",
                        image: "docker.io/library/alpine@" + image,
                        targetPlatform: body.targetPlatform,
                        actualImageId,
                        state: "SUCCEEDED",
                        updatedAt: Date.now(),
                    });
                }
                const ready = {
                    id: "1",
                    image:
                        "registry.example.com/team/node@sha256:" +
                        "3".repeat(64),
                    actualImageId,
                    targetPlatform: "linux/amd64",
                    state: "SUCCEEDED",
                    updatedAt: Date.now(),
                };
                return ok({
                    registries: window.catalog.registries,
                    mirrorRoutes: [
                        {
                            registry: "docker.io",
                            hosts: ["primary.example", "backup.example"],
                        },
                        {
                            registry: "backup.example",
                            hosts: ["backup.example", "primary.example"],
                        },
                    ],
                    offlineEnabled: true,
                    maxArchiveBytes: 1024 ** 3,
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
        window.screenApp = Vue.createApp({
            data: () => ({
                panel: "catalog",
                network: false,
                services: {
                    httpSeconds: 20,
                    githubTimeoutSeconds: 45,
                    githubProxy: null,
                    githubFallbackProxies: [],
                    mcpSeconds: 20,
                    catalogSeconds: 20,
                    packageSeconds: 20,
                    imageMirror: "edge",
                    disabledHttp: [],
                },
            }),
            components: {
                ...EnvironmentsPage,
                PopupMenu: EnvironmentsPage.Menu,
            },
            methods: {
                navigate(section) {
                    window.navigationSection = section;
                    this.network = true;
                },
                unexpectedSubmit() {
                    throw new Error("目录写入不应提交外层策略");
                },
            },
        }).mount("#app");
    });
    const click = (el) => (touch ? el.tap() : el.click());
    const button = (name) => page.getByRole("button", { name, exact: true });
    const switchPanel = (id) =>
        page.evaluate((panel) => {
            window.screenApp.panel = panel;
        }, id);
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
    await switchPanel("docker");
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
    await switchPanel("languageRules");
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
    await switchPanel("languageRules");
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
    await switchPanel("images");
    await page.getByRole("heading", { name: "手动预热镜像" }).waitFor();
    await click(
        page.locator("summary").filter({ hasText: "在哪里配置镜像仓库？" }),
    );
    const manage = button("管理仓库与代理");
    const field = page.getByRole("textbox", { name: /镜像名称和版本标签/ });
    await field.fill("org/untouched:1.0");
    await click(manage);
    const editor = page.getByRole("dialog", { name: "管理仓库与代理" });
    await click(button("添加预热仓库"));
    const host = editor.getByRole("textbox", { name: "预热仓库 第 5 项" });
    await host.fill("new.example:5000");
    await click(button("添加镜像站"));
    await editor
        .getByRole("textbox", { name: "镜像站标识" })
        .last()
        .fill("third");
    await editor
        .getByRole("textbox", { name: "主机域名" })
        .last()
        .fill("third.example");
    await editor
        .getByRole("textbox", { name: /匿名认证域名/ })
        .last()
        .fill("auth.example");
    await editor
        .getByRole("textbox", { name: /下载 CDN/ })
        .last()
        .fill("cdn.example");
    const addFallback = editor
        .getByRole("button", { name: "添加备用站" })
        .last();
    await click(addFallback);
    const fallback = editor.getByRole("combobox", { name: /备用站/ }).last();
    await click(fallback);
    await click(
        editor
            .locator("#platform-select-menu")
            .getByRole("option", { name: "edge · primary.example" }),
    );
    await click(addFallback);
    await click(fallback);
    await click(
        editor
            .locator("#platform-select-menu")
            .getByRole("option", { name: "secondary · backup.example" }),
    );
    await click(editor.getByRole("button", { name: "上移备用站 2" }));
    await click(editor.getByRole("button", { name: "移除备用站 2" }));
    await click(addFallback);
    await fallback.selectOption("edge");
    await fits();
    await click(button("保存仓库与代理"));
    await page.getByText(/已启用仓库.*new\.example:5000/).waitFor();
    assert.deepEqual(await page.evaluate(() => window.catalog.mirrors.at(-1)), {
        id: "third",
        host: "third.example",
        authHost: "auth.example",
        cdnHost: "cdn.example",
        fallbacks: ["secondary", "edge"],
    });
    assert.equal(await field.inputValue(), "org/untouched:1.0");
    await fits();
    await click(button("配置网络"));
    assert.equal(
        await page.evaluate(() => window.navigationSection),
        "network",
    );
    const timeout = page.getByRole("spinbutton", { name: "流水线 HTTP" });
    await timeout.fill("65");
    const githubTimeout = page.getByRole("spinbutton", {
        name: "GitHub API 读取超时",
    });
    assert.equal(await githubTimeout.inputValue(), "45");
    await githubTimeout.fill("181");
    await page.getByRole("alert").filter({ hasText: "5 至 180" }).waitFor();
    await githubTimeout.fill("80");
    assert.ok(await button("添加备用代理").isDisabled());
    const mirror = page.getByRole("combobox", { name: "Docker 镜像拉取" });
    await mirror.selectOption("third");
    await click(manage);
    await click(button("HTTP 代理"));
    assert.equal(
        await page.evaluate(() => document.activeElement.textContent.trim()),
        "HTTP 代理",
    );
    await page.evaluate(() => window.catalog.revision++);
    await click(button("添加代理"));
    const proxyId = editor.getByRole("textbox", { name: "代理标识" });
    const proxyUrl = editor.getByRole("textbox", { name: "代理地址" });
    await proxyId.fill("office");
    await proxyUrl.fill("http://proxy.example:8080");
    await click(button("保存仓库与代理"));
    await editor.getByRole("alert").filter({ hasText: "重新加载" }).waitFor();
    assert.equal(await proxyId.inputValue(), "office");
    assert.ok(await button("保存仓库与代理").isDisabled());
    await click(button("重新加载"));
    await proxyId.waitFor({ state: "hidden" });
    await click(button("添加代理"));
    await proxyId.fill("office");
    await proxyUrl.fill("http://proxy.example:8080");
    for (const id of ["east", "west"]) {
        await click(button("添加代理"));
        await proxyId.last().fill(id);
        await proxyUrl.last().fill("http://" + id + ".example:8080");
    }
    await fits();
    await click(button("保存仓库与代理"));
    await editor.waitFor({ state: "hidden" });
    await page
        .getByRole("combobox", { name: "Git 源码" })
        .selectOption("office");
    assert.equal(await timeout.inputValue(), "65");
    assert.equal(await githubTimeout.inputValue(), "80");
    const github = page.getByRole("combobox", {
        name: "GitHub API 与发行附件",
    });
    await github.selectOption("office");
    await click(button("添加备用代理"));
    const backup = (i) => page.getByRole("combobox", { name: "备用代理 " + i });
    assert.ok(
        await backup(1)
            .locator('option[value="office"]')
            .evaluate((o) => o.disabled),
    );
    assert.equal(await backup(1).locator('option[value="@direct"]').count(), 0);
    await click(backup(1));
    if (touch) {
        await click(
            page
                .locator("#platform-select-menu")
                .getByRole("option", { name: /east/ }),
        );
    } else {
        await backup(1).press("Home");
        await backup(1).press("Enter");
    }
    assert.equal(await backup(1).inputValue(), "east");
    await click(button("添加备用代理"));
    assert.ok(
        await backup(2)
            .locator('option[value="east"]')
            .evaluate((o) => o.disabled),
    );
    await backup(2).selectOption("west");
    await click(button("上移备用代理 2"));
    assert.equal(await backup(1).inputValue(), "west");
    assert.equal(await backup(2).inputValue(), "east");
    await fits();
    await github.selectOption("west");
    await page.getByRole("alert").filter({ hasText: "重复" }).waitFor();
    await click(button("移除备用代理 1"));
    assert.equal(await backup(1).inputValue(), "east");
    assert.deepEqual(
        await page.evaluate(
            () => window.screenApp.services.githubFallbackProxies,
        ),
        ["east"],
    );
    await click(button("移除备用代理 1"));
    assert.deepEqual(
        await page.evaluate(
            () => window.screenApp.services.githubFallbackProxies,
        ),
        [],
    );
    assert.equal(await mirror.inputValue(), "third");
    assert.equal(
        await page.getByRole("button", { name: /测试连接 ·/ }).count(),
        6,
    );
    await page.evaluate(() => {
        window.catalog.managed = false;
        for (const proxy of window.catalog.proxies) proxy.url = "";
    });
    await click(manage);
    await editor.getByText(/配置只读/).waitFor();
    assert.equal(await proxyUrl.count(), 0);
    assert.ok(await host.isDisabled());
    assert.equal(await button("保存仓库与代理").count(), 0);
    await click(editor.getByRole("button", { name: "关闭" }));
    assert.equal(await page.evaluate(() => window.catalogWrites.length), 3);
    await click(button("返回镜像缓存"));
    await click(button("配置版本目录"));
    await page
        .locator("details[open] > summary")
        .filter({ hasText: "镜像站管理" })
        .waitFor();
    assert.equal(
        await page.evaluate(() => document.activeElement.textContent.trim()),
        "镜像站管理",
    );
    await switchPanel("images");
    await click(page.locator("summary").filter({ hasText: "自动故障切换" }));
    await page
        .getByText("primary.example → backup.example", { exact: true })
        .waitFor();
    await page
        .getByText("backup.example → primary.example", { exact: true })
        .waitFor();
    await fits();
    const platform = page.getByRole("combobox", { name: "镜像目标平台" });
    await click(platform);
    if (touch)
        await click(
            page
                .locator("#platform-select-menu")
                .getByRole("option", { name: /ARM64/ }),
        );
    else {
        await platform.press("End");
        await platform.press("Enter");
    }
    const input = page.getByRole("textbox", { name: /镜像名称和版本标签/ });
    await input.fill("team/app:missing");
    await click(button("预热镜像"));
    await page
        .getByRole("alert")
        .filter({ hasText: "找不到指定标签" })
        .waitFor();
    assert.equal(await input.inputValue(), "team/app:missing");
    await input.fill("alpine:3.21.3");
    if (touch) await click(button("预热镜像"));
    else await input.press("Enter");
    await page.waitForFunction(() => !!window.resume);
    assert.ok(await button("正在解析…").isDisabled());
    await input.fill("org/other:v2");
    await page.evaluate(() => window.resume());
    const pin = "docker.io/library/alpine@sha256:" + "a".repeat(64);
    await page.getByRole("status").filter({ hasText: pin }).waitFor();
    assert.equal(await input.inputValue(), "org/other:v2");
    await fits();
    await click(
        page
            .getByRole("row")
            .filter({ hasText: pin })
            .getByRole("button", { name: "重新准备" }),
    );
    const offline = "sha256:" + "d".repeat(64);
    await page.locator("input[type=file]").setInputFiles({
        name: "example.tar",
        mimeType: "application/x-tar",
        buffer: Buffer.alloc(1024),
    });
    await page.getByRole("textbox", { name: "完整镜像 ID" }).fill(offline);
    await click(button("导入镜像"));
    await page.getByRole("row").filter({ hasText: offline }).waitFor();
    const targetPlatform = "linux/arm64";
    assert.deepEqual(await page.evaluate(() => window.imageRequests), [
        { image: "team/app:missing", targetPlatform },
        { image: "alpine:3.21.3", targetPlatform },
        { image: pin, targetPlatform },
        { image: offline, targetPlatform, size: 1024 },
    ]);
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
