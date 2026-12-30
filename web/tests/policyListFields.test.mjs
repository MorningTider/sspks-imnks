import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import { acceptanceError, defaultPolicy } from "../src/utils/acceptance.ts";
import { policyProblem } from "../src/utils/autoAcceptance.ts";
import { parseInputs } from "../src/utils/containerRecipes.ts";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());

async function fields(name, props, edit) {
    const { default: component } = await vite.ssrLoadModule(
        "/src/components/" + name + ".vue",
    );
    const wrapped = {
        ...component,
        setup(p, context) {
            const fields = component.setup(p, context);
            edit?.(fields);
            return fields;
        },
    };
    const html = await renderToString(h(wrapped, props));
    assert.doesNotMatch(html, /<textarea/);
    return html;
}

test("升级规则逐项回显。保留端口数字、旧逗号和状态码范围，清空路径同步清除保护开关", async () => {
    const modelValue = {
        healthPort: 3000,
        healthPath: "/ready",
        paths: ["settings"],
        rules: {
            lifecycle: {
                persistentPaths: ["data"],
                protectUninstall: true,
                allowRestore: true,
            },
            scriptBackup: {
                archive: "snapshot.tar",
                requiredEntries: ["settings"],
            },
        },
    };
    const html = await fields(
        "UpgradePolicyFields",
        { modelValue },
        (state) => {
            state.setCheckPorts("8080，8081\n9090");
            state.setConflicts("old1,old2");
            state.setHealthStatuses("200-299\n304");
            state.setPersistentPaths("data\ncache");
            state.setSnapshotPaths("settings\nconfig");
            state.setOptionalPaths("tmp\nlogs");
            state.setRequiredEntries("settings\nconfig");
            state.setOptionalEntries("cache\nlogs");
            const { paths, rules } = state.policy.value;
            assert.deepEqual(paths, ["settings", "config"]);
            assert.deepEqual(rules.checkPorts, [8080, 8081, 9090]);
            assert.deepEqual(rules.conflictPackages, ["old1", "old2"]);
            assert.deepEqual(rules.lifecycle.persistentPaths, [
                "data",
                "cache",
            ]);
            assert.deepEqual(rules.optionalPaths, ["tmp", "logs"]);
            assert.deepEqual(rules.scriptBackup.requiredEntries, paths);
            assert.deepEqual(rules.scriptBackup.optionalEntries, [
                "cache",
                "logs",
            ]);
            assert.equal(rules.healthStatuses, "200-299,304");
        },
    );
    assert.match(html, /value="200-299"/);
    assert.match(html, /value="304"/);
    assert.match(html, /value="8081"/);
    await fields("UpgradePolicyFields", { modelValue }, (state) => {
        state.setPersistentPaths("");
        assert.equal(state.lifecycle.value.protectUninstall, undefined);
        state.setSnapshotPaths("");
        assert.equal(state.lifecycle.value.allowRestore, undefined);
    });
});

test("自动验收按项保存启动参数，保留参数中的空格，路径不持久化空项且不允许重复", async () => {
    const html = await fields(
        "AutoAcceptancePolicy",
        { modelValue: "{}", providers: [] },
        (state) => {
            state.setLines("entrypoint", "bin/run\n--title\nExample App");
            state.setLines("dataPaths", "data\n\ncache");
            state.setLines("sqlitePaths", "first.db\nsecond.db");
            const policy = JSON.parse(state.model.value);
            assert.deepEqual(policy.entrypoint, [
                "bin/run",
                "--title",
                "Example App",
            ]);
            assert.deepEqual(policy.dataPaths, ["data", "cache"]);
            assert.deepEqual(policy.sqlitePaths, ["first.db", "second.db"]);
            state.setLines("sqlitePaths", "");
            assert.ok(!("sqlitePaths" in JSON.parse(state.model.value)));
            state.setLines("dataPaths", "data\ndata");
            assert.match(policyProblem(state.draft.value, []), /重复/);
        },
    );
    assert.match(html, /value="Example App"/);
});

test("实机升级的不可变样本可逐项编辑，全部移除后仍须通过非空校验", async () => {
    const source = { id: "verify", kind: "VERIFY_SPK" };
    const modelValue = {
        input: source.id,
        after: [source.id],
        value: JSON.stringify({
            ...defaultPolicy(),
            mode: "UPGRADE",
            deviceId: "test",
            baseline: "1.0-1",
            dataPaths: ["fixtures/first"],
        }),
    };
    const steps = [source, modelValue];
    const html = await fields(
        "WorkflowAcceptanceFields",
        { modelValue, steps },
        (state) => {
            state.setDataPaths("fixtures/first\n\nsamples/second");
            assert.deepEqual(JSON.parse(modelValue.value).dataPaths, [
                "fixtures/first",
                "samples/second",
            ]);
            assert.equal(acceptanceError(modelValue, steps), "");
        },
    );
    assert.match(html, /value="samples\/second"/);
    await fields("WorkflowAcceptanceFields", { modelValue, steps }, (state) => {
        state.setDataPaths("");
        assert.match(acceptanceError(modelValue, steps), /不可变样本文件/);
    });
});

test("Compose 公开参数与挂载逐项显示并保留迁移路径", async () => {
    const parameters = "PORT=8080\nMODE=demo";
    const files = "./config\nrw:./new=./old";
    const html = await fields("RecipeInputFields", {
        executable: "",
        parameters,
        files,
    });
    assert.match(html, /value="PORT=8080"/);
    assert.match(html, /value="MODE=demo"/);
    assert.match(html, /value="rw:\.\/new=\.\/old"/);
    assert.deepEqual(parseInputs("", parameters, files), {
        executable: "",
        parameters: ["PORT=8080", "MODE=demo"],
        files: ["./config", "rw:./new=./old"],
    });
    assert.throws(() => parseInputs("", parameters, "./same\nrw:./same"));
});
