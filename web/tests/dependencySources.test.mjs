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
    state.active.value = "go";
    assert.match(await render(), /go-only/);
    state.current.value.activity = null;
    assert.match(await render(), /暂无.*Worker/);
    state.current.value.activity = undefined;
    assert.match(await render(), /暂无.*Worker/);
});
