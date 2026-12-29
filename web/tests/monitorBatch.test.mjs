import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { createServer } from "vite";
import { fileURLToPath } from "node:url";
import { renderToString } from "vue/server-renderer";
import { h } from "vue";

const sample = {
    name: "Line",
    repository: "https://github.com/org/app",
    minute: 25,
    source: "RELEASE",
};
const other = {
    name: "Other",
    repository: "https://code.example.org/group/team/Other.git",
    source: "BRANCH",
    prefix: "develop",
    minute: 37,
};
const path = "/api/admin/upstream/projects";

async function setup(t, results = []) {
    const vite = await createServer({
        root: fileURLToPath(new URL("../", import.meta.url)),
        server: { middlewareMode: true, hmr: false, watch: null, ws: false },
        optimizeDeps: { noDiscovery: true },
    });
    t.after(() => vite.close());
    const { default: component } = await vite.ssrLoadModule(
        "/src/components/MonitorBatch.vue",
    );
    let state;
    const form = {
        ...component,
        setup(props, ctx) {
            return (state ??= component.setup(props, ctx));
        },
    };
    const render = () => renderToString(h(form));
    await render();
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, opts) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "fixture" },
            });
        if (opts.method === "POST")
            assert.equal(opts.headers.get("X-CSRF"), "fixture");
        calls.push([
            url,
            opts.method || "GET",
            opts.body && JSON.parse(opts.body),
        ]);
        const next = results.shift();
        return next instanceof Response ? next : Response.json({ data: next });
    });
    return { state, calls, render };
}

test("清单全量校验，阻止凭据、未知字段、空清单和越界时间，不触发请求", async (t) => {
    const { state, calls } = await setup(t);
    for (const invalid of [
        [],
        [null],
        Array(51).fill(sample),
        ...[
            { minute: 60 },
            { minute: null },
            { source: "BRANCH" },
            { repository: "http://code.example/a/b" },
            { repository: "https://user@code.example/a/b" },
            { repository: "https://code.example/x/y?query" },
            { repository: "https://code.example/a/../b" },
            { repository: "https://code.example:80000/a/b" },
            { command: "unexpected" },
            { assetPattern: "a.spk", source: "BRANCH", prefix: "main" },
        ].map((x) => [sample, { ...sample, ...x }]),
    ]) {
        state.content.value = JSON.stringify(invalid);
        await state.preview();
        assert.ok(state.error.value);
        assert.equal(state.rows.value.length, 0);
    }
    assert.equal(calls.length, 0);
});

test("重跑跳过既有项目和清单重复项，新仓库先登记再按固定提交分析，不触发发布", async (t) => {
    const sha = "a".repeat(40);
    const { state, calls, render } = await setup(t, [
        [{ repository: "https://github.com/ORG/APP.git" }],
        { ...other, id: "new" },
        { commitSha: sha, ref: "v1" },
        { commitSha: sha, templates: ["go"] },
    ]);
    state.content.value = JSON.stringify([sample, other, other]);
    await state.preview();
    assert.equal(calls.length, 1);
    assert.match(await render(), /已接入/);
    await Promise.all([state.apply(), state.apply()]);
    assert.deepEqual(calls, [
        [path, "GET", undefined],
        [path + "/monitor", "POST", other],
        [path + "/new/candidate", "POST", undefined],
        [path + "/new/analysis?commitSha=" + sha, "POST", undefined],
    ]);
    assert.match(await render(), /已分析/);
    assert.match(await render(), /v1/);
});

test("候选检测失败保留已登记状态，重试不重建，不能误认其他提交", async (t) => {
    const { state, calls, render } = await setup(t, [
        [],
        { ...sample, id: "saved" },
        Response.json({ msg: "timeout" }, { status: 503 }),
        { commitSha: "b".repeat(40) },
        { commitSha: "a".repeat(40) },
    ]);
    state.content.value = JSON.stringify([sample]);
    await state.preview();
    await state.apply();
    assert.match(await render(), /timeout/);
    await state.apply();
    assert.match(await render(), /提交已变化/);
    assert.equal(calls.filter(([url]) => url === path + "/monitor").length, 1);
});

test("示例清单均可预览，未确认前不写入", async (t) => {
    const { state, calls } = await setup(t, [[]]);
    state.content.value = await readFile(
        new URL(
            "../../examples/upstream-monitors/initial-monitors.json",
            import.meta.url,
        ),
        "utf8",
    );
    await state.preview();
    assert.equal(state.rows.value.length, 2);
    for (const row of state.rows.value)
        assert.equal(
            new URL(row.draft.repository).hostname.endsWith(".example.org"),
            true,
        );
    assert.deepEqual(calls, [[path, "GET", undefined]]);
});
