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
        return reply(url, method);
    });
    return calls;
}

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
