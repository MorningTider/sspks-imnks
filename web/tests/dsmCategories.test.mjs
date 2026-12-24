import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { default: Editor } = await vite.ssrLoadModule(
    "/src/components/DsmCategoryEditor.vue",
);

async function mount(t, respond) {
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf") {
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        }
        assert.equal(url, "/api/admin/packages/first/dsm-categories");
        if (options.method === "PUT") {
            assert.equal(options.headers.get("X-CSRF"), "test");
            assert.equal(
                options.headers.get("Content-Type"),
                "application/json",
            );
            return respond(JSON.parse(options.body));
        }
        return respond();
    });
    let state;
    const component = {
        ...Editor,
        setup(props, context) {
            state ??= Editor.setup(props, context);
            return state;
        },
    };
    const render = () => renderToString(h(component, { artifactId: "first" }));
    await render();
    await state.load();
    return { state, render };
}

function options() {
    return Response.json({
        data: [
            { id: "multimedia", name: "多媒体", selected: true },
            { id: "productivity", name: "工作效率", selected: false },
        ],
    });
}

test("DSM 分类由服务端提供，支持多选、保存和清空", async (t) => {
    const writes = [];
    const { state, render } = await mount(t, (ids) => {
        if (!ids) return options();
        writes.push(ids);
        return Response.json({ data: null });
    });
    assert.deepEqual(state.selected.value, ["multimedia"]);
    assert.match(await render(), /工作效率/);
    await state.save();
    state.selected.value.push("productivity");
    await state.save();
    assert.match(await render(), /已保存/);
    state.selected.value = [];
    state.resetFeedback();
    assert.match(await render(), /将清除/);
    await state.save();
    assert.deepEqual(writes, [["multimedia", "productivity"], []]);
    assert.equal(state.changed.value, false);
});

test("加载失败不允许误清空，保存失败保留待重试的选择", async (t) => {
    let retry = false;
    const { state, render } = await mount(t, (ids) => {
        if (!retry || ids)
            return Response.json({ msg: "请求被拒绝" }, { status: 403 });
        return options();
    });
    assert.match(await render(), /重新读取/);
    assert.doesNotMatch(await render(), /保存 DSM 分类/);
    retry = true;
    await state.load();
    state.selected.value = ["productivity"];
    await state.save();
    assert.match(await render(), /请求被拒绝/);
    assert.deepEqual(state.selected.value, ["productivity"]);
    assert.equal(state.changed.value, true);
});
