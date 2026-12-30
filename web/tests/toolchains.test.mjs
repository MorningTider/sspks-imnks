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
    assert.match(content, /镜像缓存/);
    assert.match(content, /环境预设/);
    assert.match(content, /依赖归档/);
    assert.match(content, /资源与存储/);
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
        assert.doesNotMatch(html, /构建工具匹配预览|系统设置|自动化与构建环境/);
        assert.equal(html.match(/aria-pressed="true"/g)?.length, 1);
    }
    state.selectPanel("catalog");
    assert.match(await render(), /公共目录 · 22.2.0/);
    state.resetPreview();
    assert.doesNotMatch(await render(), /公共目录 · 22.2.0/);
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
    state.toolLists.value[0] = "node=22";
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
    assert.deepEqual(environments[0].tools, { node: "22" });
    assert.match(await render(), /预设已保存/);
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
