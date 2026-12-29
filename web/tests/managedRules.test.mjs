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

async function panel(name, props = {}) {
    const { default: component } = await vite.ssrLoadModule(
        "/src/components/" + name + ".vue",
    );
    let state;
    await renderToString(
        h(
            {
                ...component,
                setup(props, context) {
                    state = component.setup(props, context);
                    return state;
                },
            },
            props,
        ),
    );
    return state;
}

function intercept(t, handler) {
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF-TOKEN", token: "fixture" },
            });
        return Response.json({ data: handler(url, options) });
    });
}

test("语言规则支持多行标记和同组多个文件，保存后不产生未提交改动", async (t) => {
    const initial = {
        template: "go",
        enabled: true,
        markers: [["go.mod"]],
        constraint: "*",
        preset: "",
    };
    let saved;
    intercept(t, (url, options) => {
        assert.equal(url, "/api/admin/toolchains/languages");
        if (options.method === "PUT") saved = JSON.parse(options.body);
        const rules = saved?.rules ?? [initial];
        return {
            revision: saved ? 3 : 2,
            rules,
            defaults: {},
            presets: ["custom"],
        };
    });
    const state = await panel("LanguageRulesPanel");
    await state.sync();
    assert.equal(state.dirty.value, false);
    state.tool.value = "crystal";
    state.add();
    const added = state.draft.value[1];
    added.preset = "custom";
    added.files = "shard.yml \n";
    assert.equal(added.files, "shard.yml \n");
    added.files = "shard.yml shard.lock\n*.cr";
    assert.equal(state.dirty.value, true);
    await state.sync(true);
    assert.deepEqual(saved, {
        revision: 2,
        rules: [
            initial,
            {
                template: "custom:crystal:long",
                enabled: true,
                markers: [["shard.yml", "shard.lock"], ["*.cr"]],
                constraint: "*",
                preset: "custom",
            },
        ],
    });
    assert.equal(state.dirty.value, false);
    assert.equal(state.draft.value[1].files, added.files);
});

test("只组合已审批的不同模块，按选定顺序提交精确版本，返回草稿", async (t) => {
    let refs;
    intercept(t, (url, options) => {
        assert.equal(url, "/api/admin/verification-templates/compose");
        refs = JSON.parse(options.body);
        return { modules: refs, required: ["process", "files"] };
    });
    const state = await panel("AcceptanceTemplatesPanel", {
        projectId: "test",
        artifact: null,
        disabled: false,
    });
    state.entries.value = [
        { id: "a", revision: 1, approvedBy: "tester" },
        { id: "a", revision: 2, approvedBy: "tester" },
        { id: "b", revision: 1, approvedBy: "tester" },
        { id: "c", revision: 1 },
        { id: "d", revision: 2, approvedBy: "tester", composite: true },
        { id: "d", revision: 1, approvedBy: "tester", composite: false },
    ];
    assert.deepEqual(
        state.choices.value
            .filter((item) => item.id === "d")
            .map((item) => item.revision),
        [1],
    );
    state.addModule({ target: { value: "d/2" } });
    assert.equal(state.picked.value.length, 0);
    state.entries.value = state.entries.value.filter((item) => item.id !== "d");
    for (const value of ["c/1", "b/1", "a/2", "a/1"])
        state.addModule({ target: { value } });
    assert.equal(state.choices.value.length, 0);
    await state.compose();
    assert.deepEqual(refs, [
        { id: "b", revision: 1 },
        { id: "a", revision: 2 },
    ]);
    assert.deepEqual(JSON.parse(state.policy.value).modules, refs);
    assert.equal(state.changed.value, true);
    assert.equal(state.selected.value, undefined);
});
