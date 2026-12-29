import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { createRenderer, ssrContextKey, h } from "vue";
import { renderToString } from "vue/server-renderer";
import { setImmediate } from "node:timers/promises";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { default: Panel } = await vite.ssrLoadModule(
    "/src/components/TrustedBindingsPanel.vue",
);
const { finishAdminConfirmation } = await vite.ssrLoadModule(
    "/src/utils/adminConfirmation.ts",
);

const endpoint = "/api/admin/verification-bindings";
const row = {
    packageId: "web-sample",
    rule: "health",
    platform: "linux/arm64",
    phase: "verify",
    source: "BASELINE",
    protocol: "HTTP",
    activeRevision: 1,
    latestRevision: 1,
};
const operator = {
    ...row,
    packageId: "external",
    source: "OPERATOR",
    activeRevision: null,
    latestRevision: null,
};
const path = endpoint + "/" + row.packageId;
const fields = [
    {
        path: "/profile/http/port",
        label: "监听端口",
        group: "服务",
        type: "integer",
        minimum: 1,
        maximum: 65535,
    },
    {
        path: "/profile/http/groups/ready/0/path",
        label: "健康路径",
        group: "接口",
        type: "string",
    },
];
const original = {
    "/profile/http/port": 8111,
    "/profile/http/groups/ready/0/path": "/ready",
};
const modified = {
    "/profile/http/port": 8444,
    "/profile/http/groups/ready/0/path": "/up",
};
function detail(activeRevision = 1, latestRevision = 1, values = original) {
    const history = Array.from({ length: latestRevision }, (_, i) => ({
        revision: i + 1,
        createdAt: 1798560400000,
        author: "author",
        approvedBy: i < activeRevision ? "reviewer" : null,
        approvedAt: i < activeRevision ? 1798560500000 : null,
        restoredFrom: i === 2 ? 1 : null,
    })).reverse();
    return {
        packageId: row.packageId,
        activeRevision,
        latestRevision,
        history,
        fields,
        values,
    };
}

async function mount(t, responses, rows = [row, operator]) {
    const calls = [];
    const results = [rows, ...responses];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-Test", token: "csrf" },
            });
        const method = options.method ?? "GET";
        if (method !== "GET")
            assert.equal(options.headers.get("X-Test"), "csrf");
        calls.push([
            url,
            method,
            options.body ? JSON.parse(options.body) : undefined,
        ]);
        assert.ok(results.length, "Unexpected request " + url);
        const result = results.shift();
        return result instanceof Response
            ? result
            : Response.json({ data: result });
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
    const render = () =>
        renderToString(
            h({
                ...Panel,
                setup() {
                    return state;
                },
            }),
        );
    return { state, calls, render };
}

test("迁入模板按字段分组，未授权字段不展示或提交，范围校验后保存并审批", async (t) => {
    const { state, calls, render } = await mount(t, [
        detail(1, 1, { ...original, privateNote: "not-visible" }),
        detail(1, 2, modified),
        detail(2, 2, modified),
    ]);
    await state.open(operator);
    assert.equal(calls.length, 1);
    await state.open(row);
    const html = await render();
    assert.match(html, /监听端口/);
    assert.match(html, /健康路径/);
    assert.doesNotMatch(html, /not-visible/);
    state.draft.value["/profile/http/port"] = 65536;
    await state.save();
    assert.ok(state.problem.value);
    assert.equal(calls.length, 2);
    Object.assign(state.draft.value, modified);
    await state.save();
    assert.deepEqual(calls.at(-1), [
        path,
        "PUT",
        { revision: 1, values: modified },
    ]);
    assert.equal(state.dirty.value, false);
    assert.equal(state.changes.value.length, 2);
    assert.equal(state.rows.value[0].activeRevision, 1);
    const cancel = state.approve();
    finishAdminConfirmation(false);
    await cancel;
    assert.equal(calls.length, 3);
    const approval = state.approve();
    finishAdminConfirmation(true);
    await approval;
    assert.deepEqual(calls.at(-1), [path + "/2/approve", "POST", undefined]);
    assert.equal(state.rows.value[0].activeRevision, 2);
    assert.equal(state.changes.value.length, 0);
    assert.match(await render(), /reviewer/);
});

test("审批前读取生效版并对照，历史已审批版回滚为待审修订", async (t) => {
    const { state, calls } = await mount(t, [
        detail(1, 2, modified),
        detail(1, 2, original),
        detail(2, 2, modified),
        detail(2, 2, original),
        detail(2, 3, original),
    ]);
    await state.open(row);
    assert.deepEqual(calls.at(-1), [path + "?revision=1", "GET", undefined]);
    assert.equal(state.changes.value.length, 2);
    const approval = state.approve();
    finishAdminConfirmation(true);
    await approval;
    await state.open(row, 1);
    assert.deepEqual(calls.at(-1), [path + "?revision=1", "GET", undefined]);
    await state.approve();
    assert.equal(calls.length, 5);
    const restore = state.restore();
    finishAdminConfirmation(true);
    await restore;
    assert.deepEqual(calls.at(-1), [
        path + "/1/restore",
        "POST",
        { revision: 2 },
    ]);
    assert.equal(state.revision.value, 3);
    assert.equal(state.rows.value[0].activeRevision, 2);
    assert.equal(state.changes.value.length, 2);
});

test("保存冲突保留草稿，取消切换不会发出请求，确认后切换到另一套件", async (t) => {
    const second = { ...row, packageId: "alternate" };
    const { state, calls } = await mount(
        t,
        [
            detail(),
            Response.json({ msg: "untrusted-result" }, { status: 409 }),
            { ...detail(), packageId: second.packageId, values: modified },
        ],
        [row, second],
    );
    await state.open(row);
    state.draft.value["/profile/http/groups/ready/0/path"] = "/different";
    await state.save();
    assert.match(state.error.value, /刷新|重新载入/);
    assert.doesNotMatch(state.error.value, /untrusted-result/);
    assert.equal(
        state.draft.value["/profile/http/groups/ready/0/path"],
        "/different",
    );
    const cancelled = state.open(second);
    finishAdminConfirmation(false);
    await cancelled;
    assert.equal(state.dirty.value, true);
    assert.equal(calls.length, 3);
    const confirmed = state.open(second);
    finishAdminConfirmation(true);
    await confirmed;
    assert.deepEqual(calls.at(-1), [endpoint + "/alternate", "GET", undefined]);
    assert.equal(state.dirty.value, false);
    assert.equal(state.draft.value["/profile/http/groups/ready/0/path"], "/up");
});

test("管理员权限或参数校验失败时只显示错误摘要，保留修改供修正", async (t) => {
    const { state, calls, render } = await mount(t, [
        Response.json({ msg: "not-visible" }, { status: 403 }),
        detail(),
        Response.json(
            { msg: "not-visible", errorCode: "0010053" },
            { status: 400 },
        ),
    ]);
    await state.open(row);
    assert.match(state.error.value, /权限/);
    assert.equal(state.detail.value, undefined);
    await state.open(row);
    state.draft.value["/profile/http/groups/ready/0/path"] = "  ";
    await state.save();
    assert.equal(calls.length, 3);
    assert.match(state.problem.value, /健康路径/);
    state.draft.value["/profile/http/groups/ready/0/path"] = "/new";
    await state.save();
    assert.equal(state.dirty.value, true);
    assert.match(state.error.value, /相对路径/);
    assert.doesNotMatch(await render(), /not-visible/);
});

test("有待审改动时可从仍生效的已批准修订创建回滚草稿", async (t) => {
    const { state, calls } = await mount(t, [
        detail(1, 2, modified),
        detail(1, 2, original),
        detail(1, 2, original),
        detail(1, 3, original),
    ]);
    await state.open(row);
    await state.open(row, 1);
    assert.equal(state.canRestore.value, true);
    const restore = state.restore();
    finishAdminConfirmation(true);
    await restore;
    assert.deepEqual(calls.at(-1), [
        path + "/1/restore",
        "POST",
        { revision: 2 },
    ]);
    assert.equal(state.revision.value, 3);
    assert.equal(state.rows.value[0].activeRevision, 1);
    assert.equal(state.canApprove.value, true);
    assert.equal(state.changes.value.length, 0);
});
