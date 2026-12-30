import { after, test } from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";

const server = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const confirmation = await server.ssrLoadModule(
    "/src/utils/adminConfirmation.ts",
);

async function mount(file, props = {}) {
    const { default: component } = await server.ssrLoadModule(
        "/src/" + file + ".vue",
    );
    let state;
    const wrapper = {
        ...component,
        setup(p, context) {
            state ??= component.setup(p, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}

const resource = {
    id: "source+1",
    name: "存档测试",
    type: "UPLOAD",
    location: { artifactId: "gone" },
    revision: 2,
    revisionId: "rev+2",
    updatedAt: 1700000000000,
    archived: false,
};
const path = "/api/admin/upstream/resources";
function api(t, reply) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        const method = options.method ?? "GET";
        if (method !== "GET")
            assert.equal(options.headers.get("X-CSRF"), "test");
        calls.push({ url, method });
        return reply(url, method, options.body);
    });
    return calls;
}

const release = {
    ...resource,
    name: "工具包",
    type: "RELEASE",
    location: {
        repository: "https://github.com/example/tool",
        suffix: "-amd64.spk",
        tag: "v1.2.0",
        sha256: "b".repeat(64),
    },
};
const tracked = {
    ...release,
    location: {
        ...release.location,
        trackLatest: true,
        tagPrefix: "v",
        packageId: "sample-tool",
        packageVersion: "1.2.0-1",
    },
    tracking: { checkedAt: 1700000000000, error: null },
};

test("Release 默认固定，启用跟踪只提交匹配条件，切回固定不提交前缀", async (t) => {
    const bodies = [];
    api(t, (_url, _method, body) => {
        bodies.push(JSON.parse(body));
        return Response.json({ data: bodies.length === 1 ? tracked : release });
    });
    const { state, render } = await mount("pages/UpstreamResourcesPage");
    state.edit(release);
    const fixed = await render();
    assert.match(fixed, /发行标签/);
    assert.match(fixed, /文件 SHA-256/);
    assert.doesNotMatch(fixed, /标签前缀/);
    state.location.value.trackLatest = true;
    state.location.value.tagPrefix = "v";
    const automatic = await render();
    assert.match(automatic, /每小时/);
    assert.match(automatic, /标签前缀/);
    assert.doesNotMatch(automatic, /发行标签|文件 SHA-256/);
    await state.save();
    assert.deepEqual(bodies[0].location, {
        repository: release.location.repository,
        suffix: release.location.suffix,
        trackLatest: true,
        tagPrefix: "v",
    });
    assert.equal(bodies[0].previousRevisionId, release.revisionId);
    state.edit(tracked);
    assert.match(await render(), /v1\.2/);
    state.location.value.trackLatest = false;
    await state.save();
    assert.deepEqual(bodies[1].location, release.location);
    state.edit(resource);
    assert.doesNotMatch(await render(), /自动跟踪|标签前缀/);
});

test("新建跟踪资源可省略标签前缀，匹配失败后保留表单供调整", async (t) => {
    const draft = {
        repository: "https://git.example.org/team/agent",
        suffix: "-arm64.spk",
        trackLatest: true,
    };
    const submissions = [];
    api(t, (_url, method, body) => {
        if (method === "GET") return Response.json({ data: [] });
        submissions.push(JSON.parse(body));
        return Response.json({ msg: "无法唯一匹配附件" }, { status: 400 });
    });
    const { state } = await mount("pages/UpstreamResourcesPage");
    state.addResource();
    state.type.value = "RELEASE";
    state.resetType();
    state.name.value = "后台服务";
    state.location.value = { ...draft };
    await state.save();
    assert.deepEqual(submissions, [
        {
            name: "后台服务",
            type: "RELEASE",
            location: { ...draft, tagPrefix: null },
        },
    ]);
    assert.equal(state.editor.value, true);
    assert.equal(state.saving.value, false);
    assert.match(state.editError.value, /无法唯一匹配/);
    assert.equal(state.location.value.suffix, draft.suffix);
});

test("跟踪成功、失败和归档状态可区分，选择器不发起检查", async () => {
    const table = "components/UpstreamResourceTable";
    const library = await mount(table);
    library.state.items.value = [
        tracked,
        { ...release, id: "fixed" },
        { ...tracked, id: "archived", archived: true },
        {
            ...tracked,
            id: "other",
            location: {
                ...tracked.location,
                repository: "https://git.example.org/group/other",
                suffix: "-arm64.spk",
                tagPrefix: null,
                tag: "2.3.1",
            },
            tracking: {
                checkedAt: tracked.tracking.checkedAt,
                error: "附件已替换",
            },
        },
    ];
    const html = await library.render();
    assert.match(html, /2023-11-15 06:13:20/);
    assert.match(html, /附件已替换/);
    assert.match(html, /sample-tool\s+1\.2\.0-1/);
    assert.match(html, /2\.3\.1/);
    assert.match(html, /固定标签/);
    assert.equal(html.match(/立即检查/g)?.length, 2);
    const picker = await mount(table, { picker: true });
    picker.state.items.value = [tracked];
    const selection = await picker.render();
    assert.match(selection, /自动跟踪/);
    assert.doesNotMatch(selection, /立即检查/);
});

test("手动检查携带修订且阻止重复提交，区分新版本、无变化、失败与冲突", async (t) => {
    const next = {
        ...tracked,
        revision: 3,
        revisionId: "rev+3",
        location: {
            ...tracked.location,
            tag: "v1.3.0",
            packageVersion: "1.3.0-1",
        },
    };
    const replies = [
        Response.json({ data: next }),
        Response.json({ data: next }),
        Response.json({ data: { ...next, tracking: { error: "核验失败" } } }),
        Response.json(
            { errorCode: "0030072", msg: "资源已更新" },
            { status: 409 },
        ),
    ];
    const calls = api(t, () => replies.shift());
    const { state } = await mount("pages/UpstreamResourcesPage");
    await Promise.all([state.checkNow(tracked), state.checkNow(tracked)]);
    assert.deepEqual(calls, [
        { method: "POST", url: path + "/source%2B1/refresh?revision=rev%2B2" },
    ]);
    assert.match(state.notice.value, /v1\.3/);
    await state.checkNow(next);
    assert.match(state.notice.value, /没有新版本/);
    await state.checkNow(next);
    assert.match(state.error.value, /核验失败/);
    assert.equal(state.notice.value, "");
    await state.checkNow(next);
    assert.match(state.error.value, /资源已更新/);
    assert.equal(calls.length, 4);
    assert.equal(state.refresh.value, 4);
    assert.equal(state.changing.value, false);
});

test("跟踪条件保存冲突时保留输入，重新读取列表，不会悄悄重试", async (t) => {
    const calls = api(t, () =>
        Response.json(
            { errorCode: "0030072", msg: "资源已更新" },
            { status: 409 },
        ),
    );
    const { state } = await mount("pages/UpstreamResourcesPage");
    state.edit(tracked);
    state.location.value.tagPrefix = "r-";
    await state.save();
    assert.equal(state.editor.value, true);
    assert.equal(state.location.value.tagPrefix, "r-");
    assert.match(state.editError.value, /资源已更新/);
    assert.equal(state.refresh.value, 1);
    assert.equal(calls.length, 1);
});

test("资源库允许删除普通和已归档资源，流水线选择器仅能选择", async () => {
    const table = "components/UpstreamResourceTable";
    const library = await mount(table);
    library.state.items.value = [
        resource,
        { ...resource, id: "source-2", archived: true },
    ];
    const html = await library.render();
    assert.equal(html.match(/>\s*删除\s*</g)?.length, 2);
    assert.equal(html.match(/>\s*归档\s*</g)?.length, 1);
    const picker = await mount(table, { picker: true });
    picker.state.items.value = [resource];
    const selection = await picker.render();
    assert.match(selection, /选择/);
    assert.doesNotMatch(selection, />\s*(删除|归档|编辑)\s*</);
});

test("删除前显示范围，取消与重复操作不发请求，确认后带当前修订并刷新", async (t) => {
    const calls = api(t, () => Response.json({ data: null }));
    const { state } = await mount("pages/UpstreamResourcesPage");
    const canceled = state.remove(resource);
    assert.match(
        confirmation.pendingConfirmation.value.message,
        /存档测试.*所有修订.*不会删除.*安装包/,
    );
    confirmation.finishAdminConfirmation(false);
    await canceled;
    assert.equal(calls.length, 0);
    const removed = state.remove(resource);
    confirmation.finishAdminConfirmation(true);
    await Promise.all([removed, state.remove(resource)]);
    assert.deepEqual(calls, [
        { method: "DELETE", url: path + "/source%2B1?revision=rev%2B2" },
    ]);
    assert.equal(state.refresh.value, 1);
    assert.match(state.notice.value, /已删除/);
});

test("被引用时保留资源并显示拒绝原因，修订变化后刷新但不自动重试", async (t) => {
    let errorCode = "0030107";
    const calls = api(t, () =>
        Response.json({ errorCode, msg: "资源仍被引用" }, { status: 409 }),
    );
    const { state } = await mount("pages/UpstreamResourcesPage");
    const denied = state.remove(resource);
    confirmation.finishAdminConfirmation(true);
    await denied;
    assert.match(state.error.value, /引用/);
    assert.equal(state.notice.value, "");
    assert.equal(state.refresh.value, 0);
    errorCode = "0030072";
    const stale = state.remove(resource);
    confirmation.finishAdminConfirmation(true);
    await stale;
    assert.equal(state.refresh.value, 1);
    assert.equal(calls.length, 2);
});

test("删除本页最后一条记录后回到有效页", async (t) => {
    const calls = api(t, (url) =>
        Response.json({
            data: {
                page: Number(
                    new URL(url, "https://example.invalid").searchParams.get(
                        "page",
                    ),
                ),
                pageSize: 20,
                total: 20,
                items: url.includes("page=1") ? [resource] : [],
            },
        }),
    );
    const { state } = await mount("components/UpstreamResourceTable");
    await state.load(2);
    assert.equal(calls.length, 2);
    assert.equal(state.page.value, 1);
    assert.equal(state.items.value[0].name, resource.name);
});

test("已失效的安装包可重新选择或上传，未校验成功不得保存旧标识", async (t) => {
    const calls = api(t, () =>
        Response.json(
            { errorCode: "0010003", msg: "安装包不存在" },
            { status: 404 },
        ),
    );
    const { render } = await mount("components/WorkflowSpkInput", {
        modelValue: "gone",
    });
    await new Promise((resolve) => setImmediate(resolve));
    const html = await render();
    assert.match(html, /重新选择/);
    assert.match(html, /上传 SPK/);
    assert.match(html, /查找已有版本/);
    const { state } = await mount("pages/UpstreamResourcesPage");
    state.edit(resource);
    await state.save();
    assert.equal(
        calls.some((call) => call.method !== "GET"),
        false,
    );
});

test("读取失败可重试，不能误报安装包已删除，后到的旧响应不能替换新版本", async (t) => {
    const old = Promise.withResolvers();
    const replacement = {
        id: "b-2",
        package_id: "alt-example",
        version: "1.2-1",
        arch: "armv8",
    };
    let retrying = false;
    api(t, (url) => {
        if (url.endsWith("/" + replacement.id))
            return Response.json({ data: replacement });
        if (retrying) return old.promise;
        return Response.json({ msg: "暂时无法读取" }, { status: 503 });
    });
    const { state, render } = await mount("components/WorkflowSpkInput", {
        modelValue: "a-1",
    });
    await new Promise((resolve) => setImmediate(resolve));
    const html = await render();
    assert.match(html, /暂时无法读取/);
    assert.match(html, /重新读取/);
    assert.doesNotMatch(html, /已不存在/);
    retrying = true;
    const pending = state.retry();
    await state.inspectArtifact(replacement.id);
    old.resolve(Response.json({ errorCode: "0010003" }, { status: 404 }));
    await pending;
    assert.equal(state.selected.value.id, replacement.id);
    assert.equal(state.missing.value, false);
    assert.equal(state.selectionError.value, "");
});
