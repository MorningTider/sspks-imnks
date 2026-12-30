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

const goRule = {
    template: "go",
    enabled: true,
    markers: [["go.mod"]],
    constraint: "*",
    preset: "",
};
function directory(rules = [goRule]) {
    return {
        revision: 2,
        rules,
        defaults: {
            go: {
                primary: "go",
                tools: ["go"],
                required: ["go"],
                executor: "shell",
                repository: "golang",
                markers: [["go.mod"]],
            },
            cmake: {
                primary: "gcc",
                tools: ["gcc", "clang", "cmake"],
                required: ["gcc", "cmake"],
                executor: "shell",
                repository: "gcc",
                markers: [["CMakeLists.txt"]],
            },
        },
        presets: ["custom"],
    };
}
test("调整内置模板时只改弹窗副本，原条目和其他规则在保存前不变", async (t) => {
    const initial = { ...goRule, template: "cmake", markers: [] };
    const current = directory([initial, goRule]);
    const editor = await panel("LanguageRuleDialog", {
        directory: current,
        template: "cmake",
    });
    assert.deepEqual(editor.conditional.value, ["clang"]);
    assert.equal(editor.draft.value.files, "CMakeLists.txt");
    assert.equal(editor.changed.value, false);
    editor.draft.value.constraint = ">=13";
    editor.draft.value.preset = "custom";
    assert.equal(editor.changed.value, true);
    assert.equal(current.rules[0].preset, "");
    let saved;
    intercept(t, (url, options) => {
        assert.equal(url, "/api/admin/toolchains/languages");
        saved = JSON.parse(options.body);
        return { ...current, revision: 3, rules: saved.rules };
    });
    await editor.save();
    assert.deepEqual(saved, {
        revision: 2,
        rules: [{ ...initial, constraint: ">=13", preset: "custom" }, goRule],
    });
    assert.equal(current.rules[0].constraint, "*");
});

test("内置标记逐组回显，移除部分保留其余，清空后恢复继承", async () => {
    const current = directory();
    current.defaults.go.markers = [["go.mod", "go.sum"], ["go.work"]];
    const editor = await panel("LanguageRuleDialog", {
        directory: current,
        template: "go",
    });
    assert.equal(editor.draft.value.files, "go.mod");
    assert.deepEqual(editor.editedRule().markers, [["go.mod"]]);
    editor.draft.value.files = "";
    assert.deepEqual(editor.editedRule().markers, []);
    const inherited = await panel("LanguageRuleDialog", {
        directory: { ...current, rules: [] },
        template: "go",
    });
    assert.equal(inherited.draft.value.files, "go.mod go.sum\ngo.work");
    assert.deepEqual(inherited.editedRule().markers, []);
    inherited.draft.value.files = "go.work";
    assert.deepEqual(inherited.editedRule().markers, [["go.work"]]);
});

test("扩展工具支持多组标记及同组文件，独立提交并保留其他规则", async (t) => {
    let saved;
    intercept(t, (url, options) => {
        assert.equal(url, "/api/admin/toolchains/languages");
        assert.equal(options.method, "PUT");
        saved = JSON.parse(options.body);
        return { ...directory(saved.rules), revision: 3 };
    });
    const editor = await panel("LanguageRuleDialog", {
        directory: directory(),
        template: "",
    });
    const added = editor.draft.value;
    added.tool = "crystal";
    added.preset = "custom";
    added.files = "shard.yml \n";
    assert.equal(added.files, "shard.yml \n");
    added.files = "shard.yml shard.lock\n*.cr";
    await editor.save();
    assert.deepEqual(saved, {
        revision: 2,
        rules: [
            goRule,
            {
                template: "custom:crystal:long",
                enabled: true,
                markers: [["shard.yml", "shard.lock"], ["*.cr"]],
                constraint: "*",
                preset: "custom",
            },
        ],
    });
});

test("无预设、非法标记、重复工具均不发起保存，过期修订保留输入", async (t) => {
    const zig = {
        ...goRule,
        template: "custom:zig:version",
        markers: [["build.zig"]],
        preset: "custom",
    };
    const editor = await panel("LanguageRuleDialog", {
        directory: directory([zig]),
        template: "",
    });
    const form = editor.draft.value;
    let requests = 0;
    t.mock.method(globalThis, "fetch", async (url) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-Test", token: "fixture" },
            });
        requests++;
        return Response.json(
            { msg: "语言规则已更新，请重新加载。", errorCode: "0040132" },
            { status: 409 },
        );
    });
    Object.assign(form, { tool: "example", files: "project.config" });
    await editor.save();
    assert.match(editor.error.value, /预设/);
    form.preset = "custom";
    form.files = "../file";
    await editor.save();
    assert.match(editor.error.value, /标记/);
    Object.assign(form, { tool: "zig", probe: "version", files: "build.zig" });
    await editor.save();
    assert.match(editor.error.value, /已存在|已添加/);
    assert.equal(requests, 0);
    form.tool = "other";
    await editor.save();
    assert.equal(requests, 1);
    assert.match(editor.error.value, /重新加载/);
    assert.equal(form.files, "build.zig");
    assert.equal(form.tool, "other");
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
