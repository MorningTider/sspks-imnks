import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    compactLock,
    parseToolVersions,
    platformForArchitecture,
} from "../src/utils/toolVersions.ts";

test("独立工具显示 SHA-256 缩略值，不把截断的摘要当成有效版本锁", () => {
    const base = "linux/arm64;gcc=14.3.0;cmake=3.31.6";
    const full = base + ";sha256=" + "f".repeat(64);
    assert.equal(compactLock(full), base + ";SHA-256=ffffffffff…");
    assert.equal(compactLock(full.slice(0, -1)), full.slice(0, -1));
});

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
const confirmation = await vite.ssrLoadModule(
    "/src/utils/adminConfirmation.ts",
);
after(() => vite.close());
async function mount(name, props = {}) {
    const { default: Panel } = await vite.ssrLoadModule(
        "/src/" + name + ".vue",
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
function requests(t, responses) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        calls.push([
            url,
            options.method ?? "GET",
            options.body && JSON.parse(options.body),
        ]);
        if (url === "/api/admin/toolchains/options")
            return Response.json({
                data: {
                    presets: [],
                    cache: null,
                    directories: [
                        {
                            label: "镜像版本",
                            host: "registry.example",
                            route: "direct",
                        },
                        {
                            label: "平台查询 · Node 包管理器",
                            host: "npm.example",
                            route: "proxy:lab",
                        },
                    ],
                },
            });
        const next = responses.shift();
        return next instanceof Response ? next : Response.json({ data: next });
    });
    return calls;
}

const image = "docker.io/library/node@sha256:" + "a".repeat(64);
const lock = "linux/arm64;node=22.2.0;pnpm=9.2.0;sha512=" + "e".repeat(128);
const approved = {
    template: "pnpm",
    platform: "linux/arm64",
    image,
    tag: "22.2.0",
    lock,
    versions: { node: "22.2.0", pnpm: "9.2.0" },
    source: "REGISTRY",
    environment: null,
};
const overview = {
    templates: ["pnpm", "go", "dotnet"],
    automaticTemplates: ["go", "pnpm"],
    registries: ["docker.io"],
    locks: [
        {
            name: "前端构建",
            position: 1,
            revisionId: "revision",
            template: "pnpm",
            image,
            lock,
        },
    ],
};

test("客户端版本锁区分容器内的编译环境，按显示名称筛选", async (t) => {
    const entry = overview.locks[0];
    requests(t, [
        {
            ...overview,
            locks: [
                {
                    ...entry,
                    template: "buildkit",
                    name: "构建前端",
                    lock: "linux/amd64;bash=5;docker=27;buildx=0.20",
                },
                {
                    ...entry,
                    template: "script",
                    position: 2,
                    name: "整理归档",
                    lock: "linux/amd64;bash=5;python=3.12",
                },
            ],
        },
    ]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    assert.match(await render(), /脚本执行环境/);
    state.text.value = "客户端";
    const content = await render();
    assert.match(content, /BuildKit 客户端/);
    assert.match(content, /已审批镜像探测/);
    assert.match(content, /buildx 0.20/);
    assert.doesNotMatch(content, /整理归档/);
});

test("构建环境显示来源和近期锁，摘要可筛选，预览仅查询目标版本要求", async (t) => {
    const calls = requests(t, [overview, approved]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    const content = await render();
    assert.match(content, /环境预设/);
    assert.doesNotMatch(content, /构建环境分区|资源与存储|依赖归档/);
    assert.match(content, /dotnet · 仅预设/);
    assert.match(content, /pnpm 9.2.0/);
    assert.match(content, /前端构建/);
    assert.match(content, /工具目录匹配/);
    state.text.value = "工具目录匹配";
    assert.match(await render(), /前端构建/);
    assert.doesNotMatch(content, /e{128}/);
    state.text.value = "another";
    assert.match(await render(), /没有匹配的版本锁/);
    state.text.value = "sha256:";
    assert.match(await render(), /前端构建/);
    state.platform.value = "linux/arm64";
    state.template.value = "pnpm";
    state.constraints.value.node = ">=22";
    await Promise.all([state.preview(), state.preview()]);
    assert.deepEqual(calls, [
        ["/api/admin/toolchains", "GET", undefined],
        ["/api/admin/toolchains/options", "POST", calls[2][2]],
        [
            "/api/admin/toolchains/resolve",
            "POST",
            {
                template: "pnpm",
                platform: "linux/arm64",
                tools: [
                    { tool: "node", constraint: ">=22", evidence: "preview" },
                ],
            },
        ],
    ]);
    assert.match(await render(), /公共目录 · 22.2.0/);
});

test("查看匹配来源不发起版本解析，切换架构清理旧出口", async (t) => {
    const calls = requests(t, [overview]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    state.template.value = "pnpm";
    await state.localOptions();
    assert.deepEqual(
        calls.map((call) => call[0]),
        ["/api/admin/toolchains", "/api/admin/toolchains/options"],
    );
    const html = await render();
    assert.match(html, /缓存 · 无匹配记录/);
    assert.match(html, /npm.example · 代理 lab/);
    state.platform.value = "linux/arm64";
    assert.doesNotMatch(await render(), /npm.example/);
});

test("构建环境的四个管理入口在本页按需打开，切回时保留预览", async (t) => {
    requests(t, [{ ...overview, locks: [] }, approved]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    assert.match(await render(), /仅预览和手动指定镜像/);
    state.platform.value = "linux/arm64";
    state.template.value = "pnpm";
    await state.preview();
    for (const [name, title] of [
        ["presets", "环境预设"],
        ["images", "构建镜像缓存"],
        ["dependencies", "构建依赖归档"],
        ["storage", "容量概览"],
    ]) {
        state.selectPanel(name);
        const html = await render();
        assert.match(html, new RegExp("<h2[^>]*>" + title + "</h2>"));
        if (name === "images") {
            assert.match(html, /多个镜像.*环境预设.*项目环境适配/s);
            assert.match(html, /手动预热镜像.*在哪里配置镜像仓库？/s);
            assert.match(html, /管理仓库与代理/);
            assert.match(html, /预热仓库.*只读/s);
            assert.match(html, /配置版本目录.*配置网络.*Docker 镜像拉取/s);
        }
        assert.doesNotMatch(html, /构建工具匹配预览|系统设置|自动化与构建环境/);
        assert.equal(state.activePanel.value, name);
        assert.doesNotMatch(html, /构建环境分区/);
    }
    state.selectPanel("catalog");
    assert.match(await render(), /公共目录 · 22.2.0/);
    state.resetPreview();
    assert.doesNotMatch(await render(), /公共目录 · 22.2.0/);
});

const imagePath = "/api/admin/build-images";
const imageSettings = {
    registries: ["docker.io", "primary.example", "backup.example"],
    images: [],
    offlineEnabled: true,
    maxArchiveBytes: 1024 ** 3,
};

test("镜像预热按标签提交一次，显示固定摘要，重新准备仍用该摘要和原架构", async (t) => {
    const task = {
        id: "node-build",
        image,
        targetPlatform: "linux/arm64",
        state: "QUEUED",
        updatedAt: Date.now(),
    };
    const calls = requests(t, [
        {
            ...imageSettings,
            mirrorRoutes: [
                {
                    registry: "docker.io",
                    hosts: ["primary.example", "backup.example"],
                },
            ],
        },
        task,
        task,
    ]);
    const { state, render } = await mount("components/BuildImagesPanel");
    await state.refresh();
    const content = await render();
    assert.match(
        content,
        /docker\.io\/library\/.*primary\.example.*backup\.example/s,
    );
    assert.match(content, /导入离线镜像/);
    assert.match(content, /备用站.*完整标签列表/s);
    assert.match(content, />\s*预热镜像\s*<\/button>/);
    state.image.value = " node:22.2.0 ";
    state.targetPlatform.value = "linux/arm64";
    const submitted = state.submit();
    assert.match(await render(), /正在解析/);
    await Promise.all([submitted, state.submit()]);
    assert.equal(state.image.value, "");
    assert.match(
        await render(),
        /node:22\.2\.0.*已锁定.*docker\.io\/library\/node@sha256:a{64}/s,
    );
    state.targetPlatform.value = "linux/amd64";
    state.image.value = "org/other:1.0";
    await state.enqueue(task.image, task.targetPlatform);
    assert.equal(state.image.value, "org/other:1.0");
    assert.equal(state.settings.value.images.length, 1);
    assert.deepEqual(calls, [
        [imagePath, "GET", undefined],
        [
            imagePath,
            "POST",
            { image: "node:22.2.0", targetPlatform: "linux/arm64" },
        ],
        [imagePath, "POST", { image, targetPlatform: "linux/arm64" }],
    ]);
});

test("旧仓库配置仍可按摘要预热，端口不当作标签，失败后保留输入及错误", async (t) => {
    const registry = "registry.example:5000";
    const settings = { ...imageSettings, registries: [registry] };
    const pinned = registry + "/ops/compiler@sha256:" + "c".repeat(64);
    const calls = requests(t, [
        settings,
        Response.json(
            { msg: "工具目录 HTTPS 认证失败", errorCode: "0040097" },
            { status: 502 },
        ),
        settings,
        {
            id: "ops",
            image: pinned,
            state: "QUEUED",
            targetPlatform: "linux/amd64",
            updatedAt: Date.now(),
        },
    ]);
    const { state, render } = await mount("components/BuildImagesPanel");
    await state.refresh();
    assert.doesNotMatch(await render(), /自动故障切换/);
    state.image.value = registry + "/ops/compiler";
    await state.submit();
    assert.match(await render(), /请.*版本标签/);
    assert.equal(calls.length, 1);
    state.image.value += ":v2";
    await state.submit();
    await state.refresh();
    assert.match(await render(), /镜像仓库.*证书/);
    assert.equal(state.image.value, registry + "/ops/compiler:v2");
    assert.equal(state.settings.value.images.length, 0);
    state.image.value = pinned;
    await state.submit();
    assert.equal(calls.at(-1)[2].image, pinned);
    assert.doesNotMatch(await render(), /正在解析|认证失败/);
});

test("构建环境只编辑预设，保留原策略和修订校验", async (t) => {
    const policy = {
        revision: 4,
        environments: [],
        protectedIds: ["demo"],
        runtime: { publisher: "", buildSeconds: 0 },
        services: { zone: "" },
    };
    const calls = requests(t, [policy, null, { ...policy, revision: 5 }]);
    const { state, render } = await mount(
        "components/AutomationSettingsPanel",
        { presetsOnly: true },
    );
    await state.load();
    const html = await render();
    assert.match(html, /添加环境/);
    assert.match(html, /保存预设/);
    assert.doesNotMatch(html, /队列与重试|发布保护|保留期限|历史修订/);
    state.addEnvironment();
    Object.assign(state.policy.value.environments[0], {
        name: "demo",
        image,
        platform: "linux/amd64",
    });
    state.toolLists.value[0] = "node=22\nnpm=10.7.0";
    const editing = await render();
    assert.match(editing, /<input[^>]*value="node=22"/);
    assert.match(editing, /<input[^>]*value="npm=10.7.0"/);
    await state.save();
    assert.equal(state.error.value, "");
    const url = "/api/admin/platform/settings/automation";
    assert.deepEqual(
        calls.map(([path, method]) => [path, method]),
        [
            [url, "GET"],
            [url, "PUT"],
            [url, "GET"],
        ],
    );
    const { environments, ...saved } = calls[1][2];
    assert.deepEqual({ ...saved, environments: [] }, policy);
    assert.deepEqual(environments[0].tools, { node: "22", npm: "10.7.0" });
    assert.match(await render(), /预设已保存/);
});

test("额外保护的套件 ID 分项显示，保存兼容逗号并保留移除确认", async (t) => {
    const policy = {
        revision: 4,
        environments: [],
        protectedIds: ["site-a", "site-b"],
        runtime: {},
        services: {},
    };
    const updated = {
        ...policy,
        revision: 5,
        protectedIds: ["site-a", "site-c", "site-d"],
    };
    const calls = requests(t, [
        policy,
        ["locked"],
        [],
        {},
        null,
        updated,
        ["locked"],
        [],
        {},
    ]);
    const { state, render } = await mount(
        "components/AutomationSettingsPanel",
        {
            section: "publishing",
        },
    );
    await state.load();
    const editing = await render();
    assert.match(editing, /<input[^>]*value="site-a"/);
    assert.match(editing, /<input[^>]*value="site-b"/);
    assert.doesNotMatch(editing, /<input[^>]*value="locked"/);
    state.ids.value = "site-a\nsite-c，site-a,site-d";
    const saving = state.save();
    assert.match(
        confirmation.pendingConfirmation.value.message,
        /移除平台保护/,
    );
    confirmation.finishAdminConfirmation(true);
    await saving;
    assert.equal(state.error.value, "");
    assert.deepEqual(
        calls.find(([, method]) => method === "PUT")[2].protectedIds,
        updated.protectedIds,
    );
    assert.doesNotMatch(await render(), /site-b/);
});

test("预览拒绝跨架构的镜像锁，失败后可重试", async (t) => {
    requests(t, [
        overview,
        { ...approved, lock: "linux/amd64;node=22" },
        Response.json({ msg: "目录暂不可用" }, { status: 503 }),
        approved,
    ]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    state.template.value = "pnpm";
    state.platform.value = "linux/arm64";
    await state.preview();
    assert.match(await render(), /当前构建目标不符/);
    await state.preview();
    assert.match(await render(), /目录暂不可用/);
    await state.preview();
    assert.equal(state.previewError.value, "");
    assert.equal(state.result.value.image, image);
});

test("预设只接受每个工具单一的稳定数字版本和明确架构", async () => {
    assert.deepEqual(parseToolVersions("go = 1.20\n\nrust=1.73.1"), {
        go: "1.20",
        rust: "1.73.1",
    });
    assert.deepEqual(parseToolVersions("compiler=21"), { compiler: "21" });
    assert.equal(parseToolVersions(""), null);
    for (const value of [
        "java=>=21",
        "node=1.2.3-rc",
        "npm=latest",
        "npm=1;foo=1",
        "node=" + " ".repeat(1250) + "22",
        "go=1\ngo=2",
        "a.b=2",
        "__proto__=1",
        Array.from({ length: 21 }, (_, i) => "go" + i + "=1").join("\n"),
    ]) {
        assert.throws(() => parseToolVersions(value));
    }
    assert.equal(platformForArchitecture("armv8"), "linux/arm64");
    assert.throws(() => platformForArchitecture("x86_64 armv8"));
    const { state } = await mount("components/AutomationSettingsPanel");
    state.apply({
        protectedIds: [],
        environments: [
            {
                name: "A",
                image,
                executor: "pnpm",
                tools: { node: "22.2.0" },
                platform: "linux/arm64",
            },
        ],
    });
    assert.deepEqual(state.validateEnvironment(0), { node: "22.2.0" });
    state.addEnvironment();
    state.removeEnvironment(0);
    assert.deepEqual(state.toolLists.value, [""]);
    Object.assign(state.policy.value.environments[0], { name: "B", image });
    state.toolLists.value[0] = "node=22";
    assert.throws(() => state.validateEnvironment(0), /架构/);
    state.policy.value.environments[0].platform = "linux/amd64";
    assert.deepEqual(state.validateEnvironment(0), { node: "22" });
});

test("编辑器保留版本锁与完整校验值，显式改用固定镜像后不再自动更新", async (t) => {
    const calls = requests(t, [
        approved,
        { id: "saved" },
        [],
        { id: "manual" },
        [],
    ]);
    const { state } = await mount("components/BuildTaskPanel", {
        mode: "submit",
        applicationOnly: true,
    });
    state.selected.value = "project";
    const item = {
        executor: "pnpm",
        workDirectory: "web",
        artifactPath: "dist",
        command: "",
        template: "pnpm",
        tools: [{ tool: "node", constraint: "22", evidence: ".nvmrc" }],
    };
    state.detected.value = [item];
    state.toolchainTarget.value = "linux/arm64";
    const step = state.draft.value.stages[0];
    await state.useLayout(step, state.detected.value[0]);
    assert.equal(step.autoToolchain, "pnpm");
    assert.equal(step.toolchainLock, lock);
    assert.equal(step.image, image);
    const [copy] = state.editableSteps({
        stages: [step],
        packageStep: step.stepKey,
    });
    assert.equal(copy.toolchainLock, lock);
    await state.saveRevision();
    assert.equal(calls[1][2].stages[0].toolchainLock, lock);
    state.fixImage(step);
    assert.equal(step.image, image);
    assert.equal(step.autoToolchain, undefined);
    assert.equal(step.toolchainLock, undefined);
    await state.matchTools(step, item);
    await state.saveRevision();
    assert.equal(calls.length, 5);
    assert.equal("autoToolchain" in calls[3][2].stages[0], false);
    assert.equal("toolchainLock" in calls[3][2].stages[0], false);
});

test("运行对比显示模板、架构、工具变化，摘要不撑开面板", async () => {
    const { state } = await mount("components/WorkflowComparison", {
        selected: [],
        modelValue: false,
    });
    const before = {
        stages: [
            { stepKey: "app", autoToolchain: "pnpm", toolchainLock: lock },
        ],
    };
    const changed = {
        stages: [
            {
                stepKey: "app",
                autoToolchain: "pnpm",
                toolchainLock: lock.replace("22.2.0", "22.3.0"),
            },
        ],
    };
    const result = state.toolchainChanges(before, changed)[0];
    assert.match(result, /pnpm · linux\/arm64 · node 22.2.0/);
    assert.match(result, /→ .*node 22.3.0/);
    assert.doesNotMatch(result, /e{128}/);
    assert.match(
        state.toolchainChanges(before, { stages: [{ stepKey: "app" }] })[0],
        /固定镜像/,
    );
});

test("目录查询失败显示实际出口，重新检测区分在线和离线数据", async (t) => {
    const cache = {
        state: "STALE",
        verifiedAt: 1700000000000,
        route: "proxy:lab",
        origin: "registry.example",
        warning: "目录连接超时",
    };
    const calls = requests(t, [
        overview,
        Response.json(
            { msg: "无法连接工具目录", errorCode: "0040095" },
            { status: 502 },
        ),
        { ...approved, cache: { ...cache, state: "LIVE", warning: null } },
        { ...approved, cache },
    ]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    state.template.value = "pnpm";
    state.platform.value = "linux/arm64";
    state.context("registry.example", "代理 lab");
    await state.preview();
    const html = await render();
    for (const part of [
        "重新检测",
        "配置版本目录",
        "配置网络",
        "查看环境预设",
        "代理 lab",
        "无法连接工具目录",
        "可离线复用的缓存",
        "linux/arm64",
    ]) {
        assert.ok(html.includes(part));
    }
    await state.preview(true);
    assert.equal(calls[4][0], "/api/admin/toolchains/resolve?refresh=true");
    assert.match(await render(), /实时查询/);
    await state.preview();
    assert.match(await render(), /离线复用.*目录连接超时/s);
});

test("镜像目录探测失败保留原选择，不能将未验证的下载标记为通过", async (t) => {
    const status = {
        entries: 1,
        fresh: 0,
        stale: 1,
        offlineHours: 24,
        ttlMinutes: 15,
        route: "direct",
    };
    const options = {
        selected: "@official",
        mirrors: { test: "mirror.example" },
    };
    const calls = requests(t, [
        status,
        options,
        {
            tags: true,
            architecture: true,
            digest: false,
            download: false,
            failure: "摘要不一致",
        },
    ]);
    const { state, render } = await mount(
        "components/ToolchainDirectoryPanel",
        { template: "go", platform: "linux/amd64", automatic: ["go"] },
    );
    await state.load();
    state.selected.value = "test";
    await state.verify(false);
    assert.deepEqual(calls.at(-1), [
        "/api/admin/toolchains/mirrors/test",
        "POST",
        { id: "test", template: "go", platform: "linux/amd64", revision: 0 },
    ]);
    assert.match(
        await render(),
        /清单摘要 · 失败.*配置与镜像层下载 · 未检测.*摘要不一致/s,
    );
    assert.equal(state.active.value, "hub.docker.com");
});

const catalogStatus = {
    entries: 0,
    fresh: 0,
    stale: 0,
    offlineHours: 0,
    ttlMinutes: 15,
    route: "direct",
};
const sourcePath = "/api/admin/toolchains/mirrors";
const target = {
    template: "",
    platform: "linux/amd64",
    automatic: ["dotnet", "go", "npm"],
};
const station = {
    id: "edge",
    host: "registry.example.org",
    cdn: "files.example.org",
    revision: 152,
};
const candidates = {
    selected: "@official",
    mirrors: { edge: station.host, old: "old.example.org" },
    managed: [station],
};

test("官方目录也能直接新增镜像站，保存后仅选中待核验站点，未选预览模板仍可独立检测", async (t) => {
    const calls = requests(t, [
        catalogStatus,
        { selected: "@official", mirrors: {}, managed: [] },
        catalogStatus,
        candidates,
        {
            tags: true,
            architecture: true,
            digest: true,
            download: true,
            version: "1.2.3",
        },
    ]);
    const { state, render } = await mount(
        "components/ToolchainDirectoryPanel",
        target,
    );
    await state.load();
    assert.match(await render(), /配置版本目录.*新增镜像站/s);
    assert.match(await render(), /同步可信目录.*配置网络.*Docker 镜像拉取/s);
    assert.doesNotMatch(await render(), /config\.env|SPK_TOOLCHAIN/);
    await state.saved(station.id);
    assert.equal(state.active.value, "hub.docker.com");
    assert.equal(state.selected.value, station.id);
    assert.match(await render(), /编辑.*删除.*检测能力.*核验并启用/s);
    assert.ok(calls.every(([, method]) => method === "GET"));
    await state.verify(false);
    assert.deepEqual(calls.at(-1), [
        sourcePath + "/test",
        "POST",
        {
            id: station.id,
            revision: station.revision,
            template: "go",
            platform: "linux/amd64",
        },
    ]);
    assert.match(await render(), /配置与镜像层下载 · 通过/);
});

test("平台登记和编辑仅发送镜像站字段，冲突保留草稿，删除仅携带标识与原修订", async (t) => {
    const calls = requests(t, [
        null,
        Response.json({ msg: "镜像站已更新" }, { status: 409 }),
        null,
        null,
    ]);
    const { state, render } = await mount("components/ToolchainMirrorEditor");
    state.start();
    state.id.value = "edge";
    state.url.value = "https://registry.example.org";
    await state.submit();
    assert.deepEqual(calls[0], [
        sourcePath + "/entries",
        "PUT",
        {
            id: "edge",
            url: "https://registry.example.org",
            cdn: null,
            revision: 0,
        },
    ]);
    state.start(station);
    assert.match(await render(), /编辑镜像站/);
    state.cdn.value = "new.example.org";
    await state.submit();
    assert.match(await render(), /镜像站已更新/);
    assert.equal(state.cdn.value, "new.example.org");
    await state.submit();
    assert.deepEqual(calls[2], [
        sourcePath + "/entries",
        "PUT",
        {
            id: station.id,
            url: "https://" + station.host,
            cdn: "new.example.org",
            revision: station.revision,
        },
    ]);
    state.start(station, true);
    assert.match(await render(), /确认删除/);
    await state.submit();
    assert.deepEqual(calls[3], [
        sourcePath + "/entries/remove",
        "POST",
        {
            id: station.id,
            revision: station.revision,
        },
    ]);
});

test("启用时重新核验所选架构和修订，使用中的镜像站及部署来源不显示编辑或删除", async (t) => {
    const calls = requests(t, [
        catalogStatus,
        candidates,
        {
            tags: true,
            architecture: true,
            digest: true,
            download: true,
            version: "2.2.2",
        },
        catalogStatus,
        { ...candidates, selected: station.id },
    ]);
    const { state, render } = await mount(
        "components/ToolchainDirectoryPanel",
        { ...target, template: "npm", platform: "linux/arm64" },
    );
    await state.load();
    state.selected.value = "old";
    assert.match(await render(), /部署配置/);
    assert.doesNotMatch(await render(), /编辑镜像站|删除镜像站/);
    state.selected.value = station.id;
    await state.verify(true);
    assert.deepEqual(calls[2], [
        sourcePath,
        "PUT",
        {
            id: station.id,
            revision: station.revision,
            template: "npm",
            platform: "linux/arm64",
        },
    ]);
    assert.equal(state.active.value, station.host);
    assert.doesNotMatch(await render(), /编辑镜像站|删除镜像站|核验并启用/);
});

test("遇到代理或无自动模板时，管理入口仍可用且解释原因，恢复官方不依赖模板", async (t) => {
    const calls = requests(t, [
        { ...catalogStatus, route: "proxy:lab" },
        { ...candidates, selected: station.id },
        { download: false, failure: null },
        catalogStatus,
        candidates,
    ]);
    const { state, render } = await mount(
        "components/ToolchainDirectoryPanel",
        { ...target, automatic: ["dotnet"] },
    );
    await state.load();
    assert.match(await render(), /新增镜像站.*直连/s);
    await state.verify(false);
    assert.equal(calls.length, 2);
    state.selected.value = "@official";
    assert.match(await render(), /恢复官方目录/);
    await state.verify(true);
    assert.equal(state.active.value, "hub.docker.com");
});

const projectHistory = {
    items: [
        {
            id: "task1",
            projectId: "myproject",
            state: "FAILED",
            queuedAt: "2026-02-03T10:30:00Z",
            commitSha: "ABC",
            pipelineRevisionId: "rev1",
        },
        {
            id: "task2",
            projectId: "myproject",
            state: "QUEUED",
            queuedAt: "2026-02-04T10:30:00Z",
            commitSha: "DEF",
            pipelineRevisionId: null,
        },
    ],
    total: 2,
    page: 1,
    pageSize: 20,
    projects: [{ id: "myproject", name: "通用示例" }],
};
const projectEvidence = {
    taskId: "task1",
    commitSha: "ABC",
    revisionId: "rev1",
    attemptId: "attempt",
    finishedAt: "2026-02-03T10:31:00Z",
    analysisAvailable: true,
    analysisTruncated: false,
    locations: [
        {
            directory: "client",
            templates: ["pnpm"],
            tools: [
                { tool: "node", constraint: "22.x", evidence: "package.json" },
            ],
        },
    ],
    steps: [
        {
            name: "前端",
            directory: "client",
            executor: "buildkit-shell",
            template: "buildkit",
            lock: "linux/amd64;docker=28.0",
            image: "sha256:" + "a".repeat(64),
            actualImageId: "sha256:" + "b".repeat(64),
            actualPlatform: "linux/amd64",
            versions: { docker: "28.0.1" },
        },
    ],
    bases: ["node:22-alpine@sha256:" + "c".repeat(64)],
    dynamicBase: true,
    packageOnly: false,
};
test("项目构建环境区分提交声明、客户端锁定版本与最近执行记录", async (t) => {
    const calls = requests(t, [
        projectHistory,
        projectEvidence,
        {
            ...projectEvidence,
            taskId: "task2",
            commitSha: "DEF",
            revisionId: null,
            attemptId: null,
            finishedAt: null,
            analysisAvailable: false,
            locations: [],
            steps: [],
            bases: [],
            dynamicBase: false,
        },
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPanel",
        { initialProject: "myproject" },
    );
    await state.load();
    const first = await render();
    assert.match(first, /Node.js · pnpm/);
    assert.match(first, /node 22.x/);
    assert.match(first, /package.json/);
    assert.match(first, /BuildKit 客户端/);
    assert.match(first, /已审批镜像探测/);
    assert.match(first, /docker 28.0.1/);
    assert.match(first, /sha256:bbbbbbbb/);
    assert.match(first, /声明的基础镜像/);
    assert.match(first, /node:22-alpine/);
    assert.match(first, /动态/);
    state.selectedId.value = "task2";
    await state.inspect();
    const next = await render();
    assert.match(next, /没有匹配该提交的分析报告/);
    assert.match(next, /暂无执行记录/);
    assert.doesNotMatch(next, /node:22-alpine|sha256:bbbbbbbb/);
    assert.deepEqual(
        calls.map(([url]) => url),
        [
            "/api/admin/builds/history?page=1&projectId=myproject",
            "/api/admin/toolchains/tasks/task1",
            "/api/admin/toolchains/tasks/task2",
        ],
    );
});
test("不展示其他提交的环境，刷新后恢复项目预设和缺测标记", async (t) => {
    requests(t, [
        projectHistory,
        { ...projectEvidence, commitSha: "DEF" },
        projectHistory,
        {
            ...projectEvidence,
            steps: [
                {
                    ...projectEvidence.steps[0],
                    executor: "shell",
                    template: "preset:pnpm",
                    lock,
                    actualImageId: null,
                    actualPlatform: null,
                    versions: {},
                },
            ],
        },
    ]);
    const { state, render } = await mount("components/ProjectEnvironmentPanel");
    await state.load();
    assert.match(await render(), /与所选任务不符/);
    assert.doesNotMatch(await render(), /node:22-alpine/);
    await state.load();
    const html = await render();
    assert.match(html, /自动匹配预设/);
    assert.match(html, /pnpm 9.2.0/);
    assert.match(html, /未上报镜像/);
    assert.doesNotMatch(html, /与所选任务不符|BuildKit 客户端/);
});

test("任务级实测镜像单独展示，单独组包不展示编译步骤", async (t) => {
    const task = {
        ...projectHistory.items[0],
        actualImageId: "sha256:" + "f".repeat(64),
        actualImagePlatform: "linux/amd64",
    };
    requests(t, [
        { ...projectHistory, items: [task] },
        projectEvidence,
        { ...projectEvidence, steps: [], packageOnly: true },
    ]);
    const { state, render } = await mount("components/ProjectEnvironmentPanel");
    await state.load();
    const html = await render();
    assert.match(html, /任务级镜像 ID/);
    assert.match(html, /sha256:ffffffff/);
    await state.inspect();
    const packaged = await render();
    assert.match(packaged, /使用已有应用产物/);
    assert.doesNotMatch(
        packaged,
        /任务级镜像 ID|提交中的构建声明|已审批镜像探测/,
    );
});
test("工具锁历史显示项目及其目录，点击查看任务保留项目筛选", async (t) => {
    requests(t, [
        {
            ...overview,
            locks: [
                {
                    ...overview.locks[0],
                    projectId: "a",
                    projectName: "通用项目",
                    workDirectory: "apps/demo",
                },
            ],
        },
    ]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    state.text.value = "apps/demo";
    const html = await render();
    assert.match(html, /通用项目/);
    assert.match(html, /apps\/demo/);
    state.openProject("a");
    assert.equal(state.initialProject.value, "a");
    assert.match(await render(), /全部项目/);
});

test("版本锁将长项目名与操作分开，根目录不占行，历史步骤仍可读", async (t) => {
    const projectName = "build".repeat(20);
    requests(t, [
        {
            ...overview,
            locks: [
                {
                    ...overview.locks[0],
                    projectId: "alpha",
                    projectName,
                    workDirectory: ".",
                },
                {
                    ...overview.locks[0],
                    projectId: null,
                    projectName: null,
                    position: 2,
                    name: "历史脚本",
                    workDirectory: "src/nested",
                },
            ],
        },
    ]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    const html = await render();
    assert.ok(html.includes(`aria-label="查看${projectName}的构建任务"`));
    assert.match(html, />\s*查看任务\s*<\/button>/);
    assert.doesNotMatch(html, />\s*\.\s*<\/small>/);
    assert.match(html, /历史脚本/);
    assert.match(html, /src\/nested/);
    assert.equal(html.match(/>\s*查看任务\s*</g)?.length, 1);
});

test("平台登记工具按目录生成候选，只传递匹配工具的版本要求", async () => {
    const { candidates } = await vite.ssrLoadModule(
        "/src/utils/recipeCandidates.ts",
    );
    for (const name of ["crystal", "zig"]) {
        const template = "custom:" + name + ":long";
        const result = candidates({
            buildLocations: [
                {
                    workDirectory: "nested",
                    templates: [template, "custom:oops:arbitrary"],
                    tools: [
                        { tool: name, constraint: "*", evidence: template },
                        { tool: "node", constraint: "20", evidence: "other" },
                    ],
                },
            ],
        });
        assert.equal(result.length, 1);
        assert.equal(result[0].command, name + " build");
        assert.equal(result[0].tools[0].tool, name);
        assert.equal(result[0].tools.length, 1);
    }
});

test("同一执行镜像只展示一次，按当前引用、历史和已删除状态筛选", async (t) => {
    requests(t, [
        {
            ...overview,
            locks: [
                "CURRENT",
                "HISTORY",
                "PROJECT_DELETED",
                "WORKFLOW_DELETED",
            ].map((status, index) => ({
                ...overview.locks[0],
                status,
                name: "步骤" + index,
                position: index,
                projectId: "project" + index,
                projectName: index === 2 ? null : "服务" + index,
                image: index === 3 ? "sha256:" + "f".repeat(64) : image,
            })),
        },
    ]);
    const { state, render } = await mount("pages/AdminBuildEnvironmentsPage");
    await state.load();
    const html = await render();
    assert.equal(html.split(image).length, 2);
    assert.match(html, /3 条锁/);
    assert.match(html, /项目已删除/);
    assert.match(html, /流水线已删除/);
    assert.doesNotMatch(html, /查看project2的构建任务/);
    state.lockStatus.value = "HISTORY";
    assert.match(await render(), /步骤1/);
    assert.doesNotMatch(await render(), /步骤[023]/);
    state.text.value = "服务0";
    assert.match(await render(), /没有匹配/);
});

const actualImageId = "sha256:" + "b".repeat(64);
const previewImage = {
    image: actualImageId,
    actualImageId,
    projects: 1,
    locks: 0,
    currentLocks: 0,
    activeTasks: 0,
    preparedAt: 1700000000000,
    protectedBy: [],
    eligible: true,
    bytes: 1024 ** 3,
    backupBytes: 0,
    state: null,
};
const lifecycle = {
    retentionDays: 3,
    pools: [
        {
            pool: "one",
            hostId: "h1",
            sampledAt: 1700000000000,
            status: "READY",
            containers: 2,
            cacheBytes: 0,
        },
    ],
    projects: [
        {
            projectId: "p1",
            projectName: "站点甲",
            images: [image],
            observedImages: [actualImageId],
            tasks: 4,
            activeTasks: 1,
            locks: 3,
            currentLocks: 1,
            containers: 2,
            runningContainers: 1,
            residualContainers: 1,
            imageBytes: 1024 ** 3,
            backupBytes: null,
        },
        {
            projectId: "p2",
            projectName: null,
            images: [],
            observedImages: [],
            tasks: 2,
            activeTasks: 0,
            locks: 1,
            currentLocks: 0,
            containers: null,
            runningContainers: null,
            residualContainers: null,
            imageBytes: null,
            backupBytes: null,
        },
    ],
    images: [
        previewImage,
        {
            ...previewImage,
            image,
            actualImageId: "sha256:" + "c".repeat(64),
            eligible: false,
            protectedBy: ["当前流水线引用"],
        },
    ],
};
const lifecyclePath = "/api/admin/build-images/lifecycle";
test("镜像预览分页，能按 BuildKit 保护原因检索后续页，筛选不能绕过回收保护", async (t) => {
    const images = Array.from({ length: 23 }, (_, i) => ({
        ...previewImage,
        image: "sha256:" + String(i).padStart(64, "0"),
        actualImageId: "sha256:" + String(i).padStart(64, "0"),
        protectedBy: i === 22 ? ["BuildKit 后台镜像"] : [],
        eligible: i !== 22,
    }));
    const calls = requests(t, [{ ...lifecycle, images }]);
    const { state, render } = await mount("components/DockerResourcesPanel");
    await state.refresh();
    assert.match(await render(), /第 1 \/ 2 页/);
    assert.equal(state.visibleImages.value.length, 20);
    state.imagePage.value = 2;
    assert.match(await render(), /第 2 \/ 2 页/);
    state.imageQuery.value = "buildkit";
    await Promise.resolve();
    assert.equal(state.visibleImages.value.length, 1);
    assert.ok((await render()).includes(images[22].actualImageId));
    state.showEligible.value = true;
    assert.match(await render(), /没有匹配的镜像/);
    assert.equal(calls.length, 1);
});
test("项目容器跟随采样更新，缓存命中和未命中按有记录的任务展示，缺测不当作零", async (t) => {
    const project = {
        ...lifecycle.projects[0],
        cacheHits: 0,
        cacheMisses: 9,
        containerDetails: [
            {
                id: "a".repeat(64),
                imageId: actualImageId,
                role: "step",
                state: "running",
                taskId: "task-one",
            },
            {
                id: "b".repeat(64),
                imageId: "sha256:" + "c".repeat(64),
                role: "builder",
                state: "exited",
                taskId: null,
            },
        ],
    };
    const calls = requests(t, [
        { ...lifecycle, projects: [project, lifecycle.projects[1]] },
        {
            ...lifecycle,
            projects: [
                {
                    ...project,
                    containers: null,
                    runningContainers: null,
                    residualContainers: null,
                    containerDetails: null,
                },
            ],
        },
        {
            ...lifecycle,
            projects: [
                {
                    ...project,
                    containers: 0,
                    runningContainers: 0,
                    residualContainers: 0,
                    containerDetails: [],
                },
            ],
        },
        { ...lifecycle, projects: [] },
    ]);
    const { state, render } = await mount("components/DockerResourcesPanel");
    await state.refresh();
    const initial = await render();
    assert.match(initial, /命中 0/);
    assert.match(initial, /未命中 9/);
    assert.doesNotMatch(initial, /淘汰 0/);
    assert.match(initial, /暂无缓存日志/);
    assert.doesNotMatch(initial, /task-one/);
    state.inspectContainers("p1");
    const dialog = await render();
    assert.match(dialog, /task-one/);
    assert.match(dialog, /步骤容器/);
    assert.match(dialog, /运行中/);
    assert.match(dialog, /BuildKit 后台/);
    assert.match(dialog, /已退出/);
    assert.ok(dialog.includes("sha256:" + "c".repeat(64)));
    await state.refresh();
    assert.doesNotMatch(await render(), /task-one/);
    assert.match(await render(), /容器明细缺测/);
    assert.match(await render(), /未命中 9/);
    await state.refresh();
    assert.match(await render(), /本次采样无容器/);
    await state.refresh();
    assert.doesNotMatch(await render(), /站点甲/);
    assert.equal(calls.length, 4);
});

test("Docker 资源区分缺测、零、过期和残留，仅可确认未被保护的镜像", async (t) => {
    const calls = requests(t, [
        lifecycle,
        { state: "QUEUED", message: "已提交复核" },
        {
            ...lifecycle,
            images: [{ ...previewImage, state: "QUEUED", eligible: false }],
        },
        {
            ...lifecycle,
            pools: [
                {
                    pool: "two",
                    hostId: "h2",
                    sampledAt: 1700000000000,
                    status: "STALE",
                    containers: null,
                    cacheBytes: null,
                },
            ],
            images: [
                {
                    ...previewImage,
                    state: "SUCCEEDED",
                    eligible: false,
                    protectedBy: ["已回收"],
                },
            ],
        },
    ]);
    const { state, render } = await mount("components/DockerResourcesPanel");
    await state.refresh();
    const html = await render();
    assert.match(html, /站点甲/);
    assert.match(html, /缺测/);
    assert.match(html, /0 B/);
    assert.match(html, /GiB/);
    assert.match(html, /当前流水线引用/);
    assert.match(html, /残留/);
    const [candidate, protectedImage] = state.preview.value.images;
    await state.reclaim(protectedImage);
    assert.equal(confirmation.pendingConfirmation.value, undefined);
    const cancel = state.reclaim(candidate);
    assert.ok(
        confirmation.pendingConfirmation.value.message.includes(actualImageId),
    );
    confirmation.finishAdminConfirmation(false);
    await cancel;
    assert.equal(calls.length, 1);
    const pending = state.reclaim(candidate);
    await state.reclaim(candidate);
    await state.refresh();
    confirmation.finishAdminConfirmation(true);
    await pending;
    assert.deepEqual(calls, [
        [lifecyclePath, "GET", undefined],
        [
            lifecyclePath + "/reclaim",
            "POST",
            {
                image: actualImageId,
                actualImageId,
                preparedAt: previewImage.preparedAt,
            },
        ],
        [lifecyclePath, "GET", undefined],
    ]);
    assert.match(await render(), /已提交复核/);
    assert.match(await render(), /排队中/);
    await state.reclaim(candidate);
    assert.equal(confirmation.pendingConfirmation.value, undefined);
    await state.refresh();
    const next = await render();
    assert.match(next, /已过期/);
    assert.match(next, /回收成功/);
    assert.doesNotMatch(next, /已提交复核|排队中/);
});
test("回收遇到新引用不重试，预览缺失时禁止复用旧行", async (t) => {
    const calls = requests(t, [
        lifecycle,
        Response.json({ msg: "镜像引用发生变化" }, { status: 409 }),
        Response.json({ msg: "没有访问权限" }, { status: 403 }),
    ]);
    const { state, render } = await mount("components/DockerResourcesPanel");
    await state.refresh();
    const candidate = state.preview.value.images[0];
    const pending = state.reclaim(candidate);
    confirmation.finishAdminConfirmation(true);
    await pending;
    assert.match(await render(), /镜像引用发生变化/);
    await state.reclaim(candidate);
    assert.equal(confirmation.pendingConfirmation.value, undefined);
    await state.refresh();
    assert.match(await render(), /没有访问权限/);
    assert.doesNotMatch(await render(), /站点甲/);
    assert.equal(calls.filter(([, method]) => method === "POST").length, 1);
});

const baseImage = "sha256:" + "d".repeat(64);
const environmentPolicy = {
    revision: 3,
    enabled: false,
    baseImage,
    candidates: [actualImageId],
    generate: false,
};
test("按项目授权本地替代镜像，校验格式、重复和数量，保存携带旧修订并回显最新版本", async (t) => {
    const target = { ...environmentPolicy, enabled: true, generate: true };
    const calls = requests(t, [environmentPolicy, { ...target, revision: 4 }]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPolicy",
        { projectId: "p1", projectName: "站点甲" },
    );
    await state.load();
    state.enabled.value = true;
    state.generate.value = true;
    for (const text of [
        "latest",
        baseImage,
        actualImageId + "\n" + actualImageId,
        Array.from(
            { length: 33 },
            (_, n) => "sha256:" + n.toString(16).padStart(64, "0"),
        ).join("\n"),
    ]) {
        state.candidates.value = text;
        await state.save();
        assert.equal(confirmation.pendingConfirmation.value, undefined);
        assert.match(await render(), /role="alert"/);
    }
    state.candidates.value = " " + actualImageId + "\n";
    const save = state.save();
    assert.match(confirmation.pendingConfirmation.value.message, /站点甲/);
    await state.save();
    confirmation.finishAdminConfirmation(true);
    await save;
    const path = "/api/admin/toolchains/projects/p1/environment";
    assert.deepEqual(calls, [
        [path, "GET", undefined],
        [path, "PUT", target],
    ]);
    assert.match(await render(), /修订 4/);
});
test("项目候选可导入成功预热且获准的镜像，保留独立来源与升级条件", async (t) => {
    const path = "/api/admin/toolchains/projects/p1/environment";
    const added = "sha256:" + "a".repeat(64);
    const entry = {
        id: "1",
        state: "SUCCEEDED",
        image,
        actualImageId: added,
        targetPlatform: "linux/amd64",
    };
    const target = {
        ...environmentPolicy,
        enabled: true,
        candidates: [actualImageId, added],
        catalog: {
            sources: { [added]: image },
            requirements: {
                node: ">=28",
                "lib:openssl": ">=3",
                "tool:foobar": "*",
            },
            allowUpgrade: true,
        },
    };
    const calls = requests(t, [
        environmentPolicy,
        {
            registries: ["docker.io"],
            images: [
                entry,
                { ...entry, id: "2", state: "FAILED" },
                { ...entry, id: "3", image: "docker.io/library/node:latest" },
                {
                    ...entry,
                    id: "4",
                    image: image.replace("docker.io", "other.example"),
                },
                { ...entry, id: "5", actualImageId: null },
            ],
        },
        { ...target, revision: 4 },
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPolicy",
        { projectId: "p1", projectName: "站点甲" },
    );
    await state.load();
    state.enabled.value = true;
    await state.loadPrepared();
    assert.equal(state.prepared.value.length, 1);
    state.addCandidate(state.prepared.value[0]);
    state.addCandidate(state.prepared.value[0]);
    assert.deepEqual(state.draft.value.candidates, [actualImageId, added]);
    const editing = await render();
    assert.match(
        editing,
        new RegExp('<input[^>]*value="' + actualImageId + '"'),
    );
    assert.match(editing, new RegExp('<input[^>]*value="' + added + '"'));
    assert.equal(state.sources.value[added], image);
    state.allowUpgrade.value = true;
    for (const [key, version] of Object.entries(target.catalog.requirements)) {
        state.addRequirement();
        Object.assign(state.requirements.value.at(-1), { key, version });
    }
    const pending = state.save();
    assert.match(
        confirmation.pendingConfirmation.value.message,
        /按所填来源和摘要下载/,
    );
    assert.match(
        confirmation.pendingConfirmation.value.message,
        /升级编译器或解释器/,
    );
    confirmation.finishAdminConfirmation(true);
    await pending;
    assert.deepEqual(calls, [
        [path, "GET", undefined],
        ["/api/admin/build-images", "GET", undefined],
        [path, "PUT", target],
    ]);
    assert.equal(state.changed.value, false);
    assert.match(await render(), /lib:openssl/);
    state.candidates.value = actualImageId;
    assert.deepEqual(state.draft.value.catalog.sources, {});
    assert.equal(state.changed.value, true);
});

test("手工输入镜像目录和工具规则，拒绝浮动标签、重复和非声明式要求", async (t) => {
    const calls = requests(t, [
        environmentPolicy,
        Response.json({ msg: "预热目录暂不可用" }, { status: 503 }),
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPolicy",
        { projectId: "p1", projectName: "站点甲" },
    );
    await state.load();
    await state.loadPrepared();
    assert.match(await render(), /预热目录暂不可用/);
    state.enabled.value = true;
    state.sources.value[actualImageId] = "docker.io/library/node:latest";
    await state.save();
    assert.match(state.error.value, /镜像来源/);
    state.sources.value[actualImageId] = image;
    state.addRequirement();
    for (const [key, version] of [
        ["tool:bad command", "*"],
        ["tool:cmd", ""],
        ["node", "latest"],
        ["lib:openssl", "3 && echo"],
    ]) {
        Object.assign(state.requirements.value[0], { key, version });
        await state.save();
        assert.equal(confirmation.pendingConfirmation.value, undefined);
        assert.match(await render(), /role="alert"/);
    }
    state.requirements.value = [
        { key: "node", version: ">=28" },
        { key: "node", version: "*" },
    ];
    await state.save();
    assert.match(state.error.value, /只能填写一次/);
    state.removeRequirement(1);
    assert.equal(state.validate(state.draft.value), "");
    state.candidates.value = Array.from(
        { length: 32 },
        (_, n) => "sha256:" + n.toString(16).padStart(64, "0"),
    ).join("\n");
    assert.equal(state.validate(state.draft.value), "");
    assert.equal(calls.length, 2);
});

test("授权修订冲突保留草稿，须重读再保存", async (t) => {
    const calls = requests(t, [
        environmentPolicy,
        Response.json({ msg: "已被修改" }, { status: 409 }),
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPolicy",
        { projectId: "p2", projectName: "站点乙" },
    );
    await state.load();
    state.enabled.value = true;
    const saving = state.save();
    confirmation.finishAdminConfirmation(true);
    await saving;
    assert.equal(state.enabled.value, true);
    assert.match(await render(), /重新读取/);
    await state.save();
    assert.equal(calls.length, 2);
    assert.equal(confirmation.pendingConfirmation.value, undefined);
});
test("任务环境展示预检和隔离试构建结果，兼容无事件的旧任务", async (t) => {
    requests(t, [
        projectHistory,
        {
            ...projectEvidence,
            environmentEvents: ["预检通过", "隔离试构建成功"],
        },
        projectEvidence,
    ]);
    const { state, render } = await mount("components/ProjectEnvironmentPanel");
    await state.load();
    assert.match(await render(), /隔离试构建成功/);
    await state.inspect();
    assert.doesNotMatch(await render(), /隔离试构建成功/);
});

const noCandidates = {
    revision: 0,
    baseImage: "",
    enabled: false,
    candidates: [],
    generate: false,
};
const approvedPin = {
    ...overview.locks[0],
    status: "CURRENT",
    template: "script",
    image: baseImage,
    projectId: "demo-shell",
    name: "打包模块",
    lock: "linux/amd64;python=3.12.16",
};
const recommended = {
    ...noCandidates,
    baseImage,
    enabled: true,
    generate: true,
    catalog: {
        sources: {},
        requirements: {},
        allowUpgrade: true,
        autoResolve: true,
        adaptDockerfile: true,
        trialBuild: true,
    },
};
test("按项目和有效工具锁推荐构建环境，自动目录无需手填镜像，明确确认后才授权", async (t) => {
    const calls = requests(t, [
        noCandidates,
        {
            ...overview,
            locks: [
                approvedPin,
                { ...approvedPin, name: "共享同一镜像" },
                { ...approvedPin, projectId: "other", image: actualImageId },
                { ...approvedPin, status: "HISTORY", image: actualImageId },
                { ...approvedPin, status: undefined, image: actualImageId },
                { ...approvedPin, template: "python", image: actualImageId },
            ],
        },
        { ...recommended, revision: 1 },
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPolicy",
        {
            projectId: "demo-shell",
            projectName: "脚本项目",
        },
    );
    await state.load();
    assert.equal(state.changed.value, false);
    await state.recommend();
    assert.deepEqual(state.draft.value, recommended);
    const preview = await render();
    assert.match(preview, /pyproject.toml/);
    assert.match(preview, /3.13/);
    assert.match(preview, /打包模块/);
    assert.match(preview, /共享同一镜像/);
    assert.equal(calls.length, 2);
    const cancel = state.save();
    assert.match(confirmation.pendingConfirmation.value.message, /Dockerfile/);
    assert.match(confirmation.pendingConfirmation.value.message, /试构建/);
    confirmation.finishAdminConfirmation(false);
    await cancel;
    assert.equal(calls.length, 2);
    const save = state.save();
    confirmation.finishAdminConfirmation(true);
    await save;
    assert.deepEqual(calls.at(-1), [
        "/api/admin/toolchains/projects/demo-shell/environment",
        "PUT",
        recommended,
    ]);
    assert.equal(state.changed.value, false);
    state.adaptDockerfile.value = false;
    assert.equal(state.changed.value, true);
});
test("多条当前镜像需明确选择，拒绝不完整的自动下载、Dockerfile 和试构建授权", async (t) => {
    const other = {
        ...approvedPin,
        projectId: "demo-builder",
        template: "buildkit",
        name: "容器前端",
        workDirectory: "app/frontend",
    };
    const calls = requests(t, [
        noCandidates,
        { ...overview, locks: [other, { ...other, image: actualImageId }] },
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPolicy",
        {
            projectId: "demo-builder",
            projectName: "多镜像项目",
        },
    );
    await state.load();
    await state.recommend();
    assert.equal(state.baseImage.value, "");
    assert.match(await render(), /app\/frontend/);
    state.baseImage.value = actualImageId;
    state.trialBuild.value = false;
    await state.save();
    assert.match(state.error.value, /试构建/);
    state.trialBuild.value = true;
    state.allowUpgrade.value = false;
    await state.save();
    assert.match(state.error.value, /Dockerfile/);
    state.allowUpgrade.value = true;
    state.autoResolve.value = false;
    await state.save();
    assert.match(state.error.value, /Dockerfile/);
    state.adaptDockerfile.value = false;
    await state.save();
    assert.match(state.error.value, /候选/);
    state.candidates.value = baseImage;
    assert.equal(state.validate(state.draft.value), "");
    assert.equal(calls.length, 2);
});
test("目录缺测或无当前锁时只提示，保留手填镜像，旧服务端忽略新开关不能报告成功", async (t) => {
    const calls = requests(t, [
        noCandidates,
        Response.json({ msg: "工具锁读取失败" }, { status: 503 }),
        { ...overview, locks: [] },
        { ...recommended, revision: 1, catalog: null },
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentPolicy",
        {
            projectId: "demo-shell",
            projectName: "旧项目",
        },
    );
    await state.load();
    await state.readPins();
    assert.match(await render(), /工具锁读取失败/);
    await state.readPins();
    assert.match(await render(), /最近 50/);
    state.baseImage.value = baseImage;
    await state.recommend();
    assert.deepEqual(state.draft.value, recommended);
    const save = state.save();
    confirmation.finishAdminConfirmation(true);
    await save;
    assert.match(state.error.value, /服务端/);
    assert.match(await render(), /role="alert"/);
    assert.doesNotMatch(await render(), /已保存环境授权/);
    assert.equal(state.changed.value, true);
    assert.equal(calls.length, 4);
});

test("可信工具目录按项目读取，手动同步一次，刷新只读；失败后隐藏过期结果", async (t) => {
    const empty = { entries: 0, platforms: [], syncing: false, failures: 0 };
    const ready = {
        entries: 12,
        platforms: ["linux/amd64", "linux/arm64"],
        convertedAt: 1788267610000,
        syncing: false,
        failures: 1,
    };
    const calls = requests(t, [
        empty,
        { ...empty, syncing: true },
        ready,
        Response.json({ msg: "无法访问可信目录" }, { status: 403 }),
    ]);
    const { state, render } = await mount(
        "components/ProjectEnvironmentDirectory",
        {
            projectId: "alpha/beta",
        },
    );
    await state.load();
    assert.match(await render(), /暂无可用/);
    assert.match(await render(), /公开工具版本查询/);
    await state.load(true);
    await state.load(true);
    assert.match(await render(), /同步中/);
    await state.load();
    const result = await render();
    assert.match(result, /12 项/);
    assert.match(result, /linux\/arm64/);
    assert.match(result, /1 项失败/);
    assert.match(result, /工具目录 → 配置版本目录/);
    assert.match(result, /当前镜像.*候选镜像.*任务入队/s);
    assert.match(result, /服务连接与代理 → 网络出口 → Docker 镜像拉取/);
    await state.load();
    assert.match(await render(), /无法访问可信目录/);
    assert.doesNotMatch(await render(), /12 项/);
    const endpoint =
        "/api/admin/toolchains/projects/alpha%2Fbeta/environment/directory";
    assert.deepEqual(
        calls,
        ["GET", "POST", "GET", "GET"].map((method) => [
            endpoint,
            method,
            undefined,
        ]),
    );
});

test("按打包目标选择 Node 和 PHP 产物，不在旧分析或其他执行器上替换命令", async () => {
    const { candidates } = await vite.ssrLoadModule("/src/utils/recipeCandidates.ts");
    const candidate = (template, packageMode, outputs) =>
        candidates({buildLocations: [{workDirectory:"src", templates:[template],packageMode,outputs}]})[0];
    for(const [template,mode,command,output] of [
        ["npm","NODE_PACKAGE","sspks:package","app"],["pnpm","NODE_APP","sspks:app","app"],
        ["npm","NODE_LIBRARY","build","lib"],["npm",undefined,"","dist"],["pnpm","NODE_PACKAGE","","dist"]
    ]){
        const step = candidate(template,mode);
        assert.equal(step.command,command);
        assert.equal(step.artifactPath,output);
    }
    const php = candidate("composer","PHP_LIBRARY",["src","Extra.php"]);
    assert.match(php.command,/cp -R -- vendor composer.json src Extra.php app\//);
    assert.equal(php.artifactPath,"app");
    assert.match(php.command,/composer check-platform-reqs --no-dev/);
    assert.match(php.command,/app\/vendor\/autoload.php/);
    for (const [entry, command] of [["app/build/cli.js", "node ./app/build/cli.js"], ["dist/web.js", undefined], ["app/dist/../cli.js", undefined]]) {
        const [app] = candidates({buildLocations: [{workDirectory:".",templates:["pnpm"],tools:[{tool:"node"}], packageMode:"NODE_APP", plan:{nodeEntry:entry}}]}, {sourcePlans:true});
        assert.equal(app.launch,command);
    }
    for (const bad of ["../lib","app","vendor","src; echo wrong","src\n"]) {
        const step = candidate("composer","PHP_LIBRARY",[bad]);
        assert.equal(step.artifactPath,"vendor");
        assert.doesNotMatch(step.command,/cp -R/);
    }
});
