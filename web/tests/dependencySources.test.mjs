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

test("管理员按生态编辑、排序和移除出口，保存仅提交来源和代理标识", async (t) => {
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
