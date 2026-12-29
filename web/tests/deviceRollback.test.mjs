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
