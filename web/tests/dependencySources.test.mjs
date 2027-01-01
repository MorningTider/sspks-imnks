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
    assert.match(await render(), /默认源统计可能包含/);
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
    assert.doesNotMatch(await render(), /默认源统计可能包含/);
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

const publicSeed = {
    id: "first",
    ecosystem: "npm",
    kind: "DOMESTIC",
    base: "https://mirror.example/group",
    enabled: true,
    builtin: true,
    credential: false,
};
const defaultSeed = {
    ...publicSeed,
    id: "@official",
    kind: "OFFICIAL",
    base: "https://managed.example/root",
};

test("默认源按生态管理，改址后不再标作官方源，停用后不得重新隐式选用", async (t) => {
    const { state, render, calls } = await mount(t);
    state.current.value = { ...data, defaults: [defaultSeed] };
    state.add();
    state.add();
    assert.equal(state.routes.value[1].source, "@official");
    const html = await render();
    assert.match(html, /默认源.*managed.example\/root/s);
    assert.doesNotMatch(html, /官方源 · registry.npmjs.org/);
    state.current.value.defaults = [{ ...defaultSeed, ecosystem: "go" }];
    assert.match(state.validation.value, /撤销|停用/);
    state.remove(1);
    assert.equal(state.validation.value, "");
    state.remove(0);
    assert.match(state.validation.value, /默认源/);
    await state.checkRoutes();
    await state.sync(true);
    assert.deepEqual(calls, []);
    state.add();
    state.add();
    assert.equal(state.routes.value[1].source, "private");
});

test("默认源同名跨生态可用，不能与其他镜像同址，默认标识和类型不可伪造", async () => {
    const { repositoryIssue } = await vite.ssrLoadModule(
        "/src/utils/dependencyCatalog.ts",
    );
    const other = { ...defaultSeed, ecosystem: "tool-npm" };
    assert.equal(repositoryIssue(defaultSeed, [other]), "");
    assert.equal(
        repositoryIssue(defaultSeed, [other, defaultSeed], "@official"),
        "",
    );
    assert.match(
        repositoryIssue({ ...defaultSeed, base: publicSeed.base }, [
            publicSeed,
        ]),
        /地址/,
    );
    assert.ok(repositoryIssue({ ...publicSeed, id: "@official" }, []));
    assert.ok(repositoryIssue({ ...defaultSeed, builtin: false }, []));
    assert.ok(repositoryIssue({ ...defaultSeed, credential: true }, []));
    assert.ok(repositoryIssue({ ...defaultSeed, id: "custom" }, []));
});

test("同名默认源发生改址时保留旧草稿并提示冲突", async (t) => {
    const { state } = await mount(t);
    state.current.value = { ...data, defaults: [defaultSeed] };
    state.add("@official");
    state.refreshDirectory({
        ...data,
        catalog: "b".repeat(64),
        defaults: [{ ...defaultSeed, base: "https://changed.example" }],
    });
    assert.equal(state.conflicted.value, true);
    assert.equal(state.current.value.defaults[0].base, defaultSeed.base);
    assert.equal(state.routes.value[0].source, "@official");
});

async function mountCatalog(t, initial, dirty = false) {
    const Dialog = (
        await vite.ssrLoadModule("/src/components/DependencyCatalogDialog.vue")
    ).default;
    const confirm = await vite.ssrLoadModule("/src/utils/adminConfirmation.ts");
    const calls = [];
    const catalog = {
        revision: 3,
        managed: true,
        format: 2,
        policyRevision: data.revision,
        catalog: data.catalog,
        repositories: [
            publicSeed,
            defaultSeed,
            { ...defaultSeed, ecosystem: "go" },
        ],
        groups: [],
        ...initial,
    };
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-Test", token: "csrf" },
            });
        assert.equal(url, path + "/catalog");
        if (!options.method) return Response.json({ data: catalog });
        assert.equal(options.method, "PUT");
        assert.equal(options.headers.get("X-Test"), "csrf");
        const input = JSON.parse(options.body);
        calls.push(input);
        return Response.json({
            data: {
                ...input,
                revision: input.revision + 1,
                catalog: "b".repeat(64),
                policyRevision:
                    input.policyRevision +
                    Number(
                        JSON.stringify(input.groups) !==
                            JSON.stringify(catalog.groups),
                    ),
            },
        });
    });
    let state;
    const app = createRenderer({
        createComment: () => ({}),
        insert() {},
        remove() {},
    }).createApp({
        setup(_, ctx) {
            state = Dialog.setup(
                {
                    directory: { ...data, groups: catalog.groups },
                    draft: dirty
                        ? [
                              {
                                  ecosystem: "npm",
                                  routes: [{ source: "first", proxy: "corp" }],
                              },
                          ]
                        : catalog.groups,
                },
                ctx,
            );
            return () => null;
        },
    });
    app.provide(ssrContextKey, { modules: new Set() });
    t.after(() => app.unmount());
    app.mount({});
    await state.open("npm");
    return { state, calls, confirm };
}
const savedGroups = [
    {
        ecosystem: "npm",
        routes: [
            { source: "first", proxy: "@direct" },
            { source: "@official", proxy: "corp" },
            { source: "first", proxy: "corp" },
        ],
    },
    { ecosystem: "go", routes: [{ source: "@official", proxy: "@inherit" }] },
];

test("在用预置源改址需确认，保存后保留所有优先级、代理和其他生态的默认源", async (t) => {
    const { state, calls, confirm } = await mountCatalog(t, {
        groups: savedGroups,
    });
    state.begin(publicSeed);
    assert.ok(state.editing.value);
    state.editing.value.base = "https://updated.example/new";
    let pending = state.save();
    assert.equal(calls.length, 0);
    confirm.finishAdminConfirmation(false);
    await pending;
    assert.equal(calls.length, 0);
    pending = state.save();
    confirm.finishAdminConfirmation(true);
    await pending;
    assert.equal(calls.length, 1);
    assert.equal(calls[0].policyRevision, 1);
    assert.equal(calls[0].repositories[0].base, "https://updated.example/new");
    assert.deepEqual(calls[0].groups, savedGroups);
    state.begin(defaultSeed);
    state.editing.value.base = "https://new-default.example/new";
    pending = state.save();
    confirm.finishAdminConfirmation(true);
    await pending;
    assert.equal(
        calls[1].repositories[1].base,
        "https://new-default.example/new",
    );
    assert.deepEqual(calls[1].repositories[2], {
        ...defaultSeed,
        ecosystem: "go",
    });
});

test("只修改在用源认证时确认实际变化，保留出口和代理", async (t) => {
    const { state, calls, confirm } = await mountCatalog(t, {
        groups: savedGroups,
    });
    state.begin(publicSeed);
    state.editing.value.kind = "PRIVATE";
    state.editing.value.credential = true;
    const pending = state.save();
    const message = confirm.pendingConfirmation.value?.message;
    confirm.finishAdminConfirmation(true);
    await pending;
    assert.match(message, /启用 Worker 认证/);
    assert.doesNotMatch(message, /地址将从/);
    assert.deepEqual(calls[0].groups, savedGroups);
    assert.equal(calls[0].repositories[0].credential, true);
});

test("停用与删除在用预置源同步移除该源全部出口，最后一个可用源受保护", async (t) => {
    const { state, calls, confirm } = await mountCatalog(t, {
        groups: savedGroups,
    });
    const pending = state.toggle(publicSeed);
    assert.equal(calls.length, 0);
    confirm.finishAdminConfirmation(true);
    await pending;
    assert.equal(calls[0].repositories[0].enabled, false);
    assert.deepEqual(calls[0].groups, [
        { ecosystem: "npm", routes: [savedGroups[0].routes[1]] },
        savedGroups[1],
    ]);
    await state.remove(defaultSeed);
    assert.match(state.issue.value, /备用|至少/);
    assert.equal(calls.length, 1);
    const remove = state.remove(state.value.value.repositories[0]);
    confirm.finishAdminConfirmation(true);
    await remove;
    assert.equal(calls[1].policyRevision, 2);
    assert.equal(calls[1].repositories.length, 2);
});

test("默认源删除只影响本生态，可按协议重新添加，未提交出口草稿不得被覆盖", async (t) => {
    const { state, calls, confirm } = await mountCatalog(t, {
        groups: savedGroups,
    });
    const pending = state.remove(defaultSeed);
    confirm.finishAdminConfirmation(true);
    await pending;
    assert.equal(calls.length, 1);
    assert.deepEqual(calls[0].repositories, [
        publicSeed,
        { ...defaultSeed, ecosystem: "go" },
    ]);
    assert.deepEqual(calls[0].groups[0].routes, [
        savedGroups[0].routes[0],
        savedGroups[0].routes[2],
    ]);
    state.restoreDefault();
    assert.equal(state.editing.value.base, "https://registry.npmjs.org");
    await state.save();
    assert.deepEqual(calls[1].repositories.at(-1), {
        ...defaultSeed,
        base: "https://registry.npmjs.org",
    });
});

test("出口草稿中的源受保护，旧版目录不能编辑内置项", async (t) => {
    const { state, calls } = await mountCatalog(t, {}, true);
    state.begin(publicSeed);
    assert.equal(state.editing.value, undefined);
    await state.toggle(publicSeed);
    assert.equal(calls.length, 0);
    state.value.value.format = undefined;
    state.begin(defaultSeed);
    assert.equal(state.editing.value, undefined);
});

test("NuGet 文件默认跟随 V3 的改址，禁用无法分辨目标的默认源探测，独立设置后可探测", async (t) => {
    const { state, render, calls } = await mount(t);
    const host = "api.nuget.org";
    const inherited = {
        ...defaultSeed,
        ecosystem: "nuget",
        base: "https://nuget.example/redirected",
    };
    const files = {
        ...defaultSeed,
        ecosystem: "nuget-files",
        base: "https://" + host + "/v3-flatcontainer",
    };
    state.current.value = {
        ...data,
        ecosystems: [
            { id: "nuget", label: "V3", origin: host, prefix: "" },
            {
                id: "nuget-files",
                label: "NuGet 文件",
                origin: host,
                prefix: "/v3-flatcontainer",
            },
        ],
        defaults: [inherited, files],
    };
    state.active.value = "nuget-files";
    assert.ok(state.inheritNuget.value);
    const content = await render();
    assert.match(content, /沿用 NuGet V3/);
    assert.match(content, /nuget.example\/redirected/);
    assert.match(content, /独立出口/);
    assert.doesNotMatch(content, /api.nuget.org\/v3-flatcontainer/);
    await state.checkRoutes();
    assert.equal(calls.length, 0);
    state.add("@official");
    assert.equal(state.inheritNuget.value, false);
    assert.match(await render(), /api.nuget.org\/v3-flatcontainer/);
    state.remove(0);
    state.current.value.defaults[1].base = "https://files.example/v3";
    assert.equal(state.inheritNuget.value, false);
    assert.match(await render(), /files.example\/v3/);
});
