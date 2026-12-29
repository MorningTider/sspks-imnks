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

test("设备回退先读取目标计划，提交时只携带确认摘要和请求验证令牌", async (t) => {
    const { supplyPreview, rollbackSupply } = await vite.ssrLoadModule(
        "/src/api/deviceAcceptance.ts",
    );
    const calls = [];
    const confirmation = "a".repeat(64);
    t.mock.method(globalThis, "fetch", async (path, options) => {
        calls.push({ path, options });
        const data = path.endsWith("/csrf")
            ? { headerName: "X-CSRF-TOKEN", token: "fixture" }
            : { confirmation };
        return Response.json({ data });
    });
    const plan = await supplyPreview("test/a", "file+1");
    await rollbackSupply("test/a", "file+1", plan.confirmation);
    assert.deepEqual(
        calls.map((call) => call.path),
        [
            "/api/admin/devices/test%2Fa/supply-preview/file%2B1?deviceTarget=true",
            "/api/public/csrf",
            "/api/admin/devices/test%2Fa/supply-rollback/file%2B1",
        ],
    );
    const { options } = calls[2];
    assert.equal(options.method, "POST");
    assert.equal(options.headers.get("X-CSRF-TOKEN"), "fixture");
    assert.deepEqual([...options.body], [["confirmation", confirmation]]);
});

test("选择机型只填入明确选择的清单，不会触发对外查询", async (t) => {
    const { default: Picker } = await vite.ssrLoadModule(
        "/src/components/InventoryTargetPicker.vue",
    );
    const profiles = [
        { model: "synology_r1000_923+", arch: "r1000", firmware: "7.2-70001" },
        {
            model: "synology_rtd1619b_223",
            arch: "rtd1619b",
            firmware: "7.4-90080",
        },
    ];
    const fetch = t.mock.method(globalThis, "fetch", () =>
        assert.fail("unexpected query"),
    );
    let state;
    const selected = [];
    const form = {
        ...Picker,
        setup(props, context) {
            state = Picker.setup(props, context);
            return state;
        },
    };
    const html = await renderToString(
        h(form, {
            profiles,
            onSelect: (profile) => selected.push(profile),
        }),
    );
    assert.match(html, /synology_r1000_923\+/);
    assert.deepEqual(selected, []);
    state.fill({ target: { selectedIndex: 2 } });
    assert.deepEqual(selected, [profiles[1]]);
    assert.equal(fetch.mock.callCount(), 0);
});

async function renderPanel(name, props) {
    const { default: component } = await vite.ssrLoadModule(
        "/src/components/" + name + ".vue",
    );
    let state;
    const wrapper = {
        ...component,
        setup(inputs, context) {
            state ??= component.setup(inputs, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}

const target = {
    deviceId: "nas-axis",
    model: "synology_rtd1619b_sample",
    architecture: "rtd1619b",
    firmware: "7.3-80523",
};

function mockApi(t, handle) {
    t.mock.method(globalThis, "fetch", async (path, options) => {
        if (path === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF-TOKEN", token: "fixture" },
            });
        return Response.json({ data: handle(path, options) });
    });
}

test("自动发布选取有效清单，停用、过期和目标矩阵以外的设备保持不可选", async (t) => {
    const device = {
        id: target.deviceId,
        name: "测试机",
        host: "host.invalid",
        username: "operator",
        enabled: true,
        status: "ONLINE",
        lastSyncAt: Date.now(),
        snapshot: {
            model: target.model,
            architecture: target.architecture,
            dsmVersion: target.firmware,
        },
    };
    const devices = [
        device,
        { ...device, id: "off", enabled: false },
        { ...device, id: "stale", lastSyncAt: Date.now() - 310000 },
        {
            ...device,
            id: "other",
            snapshot: { ...device.snapshot, model: "synology_rtd1619b_other" },
        },
    ];
    mockApi(t, (path) => {
        if (path === "/api/admin/devices") return devices;
        assert.equal(path, "/api/admin/sources/configurations/main/matrix");
        return [
            {
                unique: target.model,
                arch: target.architecture,
                firmware: target.firmware,
            },
        ];
    });
    const choices = [];
    const { state, render } = await renderPanel("PublicationDevicePicker", {
        sourceId: "main",
        disabled: false,
        modelValue: { ...target, firmware: "7.2-64570" },
        "onUpdate:modelValue": (selection) => choices.push(selection),
    });
    await state.load();
    const html = await render();
    assert.match(html, /已变化或不可用/);
    assert.match(html, /已停用/);
    assert.match(html, /请先刷新清单/);
    assert.match(html, /未加入目标矩阵/);
    assert.doesNotMatch(html, /host.invalid|operator/);
    for (const value of ["off", "stale", "other", device.id])
        state.choose({ currentTarget: { value } });
    assert.deepEqual(choices, [null, null, null, target]);
});

test("构建策略和第三方规则都提交同一设备条件，旧构建规则保持未绑定语义", async (t) => {
    const posted = [];
    mockApi(t, (path, options) => {
        if (!options.method || options.method === "GET") return [];
        const data = JSON.parse(options.body);
        posted.push(data);
        return data;
    });
    const { state: build, render } = await renderPanel("BuildAutomationPanel", {
        projectId: "project",
    });
    build.loaded.value = true;
    build.mode.value = "PUBLISH";
    build.restoreTarget({ publishFirmware: "7.2-64570" });
    assert.match(await render(), /沿用原来的未绑定验收规则/);
    build.redistributionConfirmed.value = true;
    await build.save();
    assert.equal(posted[0].publishTarget, null);
    assert.equal(posted[0].publishFirmware, "7.2-64570");
    build.useLegacy.value = false;
    build.selectTarget(target);
    assert.equal(build.redistributionConfirmed.value, false);
    build.redistributionConfirmed.value = true;
    await build.save();
    assert.deepEqual(posted[1].publishTarget, target);
    assert.equal(posted[1].publishFirmware, target.firmware);
    assert.doesNotMatch(await render(), /沿用原来的未绑定验收规则/);
    const { state: rules } = await renderPanel(
        "ExternalSourceSchedulePanel",
        {},
    );
    rules.selectedConfiguration.value = "catalog";
    rules.rulePackage.value = "app";
    rules.ruleArch.value = "old_arch";
    rules.ruleAutoPublish.value = true;
    rules.selectRuleTarget(target);
    rules.ruleConsent.value = true;
    await rules.saveDraftRule();
    assert.deepEqual(posted[2].publishTarget, target);
    assert.equal(posted[2].arch, target.architecture);
    assert.equal(posted[2].publishFirmware, target.firmware);
});

test("版本详情默认使用登记设备和套件暂停状态，旧验收源仅显式选择后读取", async (t) => {
    const calls = [];
    mockApi(t, (path) => {
        calls.push(path);
        if (path.endsWith("/automatic-publication"))
            return { automaticPublicationPaused: true };
        return null;
    });
    const artifact = {
        id: "file",
        package_id: "demo",
        version: "1.0",
        state: "DRAFT",
        size_bytes: 1024,
        sha256: "0".repeat(64),
    };
    const { state, render } = await renderPanel("PackageVersionDialog", {
        artifact,
    });
    await state.showHistory(artifact);
    const html = await render();
    assert.match(html, /自动发布已暂停/);
    assert.match(html, /设备验收与供源回退/);
    assert.equal(
        calls.some((path) => path.includes("/ds920-plus/")),
        false,
    );
    await state.toggleLegacy();
    assert.equal(
        calls.filter((path) => path.includes("/ds920-plus/")).length,
        1,
    );
});

test("临时目录与新建套件源按完整机型和固件查询，不向目录发送设备身份", async (t) => {
    const calls = [];
    mockApi(t, (path, options) => {
        calls.push({ path, body: options.body });
        return "ok";
    });
    const { createTemporaryCatalogPage, saveExternalSourceConfiguration } =
        await vite.ssrLoadModule("/src/api/externalSources.ts");
    const url = "https://packages.invalid/";
    await createTemporaryCatalogPage(url, target.firmware, target.model);
    assert.deepEqual(Object.fromEntries(calls[0].body), {
        url,
        firmware: target.firmware,
        model: target.model,
    });
    await saveExternalSourceConfiguration("", {
        name: "目录",
        url,
        firmware: target.firmware,
        model: target.model,
    });
    assert.deepEqual(JSON.parse(calls[1].body), {
        name: "目录",
        url,
        firmware: target.firmware,
        model: target.model,
    });
});
