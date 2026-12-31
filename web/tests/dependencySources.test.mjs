import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { createRenderer, h, ssrContextKey } from "vue";
import { setImmediate } from "node:timers/promises";
import { renderToString } from "vue/server-renderer";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());

const { default: Panel } = await vite.ssrLoadModule(
    "/src/components/DependencySourcesPanel.vue",
);
const data = {
    revision: 1,
    catalog: "a".repeat(64),
    groups: [],
    requiresReview: false,
    proxies: ["corp"],
    ecosystems: [
        {
            id: "npm",
            label: "npm",
            origin: "registry.npmjs.org",
            prefix: "",
        },
        { id: "go", label: "Go", origin: "proxy.golang.org", prefix: "" },
    ],
    repositories: [
        {
            id: "private",
            ecosystem: "npm",
            kind: "PRIVATE",
            credential: true,
            base: "https://private.example/team",
        },
    ],
};

test("管理员按生态编辑、排序和移除出口，保存仅提交来源和代理标识", async (t) => {
    let saved;
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF-TOKEN", token: "fixture" },
            });
        assert.equal(url, "/api/admin/platform/settings/dependency-sources");
        if (options.method === "PUT") {
            assert.equal(options.headers.get("X-CSRF-TOKEN"), "fixture");
            saved = JSON.parse(options.body);
            return Response.json({
                data: { ...data, revision: 2, groups: saved.groups },
            });
        }
        return Response.json({ data });
    });
    let state;
    await renderToString(
        h({
            ...Panel,
            setup(props, context) {
                state = Panel.setup(props, context);
                return state;
            },
        }),
    );
    await state.sync();
    state.add();
    state.routes.value[0].proxy = "corp";
    state.add();
    state.move(1, -1);
    state.active.value = "go";
    assert.equal(state.choices.value.length, 0);
    state.add();
    state.add();
    assert.match(state.validation.value, /重复/);
    await state.sync(true);
    assert.equal(saved, undefined);
    state.remove(1);
    state.remove(0);
    await state.sync(true);
    assert.deepEqual(saved, {
        revision: 1,
        catalog: data.catalog,
        groups: [
            {
                ecosystem: "npm",
                routes: [
                    { source: "@official", proxy: "@inherit" },
                    { source: "private", proxy: "corp" },
                ],
            },
        ],
    });
    assert.equal(state.dirty.value, false);
    assert.equal(state.current.value.revision, 2);
});

const path = "/api/admin/platform/settings/dependency-sources";
const reachable = {
    kind: "dependency",
    result: "可达",
    target: "registry.npmjs.org",
    status: 200,
    attempts: 1,
    elapsedMillis: 13,
    at: "2026-12-30T00:30:00Z",
};

async function mount(t, responses = [], activity = undefined) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-Test", token: "csrf" },
            });
        if (url === path && !options.method)
            return Response.json({ data: { ...data, activity } });
        calls.push({
            url,
            method: options.method,
            csrf: options.headers.get("X-Test"),
            body: JSON.parse(options.body),
        });
        const response = await responses.shift();
        return response instanceof Response
            ? response
            : Response.json({ data: response });
    });
    let state;
    const app = createRenderer({
        createComment: () => ({}),
        insert() {},
        remove() {},
    }).createApp({
        setup(_, ctx) {
            state = Panel.setup({}, ctx);
            return () => null;
        },
    });
    app.provide(ssrContextKey, { modules: new Set() });
    t.after(() => app.unmount());
    app.mount({});
    await setImmediate();
    const render = () => renderToString(h({ ...Panel, setup: () => state }));
    return { state, calls, render };
}

test("检测默认和草稿出口按当前生态逐条反馈，绝不保存，单条失败不影响其余出口", async (t) => {
    const { state, calls, render } = await mount(t, [
        reachable,
        new Response('{"msg":"目录已变更"}', { status: 409 }),
        { ...reachable, status: 403, result: "可达，需核对授权" },
    ]);
    await state.checkRoutes();
    assert.deepEqual(calls, [
        {
            url: path + "/check",
            method: "POST",
            csrf: "csrf",
            body: {
                catalog: data.catalog,
                ecosystem: "npm",
                source: "@official",
                proxy: "@inherit",
            },
        },
    ]);
    assert.match(await render(), /HTTP 200.*13 ms/s);
    assert.equal(state.dirty.value, false);
    assert.deepEqual(state.draft.value, []);
    state.add();
    state.routes.value[0].proxy = "corp";
    state.add();
    assert.doesNotMatch(await render(), /HTTP 200/);
    const original = JSON.stringify(state.draft.value);
    await state.checkRoutes();
    assert.deepEqual(
        calls.slice(1).map((call) => call.body),
        [
            {
                catalog: data.catalog,
                ecosystem: "npm",
                source: "private",
                proxy: "corp",
            },
            {
                catalog: data.catalog,
                ecosystem: "npm",
                source: "@official",
                proxy: "@inherit",
            },
        ],
    );
    assert.match(await render(), /目录已变更.*需核对授权.*HTTP 403/s);
    assert.equal(JSON.stringify(state.draft.value), original);
    assert.equal(state.dirty.value, true);
    state.move(0, 1);
    assert.doesNotMatch(await render(), /HTTP 403/);
});

test("重复检测不并发，切换生态或编辑后忽略原请求，旧响应不能污染新结果", async (t) => {
    let release;
    const late = new Promise((resolve) => (release = resolve));
    const { state, calls, render } = await mount(t, [
        late,
        {
            ...reachable,
            target: "proxy.golang.org",
            result: "连接超时",
            status: null,
        },
    ]);
    const pending = state.checkRoutes();
    await state.checkRoutes();
    await setImmediate();
    assert.equal(calls.length, 1);
    state.active.value = "go";
    await state.checkRoutes();
    release(reachable);
    await pending;
    assert.equal(calls[1].body.ecosystem, "go");
    assert.match(await render(), /连接超时/);
    assert.doesNotMatch(await render(), /HTTP 200|HTTP null/);
    state.add();
    state.add();
    await state.checkRoutes();
    assert.equal(calls.length, 2);
    assert.doesNotMatch(await render(), /连接超时/);
});

test("Worker 仅展示当前生态每个实际源和代理组合的最近记录，零耗时及旧版无数据不虚报", async (t) => {
    const transfer = {
        origin: "registry.npmjs.org",
        source: "@official",
        proxy: "@direct",
        requests: 4,
        successes: 3,
        transient: 1,
        bytes: 1048576,
        elapsedMillis: 500,
        cooling: true,
    };
    const { state, render } = await mount(
        t,
        [],
        [
            {
                reportedAt: Date.parse("2026-12-30T00:30:00Z"),
                workerName: "worker-a",
                transfers: [
                    transfer,
                    {
                        ...transfer,
                        origin: "proxy.golang.org",
                        source: "go-only",
                    },
                ],
            },
            {
                reportedAt: Date.parse("2026-12-29T00:30:00Z"),
                workerName: "worker-b",
                transfers: [
                    { ...transfer, requests: 999 },
                    {
                        ...transfer,
                        proxy: "corp",
                        elapsedMillis: 0,
                        requests: 0,
                        successes: 0,
                        cooling: false,
                    },
                ],
            },
        ],
    );
    const html = await render();
    assert.match(html, /2026-12-30 08:30:00/);
    assert.match(html, /75%/);
    assert.match(html, /2 MiB\/s/);
    assert.match(html, /冷却中/);
    assert.match(html, /corp/);
    assert.doesNotMatch(html, /999|go-only|NaN|Infinity/);
    state.activityWorker.value = "worker-b";
    assert.match(await render(), /999/);
    state.activityWorker.value = "worker-a";
    assert.equal(state.recent.value.length, 1);
    assert.equal(state.recent.value[0].workerName, "worker-a");
    state.active.value = "go";
    assert.match(await render(), /go-only/);
    state.current.value.activity = null;
    assert.match(await render(), /暂无.*Worker/);
    state.current.value.activity = undefined;
    assert.match(await render(), /暂无.*Worker/);
});

test("文件验证发送固定来源与代理标识，分开报告成功、校验失败和缺测", async (t) => {
    const sample = {
        ok: true,
        result: "摘要一致",
        status: 200,
        bytes: 49152,
        elapsedMillis: 43,
        sha256: "b".repeat(64),
        sample: "fixture-1.tgz",
    };
    const { state, calls, render } = await mount(t, [
        {
            id: "private",
            report: {
                ...sample,
                ok: false,
                result: "需要 Worker 认证",
                status: null,
                sha256: null,
                bytes: 0,
            },
        },
        { id: "official", report: sample },
    ]);
    state.add();
    state.add();
    state.routes.value[1].proxy = "corp";
    await state.checkRoutes(true);
    assert.deepEqual(
        calls.map((c) => [c.url, c.body]),
        [
            [
                path + "/verifications",
                {
                    catalog: data.catalog,
                    ecosystem: "npm",
                    source: "private",
                    proxy: "@inherit",
                },
            ],
            [
                path + "/verifications",
                {
                    catalog: data.catalog,
                    ecosystem: "npm",
                    source: "@official",
                    proxy: "corp",
                },
            ],
        ],
    );
    const html = await render();
    assert.match(html, /需要 Worker 认证.*摘要一致.*48 KiB/s);
    assert.match(html, /fixture-1\.tgz/);
    assert.match(html, /b{64}/);
    assert.doesNotMatch(html, /HTTP null/);
    state.active.value = "go";
    assert.doesNotMatch(await render(), /fixture-1/);
});

test("编辑依赖源后按修订刷新候选，保留未保存的出口，阻止覆盖并发更改", async (t) => {
    const { state } = await mount(t);
    state.add();
    state.routes.value[0].proxy = "corp";
    const next = {
        ...data,
        catalog: "b".repeat(64),
        proxies: ["corp", "extra"],
    };
    state.refreshDirectory(next);
    assert.equal(state.routes.value[0].proxy, "corp");
    assert.equal(state.current.value.catalog, next.catalog);
    assert.ok(state.dirty.value);
    state.refreshDirectory({ ...next, revision: 4 });
    assert.equal(state.current.value.revision, data.revision);
    assert.ok(state.conflicted.value);
    assert.equal(state.routes.value[0].proxy, "corp");
});

test("目录校验禁止同生态重复地址、带凭证的链接及元数据认证", async () => {
    const { repositoryIssue } = await vite.ssrLoadModule(
        "/src/utils/dependencyCatalog.ts",
    );
    const entry = { ...data.repositories[0], enabled: true, builtin: false };
    const rows = [entry];
    assert.equal(repositoryIssue(entry, rows, entry.id), "");
    assert.match(repositoryIssue({ ...entry, id: "second" }, rows), /地址/);
    assert.equal(
        repositoryIssue({ ...entry, id: "second", ecosystem: "go" }, rows),
        "",
    );
    assert.match(
        repositoryIssue(
            { ...entry, id: "second", ecosystem: "tool-npm" },
            rows,
        ),
        /认证/,
    );
    assert.match(repositoryIssue({ ...entry, kind: "DOMESTIC" }, []), /认证/);
    for (const base of [
        "https://user@host.test",
        "http://plain.test",
        "https://host.test:70000",
        "https://host.test/a?token=x",
        "https://host.test/../a",
    ]) {
        assert.match(repositoryIssue({ ...entry, base }, []), /HTTPS/);
    }
});

test("NuGet 文件与元数据共用主机时不混入另一个源的记录", async (t) => {
    const { state, render } = await mount(
        t,
        [],
        [
            {
                reportedAt: Date.now(),
                transfers: ["v3-cache", "file-cache", "@official"].map(
                    (source) => ({
                        origin: "api.nuget.org",
                        source,
                        proxy: "@direct",
                        requests: 1,
                        successes: 1,
                        transient: 0,
                        bytes: 10,
                        elapsedMillis: 2,
                        cooling: false,
                    }),
                ),
            },
        ],
    );
    state.current.value = {
        ...state.current.value,
        ecosystems: [
            {
                id: "nuget",
                label: "NuGet V3",
                origin: "api.nuget.org",
                prefix: "",
            },
            {
                id: "nuget-files",
                label: "NuGet 文件",
                origin: "api.nuget.org",
                prefix: "/v3-flatcontainer",
            },
        ],
        repositories: [
            { ...data.repositories[0], id: "v3-cache", ecosystem: "nuget" },
            {
                ...data.repositories[0],
                id: "file-cache",
                ecosystem: "nuget-files",
            },
        ],
    };
    state.active.value = "nuget-files";
    assert.deepEqual(
        state.recent.value.map((item) => item.transfer.source),
        ["file-cache", "@official"],
    );
    assert.match(await render(), /官方源统计可能包含/);
    state.active.value = "nuget";
    assert.deepEqual(
        state.recent.value.map((item) => item.transfer.source),
        ["v3-cache", "@official"],
    );
    const common = state.current.value.activity[0].transfers[2];
    state.current.value.activity[0].transfers = [
        { ...common, ecosystem: "nuget", requests: 2, cooling: true },
        { ...common, ecosystem: "nuget-files", requests: 5 },
        {
            ...common,
            ecosystem: "nuget-files",
            source: "v3-cache",
            requests: 4,
        },
    ];
    assert.deepEqual(
        state.recent.value.map(({ transfer }) => transfer.requests),
        [2],
    );
    assert.doesNotMatch(await render(), /官方源统计可能包含/);
    state.active.value = "nuget-files";
    assert.deepEqual(
        state.recent.value.map(({ transfer }) => transfer.requests),
        [5, 4],
    );
});

test("慢文件验证只提交一次，停止等待和返回错误的任务标识都不会显示成功", async (t) => {
    const { verifyDependencySource } = await vite.ssrLoadModule(
        "/src/api/dependencySources.ts",
    );
    let posts = 0,
        gets = 0;
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF-TOKEN", token: "fixture" },
            });
        if (options.method === "POST") {
            ++posts;
            return Response.json({ data: { id: "composer", report: null } });
        }
        assert.equal(url, path + "/verifications/composer");
        ++gets;
        return Response.json({
            data: { id: "different", report: { ok: true } },
        });
    });
    const start = (signal) =>
        verifyDependencySource(
            data.catalog,
            "composer",
            { source: "@official", proxy: "corp" },
            signal,
        );
    const stop = new AbortController();
    const pending = start(stop.signal);
    await setImmediate();
    stop.abort();
    await assert.rejects(pending, { name: "AbortError" });
    assert.equal(gets, 0);
    await assert.rejects(start(new AbortController().signal), /本次任务/);
    assert.equal(gets, 1);
    assert.equal(posts, 2);
});
