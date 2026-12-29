import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h, reactive } from "vue";
import { renderToString } from "vue/server-renderer";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());

async function render(name, values = {}) {
    const { default: Component } = await vite.ssrLoadModule(
        "/src/components/" + name + ".vue",
    );
    let state;
    const html = await renderToString(
        h(
            {
                ...Component,
                setup(props, ctx) {
                    state = Component.setup(props, ctx);
                    return state;
                },
            },
            values,
        ),
    );
    return { state, html };
}

test("独立审批明确区分静态、旧版与指定设备证据，编辑模式不会沿用隐藏条件", async () => {
    const step = reactive({
        id: "review",
        kind: "APPROVAL",
        value: "",
        settings: {
            approval: {
                mode: "AUTO",
                packageId: "demo",
                firmware: "7.2-64570",
            },
        },
    });
    const { state, html } = await render("WorkflowApprovalFields", {
        modelValue: step,
    });
    assert.match(html, /未绑定设备的人工记录/);
    const change = (value) => ({ target: { value } });
    state.changeEvidence(change("device"));
    assert.equal(step.settings.approval.firmware, null);
    assert.equal(state.evidenceType.value, "device");
    const target = {
        deviceId: "nas",
        model: "synology_armv8_other",
        architecture: "armv8",
        firmware: "7.3-72806",
    };
    state.setDevice(target);
    assert.equal(step.settings.approval.firmware, target.firmware);
    assert.deepEqual(step.settings.approval.publishTarget, target);
    state.setMode(change("AI"));
    assert.deepEqual(step.settings.approval.publishTarget, target);
    assert.match(
        (await render("WorkflowApprovalFields", { modelValue: step })).html,
        /审批验收设备/,
    );
    state.changeEvidence(change("legacy"));
    assert.equal(step.settings.approval.publishTarget, null);
    assert.equal(step.settings.approval.firmware, "");
    state.changeEvidence(change("static"));
    assert.equal(step.settings.approval.firmware, null);
    state.setDevice(target);
    state.changeScope(change("WORKFLOW"));
    assert.equal(step.settings.approval.publishTarget, null);
    assert.equal(step.settings.approval.firmware, null);
    assert.equal(step.settings.approval.mode, "MANUAL");
});

test("目标矩阵遇到自动发布规则占用时显示冲突，保留表单并允许补回后保存", async (t) => {
    const { state } = await render("ExternalCatalogPanel");
    const target = {
        unique: "synology_armv8_other",
        arch: "armv8",
        firmware: "7.2-64570",
    };
    const required = { ...target, unique: "synology_armv8_required" };
    state.activeSource.value = {
        id: "local",
        url: "https://fixture.invalid",
        firmware: target.firmware,
    };
    state.sourceUrl.value = state.activeSource.value.url;
    state.firmware.value = target.firmware;
    state.matrixTargets.value = [target];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF-TOKEN", token: "fixture" },
            });
        assert.equal(options.method, "PUT");
        assert.equal(url, "/api/admin/sources/configurations/local/matrix");
        const data = JSON.parse(options.body);
        return data.length === 1
            ? Response.json(
                  { errorCode: "0060031", msg: "自动发布规则仍在使用该目标" },
                  { status: 409 },
              )
            : Response.json({ data });
    });
    await state.saveMatrix();
    assert.match(state.matrixError.value, /自动发布规则仍在使用/);
    assert.equal(state.matrixNotice.value, "");
    assert.deepEqual(state.matrixTargets.value, [target]);
    state.matrixTargets.value.push(required);
    await state.saveMatrix();
    assert.equal(state.matrixError.value, "");
    assert.match(state.matrixNotice.value, /已保存/);
});

const device = {
    deviceId: "nas-device",
    model: "synology_armv8_device",
    architecture: "armv8",
    firmware: "7.3-72806",
};
const modeEvent = (value) => ({ target: { value } });

async function deviceApproval(target = device) {
    const step = reactive({
        id: "review",
        kind: "APPROVAL",
        value: "",
        settings: {
            approval: {
                mode: "AUTO",
                packageId: "demo",
                firmware: target?.firmware ?? "7.2-64570",
                publishTarget: target,
                rejectMissingEvidence: false,
            },
        },
    });
    const { state } = await render("WorkflowApprovalFields", {
        modelValue: step,
    });
    return { state, step };
}

test("切至人工审批时清空提交证据，切回自动或 AI 时恢复该节点的实机要求", async () => {
    for (const target of [device, null]) {
        const { state, step } = await deviceApproval(target);
        for (const mode of ["AI", "AUTO"]) {
            state.setMode(modeEvent("MANUAL"));
            assert.equal(step.settings.approval.firmware, null);
            assert.equal(step.settings.approval.publishTarget, null);
            state.setMode(modeEvent(mode));
            assert.equal(step.settings.approval.mode, mode);
            assert.equal(
                step.settings.approval.firmware,
                target?.firmware ?? "7.2-64570",
            );
            assert.deepEqual(step.settings.approval.publishTarget, target);
            assert.equal(step.settings.approval.rejectMissingEvidence, false);
        }
        state.changeEvidence(modeEvent("static"));
        state.setMode(modeEvent("MANUAL"));
        state.setMode(modeEvent("AUTO"));
        assert.equal(state.evidenceType.value, "static");
    }
});

test("审批节点、审批对象、套件或修订变更时不恢复旧证据", async () => {
    for (const mutate of [
        ({ step }) => (step.id = "another"),
        ({ step }) => (step.settings.approval.packageId = "other"),
        ({ step }) => (step.settings.approval = { ...step.settings.approval }),
        ({ state }) => {
            state.changeScope(modeEvent("WORKFLOW"));
            state.changeScope(modeEvent(""));
        },
    ]) {
        const editor = await deviceApproval();
        editor.state.setMode(modeEvent("MANUAL"));
        mutate(editor);
        editor.state.setMode(modeEvent("AUTO"));
        assert.equal(editor.state.evidenceType.value, "static");
        assert.equal(editor.step.settings.approval.publishTarget, null);
        assert.equal(editor.step.settings.approval.firmware, null);
    }
});

test("切回自动后更换套件 ID 仍要求重新填写同类证据", async () => {
    for (const target of [device, null]) {
        const { state, step } = await deviceApproval(target);
        state.setMode(modeEvent("MANUAL"));
        state.setMode(modeEvent("AUTO"));
        state.expectedPackage.value = "demo";
        assert.deepEqual(step.settings.approval.publishTarget, target);
        state.expectedPackage.value = "other";
        assert.equal(step.settings.approval.packageId, "other");
        assert.equal(state.evidenceType.value, target ? "device" : "legacy");
        assert.equal(step.settings.approval.firmware, target ? null : "");
        assert.equal(step.settings.approval.publishTarget?.deviceId ?? "", "");
    }
});
