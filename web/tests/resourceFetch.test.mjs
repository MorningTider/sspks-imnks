import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h, reactive } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    activeStrategies,
    availableStrategies,
    budgetError,
    fetchNodes,
} from "../src/utils/resourceFetch.ts";
import {
    automationSections,
    mergeSection,
} from "../src/utils/automationSections.ts";

const defaults = {
    timeoutSeconds: 600,
    lowSpeedSeconds: 90,
    maxAttempts: 3,
    archiveFallback: true,
    archiveTimeoutSeconds: 420,
    cacheEnabled: true,
    cacheMaxMiB: 4096,
    incremental: true,
    batchEnabled: true,
    batchSize: 180,
    concurrency: 4,
    adaptive: true,
    resume: true,
    backoff: "exponential",
    strategies: [
        "local-cache",
        "git-fetch",
        "git-batch-fetch",
        "source-archive",
    ],
};
const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
async function mount(name, props = {}) {
    const { default: Panel } = await vite.ssrLoadModule(
        "/src/components/" + name + ".vue",
    );
    let state;
    const wrapper = {
        ...Panel,
        setup(input, context) {
            state ??= Panel.setup(input, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}
function response(overrides = {}, scope = "global", inherited = defaults) {
    const inheritedSources = Object.fromEntries(
        Object.keys(defaults).map((key) => [
            key,
            scope === "global" ? "default" : "global",
        ]),
    );
    const sources = {
        ...inheritedSources,
        ...Object.fromEntries(
            Object.keys(overrides).map((key) => [key, scope]),
        ),
    };
    return {
        overrides,
        inherited,
        effective: { ...inherited, ...overrides },
        sources,
        inheritedSources,
    };
}
const api = "/api/admin/platform/settings/resource-fetch";
test("项目和节点只提交覆盖项，保留 false，恢复继承后发送空对象", async (t) => {
    const requests = [];
    const projects = "/api/admin/upstream/projects";
    const overrides = { maxAttempts: 4, archiveFallback: false };
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        if (path === projects)
            return Response.json({ data: [{ id: "one", name: "示例" }] });
        if (path === projects + "/one/workflow")
            return Response.json({
                data: {
                    revision: "save",
                    steps: [
                        {
                            kind: "BUILD_APPLICATION",
                            id: "build",
                            name: "编译",
                        },
                    ],
                },
            });
        const body = options.body && JSON.parse(options.body);
        requests.push([path, options.method ?? "GET", body]);
        const data = path.includes("nodeId=")
            ? response(body ?? {}, "node", { ...defaults, ...overrides })
            : path.includes("projectId=")
              ? response(body ?? overrides, "project")
              : response();
        return Response.json({ data });
    });
    const { state, render } = await mount("ResourceFetchSettingsPanel");
    await state.load();
    assert.match(await render(), /Git 总时限/);
    await state.selectScope("project", "one");
    assert.equal(state.effective.value.archiveFallback, false);
    assert.equal(state.source("archiveFallback"), "项目");
    assert.equal(state.source("cacheEnabled"), "全局");
    state.toggle("maxAttempts");
    await state.save();
    assert.deepEqual(requests.at(-1), [
        api + "?projectId=one",
        "PUT",
        { archiveFallback: false },
    ]);
    await state.selectScope("node", "one", "build");
    assert.match(await render(), /编译/);
    state.toggle("incremental");
    state.update("incremental", {
        target: { type: "select-one", value: "false" },
    });
    await state.save();
    assert.deepEqual(requests.at(-1), [
        api + "?projectId=one&nodeId=build",
        "PUT",
        { incremental: false },
    ]);
    state.reset();
    assert.equal(state.effective.value.incremental, true);
    assert.equal(state.effective.value.archiveFallback, false);
    await state.save();
    assert.deepEqual(requests.at(-1), [
        api + "?projectId=one&nodeId=build",
        "PUT",
        {},
    ]);
});

test("只展开本流水线内已保存的 Worker 节点，保留父子路径", () => {
    const script = { id: "script", kind: "SCRIPT", name: "下载" };
    const loop = {
        id: "each",
        kind: "FOR_EACH",
        name: "架构",
        call: { projectId: null, steps: [script] },
    };
    const steps = [
        { id: "start", kind: "DETECT" },
        loop,
        {
            ...loop,
            id: "external",
            call: { projectId: "other", steps: [script] },
        },
        script,
    ];
    assert.deepEqual(fetchNodes(steps), [
        { id: "each/script", name: "架构 / 下载 · script" },
        { id: "script", name: "下载 · script" },
    ]);
});

test("所有策略组合均有直拉，缓存只在开头，归档只在末尾", () => {
    const orders = availableStrategies();
    assert.equal(new Set(orders.map((order) => order.join())).size, 12);
    for (const order of orders) {
        assert.equal(order.includes("git-fetch"), true);
        assert.equal(new Set(order).size, order.length);
        assert.ok(order.indexOf("local-cache") <= 0);
        assert.ok(
            !order.includes("source-archive") ||
                order.at(-1) === "source-archive",
        );
    }
    assert.deepEqual(
        activeStrategies({
            ...defaults,
            archiveFallback: false,
            cacheEnabled: false,
            batchEnabled: false,
        }),
        ["git-fetch"],
    );
    assert.equal(budgetError(defaults), "");
    assert.match(budgetError({ ...defaults, lowSpeedSeconds: 601 }), /低速/);
    assert.match(budgetError({ ...defaults, timeoutSeconds: 601 }), /1020/);
    assert.equal(
        budgetError({
            ...defaults,
            timeoutSeconds: 601,
            archiveFallback: false,
        }),
        "",
    );
});

const automation = {
    revision: 7,
    maxConcurrentBuilds: 2,
    resourceScheduling: false,
    maxBuildsPerHost: 2,
    cpuPressurePercent: 85,
    memoryHeadroomMiB: 2048,
    dockerHeadroomMiB: 1024,
    queueMinutes: 45,
    scheduleRetries: 3,
    retryMinutes: 1,
    transferAttempts: 2,
    transferDelaySeconds: 1,
    protectedIds: ["current"],
    environments: [],
    runtime: {
        publisher: "owner",
        warnings: {
            overdueMinutes: 30,
            consecutiveFailures: 4,
            cacheFreeGiB: 4,
        },
        logDays: 90,
        recoveryDays: 7,
        buildSeconds: 600,
        routes: [],
    },
    services: {
        githubCredentialId: null,
        zone: "Asia/Shanghai",
        rates: null,
        budgets: null,
        maxDeliveries: 1,
        httpSeconds: 3,
        disabledHttp: [],
        gitProxy: null,
        githubProxy: null,
        toolchainProxy: null,
        imageMirror: null,
        externalProxy: null,
        dependencyProxy: null,
    },
};
test("从历史载入某个菜单不会撤销其他菜单的配置", () => {
    const changed = {
        ...automation,
        revision: 3,
        protectedIds: [],
        maxConcurrentBuilds: 8,
        runtime: {
            ...automation.runtime,
            logDays: 365,
            publisher: "old",
            buildSeconds: 180,
        },
        services: {
            ...automation.services,
            zone: "UTC",
            maxDeliveries: 5,
            gitProxy: "@direct",
            githubProxy: "approved",
            githubTimeoutSeconds: 75,
            githubFallbackProxies: ["east", "west"],
            toolchainProxy: "approved",
            imageMirror: "mirror",
            httpSeconds: 60,
        },
    };
    const routes = mergeSection(automation, changed, "network").services;
    assert.equal(routes.gitProxy, "@direct");
    assert.equal(routes.githubProxy, "approved");
    assert.equal(routes.githubTimeoutSeconds, 75);
    assert.deepEqual(routes.githubFallbackProxies, ["east", "west"]);
    const preserved = mergeSection(changed, automation, "discovery").services;
    assert.equal(preserved.githubTimeoutSeconds, 75);
    assert.deepEqual(preserved.githubFallbackProxies, ["east", "west"]);
    assert.equal(routes.toolchainProxy, "approved");
    assert.equal(routes.imageMirror, "mirror");
    const workers = mergeSection(automation, changed, "workers");
    assert.deepEqual(workers, {
        ...automation,
        maxConcurrentBuilds: 8,
        runtime: {
            ...automation.runtime,
            buildSeconds: 180,
            clientGiB: undefined,
            builderGiB: undefined,
            builderCpus: undefined,
            builderPids: undefined,
            containerPids: undefined,
        },
    });
    assert.equal(
        mergeSection(automation, changed, "retention").runtime.logDays,
        365,
    );
    assert.equal(
        mergeSection(automation, changed, "discovery").services.zone,
        "UTC",
    );
    assert.equal(
        mergeSection(automation, changed, "monitoring").services.httpSeconds,
        3,
    );
    assert.equal(
        mergeSection(automation, changed, "network").services.maxDeliveries,
        1,
    );
});
test("自动化配置按职责分开渲染，部署信息按设置分组提供快捷入口", async () => {
    const labels = {
        workers: "全局并发构建上限",
        routes: "添加来源规则",
        publishing: "新增配方默认发布者",
        retention: "日志保留（天）",
        monitoring: "通知总尝试次数",
        network: "流水线 HTTP（秒）",
        discovery: "GitHub API 凭证",
        budgets: "AI 计费与每日预算",
        presets: "添加环境",
    };
    for (const section of Object.keys(automationSections)) {
        const { state, render } = await mount("AutomationSettingsPanel", {
            section,
            presetsOnly: section === "presets",
        });
        state.limits.value = {
            managed: [],
            mirrors: [],
            registries: [],
            buildSeconds: 1800,
        };
        state.apply(structuredClone(automation));
        const html = await render();
        for (const [key, label] of Object.entries(labels)) {
            assert.equal(
                html.includes(label),
                key === section,
                section + " · " + label,
            );
        }
    }
    const { render } = await mount("PlatformSettingsPanel", {});
    const html = await render();
    assert.match(html, /网络与下载.*服务连接与代理.*依赖源.*源码与依赖获取/s);
    assert.match(html, /构建配置.*语言与工具规则.*Worker 与队列/s);
    assert.doesNotMatch(html, /部署信息|Worker 节点|构建任务记录/);
    assert.doesNotMatch(
        html,
        /Git 总时限|构建镜像缓存|草稿保留预览|全局并发构建上限/,
    );
});

const catalogUrl = "/api/admin/platform/settings/network/catalog";
const catalog = {
    revision: 3,
    managed: true,
    registries: ["docker.io", "edge.example"],
    mirrors: [
        {
            id: "mirror",
            host: "edge.example",
            authHost: null,
            cdnHost: null,
            fallbacks: [],
        },
        {
            id: "backup",
            host: "backup.example",
            authHost: null,
            cdnHost: null,
            fallbacks: [],
        },
    ],
    proxies: [{ id: "approved", url: "http://proxy.example:3128" }],
};

test("网络目录拒绝泄露凭据及失效的备用站。修订冲突时保留输入，不覆盖并发修改", async (t) => {
    const writes = [];
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        assert.equal(path, catalogUrl);
        if (options.method !== "PUT") return Response.json({ data: catalog });
        assert.equal(options.headers.get("X-CSRF"), "test");
        writes.push(JSON.parse(options.body));
        return Response.json({ msg: "修订过期" }, { status: 409 });
    });
    const { state } = await mount("NetworkCatalogDialog");
    await state.open();
    state.draft.value.proxies[0].url =
        "http://user:password@proxy.example:3128";
    await state.save();
    assert.match(state.error.value, /代理地址/);
    state.draft.value.proxies[0].url = "http://proxy2.example:8080";
    state.draft.value.mirrors[0].fallbacks = ["mirror"];
    await state.save();
    assert.match(state.error.value, /备用站/);
    state.draft.value.mirrors[0].fallbacks = ["backup", "backup"];
    await state.save();
    assert.match(state.error.value, /不能重复/);
    assert.deepEqual(writes, []);
    state.draft.value.mirrors[0].fallbacks = ["backup"];
    state.draft.value.mirrors[0].authHost = "";
    await Promise.all([state.save(), state.save()]);
    assert.match(state.error.value, /重新加载/);
    assert.equal(state.visible.value, true);
    assert.equal(writes.length, 1);
    assert.equal(writes[0].revision, 3);
    assert.deepEqual(writes[0].mirrors[0].fallbacks, ["backup"]);
    assert.equal(writes[0].mirrors[0].authHost, null);
    assert.equal(
        state.draft.value.proxies[0].url,
        "http://proxy2.example:8080",
    );
    await state.reload();
    assert.deepEqual(state.draft.value, catalog);
});

test("网络目录只读时拒绝保存，关闭后清理代理草稿", async (t) => {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (path) => {
        calls.push(path);
        return Response.json({
            data: {
                ...catalog,
                managed: false,
                proxies: [{ id: "gateway", url: "" }],
            },
        });
    });
    const { state } = await mount("NetworkCatalogDialog");
    await state.open();
    await state.save();
    assert.deepEqual(calls, [catalogUrl]);
    state.close();
    assert.equal(state.draft.value, undefined);
});

test("网络设置读取旧修订时提供 GitHub 默认时限，旧配置不增加备用代理", async () => {
    const { state, render } = await mount("AutomationSettingsPanel", {
        section: "network",
    });
    state.apply(structuredClone(automation));
    assert.equal(state.policy.value.services.githubTimeoutSeconds, 45);
    assert.deepEqual(state.policy.value.services.githubFallbackProxies, []);
    assert.match(await render(), /GitHub API 读取超时（秒）/);
});

test("GitHub 备用代理仅使用已登记出口，拒绝主备重复、同址别名、失效代理与越界时限", async () => {
    const services = reactive({
        ...structuredClone(automation.services),
        githubTimeoutSeconds: 45,
        githubProxy: "approved",
        githubFallbackProxies: [],
    });
    const { state, render } = await mount("ServicePolicyFields", {
        section: "network",
        modelValue: services,
    });
    state.info.value = {
        proxies: [
            "approved",
            "east",
            "same",
            "west",
            "north",
            "south",
            "central",
            "extra",
        ],
        connections: [],
    };
    state.catalog.value = {
        ...catalog,
        proxies: [
            ...catalog.proxies,
            { id: "same", url: catalog.proxies[0].url },
        ],
    };
    assert.equal(state.githubProblem.value, "");
    state.addGithubFallback();
    assert.deepEqual(services.githubFallbackProxies, [""]);
    assert.match(await render(), /请选择.*备用代理/);
    for (const id of [
        "@direct",
        "removed",
        "http://unknown.example:8123",
        "approved",
        "same",
    ]) {
        services.githubFallbackProxies = [id];
        assert.ok(state.githubProblem.value, id);
    }
    services.githubFallbackProxies = ["east", "east"];
    assert.match(state.githubProblem.value, /重复/);
    services.githubFallbackProxies = [
        "east",
        "west",
        "north",
        "south",
        "central",
    ];
    assert.equal(state.githubProblem.value, "");
    state.addGithubFallback();
    assert.equal(services.githubFallbackProxies.length, 5);
    services.githubFallbackProxies.push("extra");
    assert.match(state.githubProblem.value, /5/);
    services.githubFallbackProxies = ["east", "west"];
    state.moveGithubFallback(0, 1);
    assert.deepEqual(services.githubFallbackProxies, ["west", "east"]);
    state.info.value.proxies = ["east", "approved"];
    assert.match(await render(), /备用代理 1.*不可用/s);
    services.githubFallbackProxies = ["east"];
    services.githubProxy = "@direct";
    assert.equal(state.githubProblem.value, "");
    for (const value of [4, 181, 18.7, ""]) {
        services.githubTimeoutSeconds = value;
        assert.match(state.githubProblem.value, /5.*180/);
    }
    for (const value of [5, 180]) {
        services.githubTimeoutSeconds = value;
        assert.equal(state.githubProblem.value, "");
    }
});

test("六类出口按部署标识检测，变更选项不会显示旧结果", async (t) => {
    const services = structuredClone(automation.services);
    services.toolchainProxy = "approved";
    const { state, render } = await mount("ServicePolicyFields", {
        section: "network",
        modelValue: services,
    });
    state.info.value = {
        proxies: ["approved"],
        imageMirrors: ["mirror"],
        connections: [],
        networkChecks: [],
    };
    state.catalog.value = catalog;
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        assert.equal(path, "/api/admin/platform/settings/network/probe");
        assert.equal(options.method, "POST");
        assert.equal(options.headers.get("X-CSRF"), "test");
        const body = JSON.parse(options.body);
        assert.deepEqual(body, { kind: "toolchain", selection: "approved" });
        return Response.json({
            data: {
                ...body,
                result: "可达",
                target: "hub.docker.com",
                status: 200,
                attempts: 2,
                elapsedMillis: 655,
                at: "2026-01-01T00:00:00Z",
            },
        });
    });
    const html = await render();
    assert.equal(html.match(/测试连接 · /g)?.length, 6);
    assert.match(html, /工具版本目录.*查询出口.*配置版本目录/s);
    assert.match(html, /Docker 镜像拉取.*Docker Hub 官方镜像.*镜像缓存/s);
    assert.equal(html.match(/value="@direct"/g)?.length, 5);
    assert.equal(html.match(/value="mirror"/g)?.length, 1);
    assert.match(html, /管理仓库与代理/);
    assert.match(html, /mirror · edge\.example/);
    assert.match(html, /approved · proxy\.example:3128/);
    await state.testRoute("toolchain", "approved");
    assert.match(
        await render(),
        /hub.docker.com · HTTP 200 · 2 次尝试 · 655 ms/,
    );
    assert.equal(state.outcome("toolchain", "@direct"), "尚未检测当前出口");
    state.info.value.proxies = [];
    assert.match(await render(), /部署授权已撤销/);
    assert.doesNotMatch(await render(), /HTTP 200/);
});

const operatingLimits = {
    toolchainCacheMinutes: 15,
    toolchainOfflineHours: 24,
    toolchainPublicEnabled: true,
    synologyDependenciesEnabled: false,
    dependencyUploadBytes: 512 * 1048576,
    imageArchiveBytes: 1024 * 1048576,
    warningPollMs: 60000,
    webhookPollMs: 30000,
};
test("目录、发布和告警分开保存，保留零与继承值", async () => {
    const current = { ...automation, operations: operatingLimits };
    const edited = {
        ...automation,
        operations: {
            ...operatingLimits,
            toolchainOfflineHours: 0,
            toolchainCacheMinutes: null,
            toolchainPublicEnabled: false,
            synologyDependenciesEnabled: null,
            warningPollMs: 5000,
        },
    };
    assert.deepEqual(
        mergeSection(current, edited, "catalogPolicy").operations,
        {
            ...operatingLimits,
            toolchainOfflineHours: 0,
            toolchainCacheMinutes: null,
            toolchainPublicEnabled: false,
        },
    );
    assert.deepEqual(mergeSection(current, edited, "publishing").operations, {
        ...operatingLimits,
        synologyDependenciesEnabled: null,
    });
    assert.deepEqual(mergeSection(current, edited, "monitoring").operations, {
        ...operatingLimits,
        warningPollMs: 5000,
    });
    assert.deepEqual(
        mergeSection(current, edited, "workers").operations,
        operatingLimits,
    );
    const { state, render } = await mount("OperationsPolicyFields", {
        section: "catalogPolicy",
        limits: operatingLimits,
        modelValue: structuredClone(edited.operations),
    });
    assert.match(await render(), /镜像归档上限/);
    assert.doesNotMatch(await render(), /告警检查间隔/);
    state.changeNumber("imageArchiveBytes", 1048576, {
        target: { value: "88", valueAsNumber: 88 },
    });
    assert.equal(state.policy.value.imageArchiveBytes, 88 * 1048576);
    state.changeNumber("toolchainOfflineHours", 1, {
        target: { value: "0", valueAsNumber: 0 },
    });
    assert.equal(state.policy.value.toolchainOfflineHours, 0);
    state.changeNumber("toolchainOfflineHours", 1, { target: { value: "" } });
    assert.equal(state.policy.value.toolchainOfflineHours, null);
    state.changeNumber("warningPollMs", 1000, {
        target: { value: "8.001", valueAsNumber: 8.001 },
    });
    assert.equal(state.policy.value.warningPollMs, 8001);
    state.changeNumber("toolchainCacheMinutes", 1, {
        target: { value: "22.5", valueAsNumber: 22.5 },
    });
    assert.equal(state.policy.value.toolchainCacheMinutes, 22.5);
    state.restoreGroup();
    assert.equal(state.policy.value.toolchainCacheMinutes, null);
    assert.equal(state.policy.value.warningPollMs, 8001);
    const publishing = await mount("OperationsPolicyFields", {
        section: "publishing",
        limits: operatingLimits,
        modelValue: edited.operations,
    });
    assert.match(await publishing.render(), /部署已关闭/);
});
