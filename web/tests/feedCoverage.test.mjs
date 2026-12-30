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
const { matchCoverage, inventoryProblem, inventoryWarning, checkFeedCoverage } =
    await vite.ssrLoadModule("/src/utils/feedCoverage.ts");

test("实时聚合的允许和排除列表独立显示，兼容逗号并保存为去重后的数组", async (t) => {
    const { default: Feed } = await vite.ssrLoadModule(
        "/src/components/ExternalFeedPanel.vue",
    );
    const rule = {
        enabled: true,
        priority: 3,
        allowIds: ["alpha", "beta"],
        denyIds: ["other"],
        confirmed: true,
        fallback: true,
        revision: "test",
    };
    let saved;
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "example" },
            });
        assert.equal(url, "/api/admin/sources/feeds/community");
        if (options.method === "PUT") saved = JSON.parse(options.body);
        return Response.json({ data: saved ?? rule });
    });
    let state;
    const panel = {
        ...Feed,
        setup(props, context) {
            state ??= Feed.setup(props, context);
            return state;
        },
    };
    await renderToString(h(panel));
    await state.configure({ id: "community", name: "社区", firmware: "7.4" });
    const html = await renderToString(h(panel));
    for (const id of ["alpha", "beta", "other"])
        assert.match(html, new RegExp('<input[^>]*value="' + id + '"'));
    state.allow.value = "beta\nnext，beta";
    state.deny.value = "exclude,other\nexclude";
    await state.save();
    assert.deepEqual(saved, {
        ...rule,
        allowIds: ["beta", "next"],
        denyIds: ["exclude", "other"],
    });
});

const device = {
    id: "nas+1",
    enabled: true,
    status: "ONLINE",
    lastSyncAt: 500000,
    snapshot: {
        model: "synology_r1000_923+",
        architecture: "r1000",
        dsmVersion: "7.4-90080",
        packages: [
            { packageId: "alpha", version: "3.10-8", name: "同名" },
            { packageId: "beta", version: "2.3", name: "同名" },
            { packageId: "delta", version: "1.0" },
            { packageId: "omega", version: "custom" },
        ],
    },
};
const local = [{ packageId: "alpha", version: "3.9-20" }];
const preview = {
    sources: [{ id: "s", name: "社区", outcome: "LIVE" }],
    entries: [
        {
            packageId: "beta",
            version: "2.10",
            sourceId: "s",
            sourceName: "社区",
        },
        {
            packageId: "omega",
            version: "1.0",
            sourceId: "s",
            sourceName: "社区",
        },
        {
            packageId: "other",
            version: "3.2",
            sourceId: "s",
            sourceName: "社区",
        },
    ],
};

test("只核对已安装 ID，区分本地、实时、未覆盖、版本无法比较和同名异包", () => {
    const rows = matchCoverage(device.snapshot.packages, local, preview);
    assert.deepEqual(
        rows.map((r) => [r.packageId, r.offered, r.source, r.result]),
        [
            ["alpha", "3.9-20", "平台本地", "目录较低"],
            ["beta", "2.10", "社区", "目录较高"],
            ["delta", undefined, undefined, "未覆盖"],
            ["omega", "1.0", "社区", "版本待核实"],
        ],
    );
    const current = [
        { packageId: "alpha", version: "1.000000000000000000000000001" },
    ];
    const empty = { sources: [], entries: [] };
    const compare = (version) =>
        matchCoverage(current, [{ packageId: "alpha", version }], empty)[0]
            .result;
    assert.equal(compare("1_1-0"), "版本相同");
    assert.equal(compare("1.000000000000000000000000002"), "目录较高");
    assert.equal(compare("1.0"), "目录较低");
    assert.equal(matchCoverage(current, [], empty)[0].result, "未覆盖");
});

test("备用目录标明来源，缺项时若有失败或备用目录则保留不确定性", () => {
    const fallback = {
        ...preview,
        sources: [{ ...preview.sources[0], outcome: "FALLBACK" }],
    };
    const rows = matchCoverage(device.snapshot.packages, local, fallback);
    assert.equal(rows[0].outcome, "LOCAL");
    assert.equal(rows[1].outcome, "FALLBACK");
    assert.equal(rows[2].result, "未查到，待复核");
    const failed = { sources: [{ outcome: "FAILED" }], entries: [] };
    assert.equal(
        matchCoverage(device.snapshot.packages, [], failed)[0].result,
        "未查到，待复核",
    );
    const renamed = [{ packageId: "BETA", version: "1.0" }];
    assert.equal(
        matchCoverage(renamed, [], preview)[0].result,
        "ID 大小写不同",
    );
});

test("区分缺失、空清单、错误目标及需要标明历史状态的清单", () => {
    const inventory = (patch) => ({
        ...device,
        snapshot: { ...device.snapshot, ...patch },
    });
    assert.match(inventoryProblem({ ...device, snapshot: null }), /未采集/);
    assert.match(inventoryProblem(inventory({ packages: [] })), /0 个/);
    assert.match(
        inventoryProblem(inventory({ architecture: "armv8" })),
        /机型/,
    );
    assert.match(inventoryProblem(inventory({ dsmVersion: "7.4" })), /构建号/);
    assert.match(inventoryProblem({ ...device, enabled: false }), /停用/);
    assert.equal(inventoryWarning(device, 500001), "");
    assert.match(
        inventoryWarning({ ...device, status: "OFFLINE" }, 500001),
        /离线/,
    );
    assert.match(inventoryWarning(device, 810000), /过期/);
    assert.match(
        inventoryWarning({ ...device, lastSyncAt: null }, 500001),
        /采样时间/,
    );
    assert.match(inventoryWarning(device, 100), /采样时间/);
});

test("按实际清单查询，只发机型和固件，公开地址缺失、权限失败或设备变更均不能沿用结果", async (t) => {
    const requests = [];
    const entry = {
        package: "beta",
        version: "2.10",
        link: "https://source.example.org/a.spk",
        checksum: "a".repeat(32),
        size: "487",
        deppkgs: "runtime>=1.2",
    };
    let packages = [entry];
    let configured = false;
    let latest = device;
    let denied = false;
    t.mock.method(globalThis, "fetch", async (url, options = {}) => {
        const read = (data) => Response.json({ data });
        requests.push(url);
        if (url === "/api/admin/platform/settings")
            return read({
                publicBaseUrl: configured ? "https://sample.invalid" : "",
            });
        if (url === "/repository") {
            assert.equal(options.method, "POST");
            assert.equal(options.credentials, "omit");
            assert.equal(options.redirect, "error");
            assert.deepEqual(Object.fromEntries(options.body), {
                unique: "synology_r1000_923+",
                arch: "r1000",
                major: "7",
                minor: "4",
                build: "90080",
                language: "chs",
                package_update_channel: "stable",
            });
            return Response.json({ packages });
        }
        if (url === "/api/admin/devices/nas%2B1") return read(latest);
        if (url === "/api/admin/devices/nas%2B1/candidates") return read(local);
        if (url === "/api/public/csrf")
            return read({ headerName: "X-CSRF", token: "example" });
        assert.equal(
            url,
            "/api/admin/sources/feeds/preview?firmware=7.4-90080&unique=synology_r1000_923%2B",
        );
        assert.equal(options.method, "POST");
        assert.equal(options.body, undefined);
        return denied
            ? Response.json({ msg: "拒绝访问" }, { status: 403 })
            : read(preview);
    });
    await assert.rejects(checkFeedCoverage(device), /未配置/);
    assert.ok(!requests.some((r) => r.includes("/preview")));
    configured = true;
    const coverage = await checkFeedCoverage(device);
    assert.equal(coverage.rows.length, 4);
    assert.equal(coverage.sources.length, 1);
    assert.equal(coverage.catalogSize, 1);
    assert.equal(coverage.sources[0].matched, 1);
    assert.equal(coverage.sources[0].sameOrNewer, 1);
    assert.equal(coverage.rows[1].dependencies, "runtime>=1.2");
    assert.equal(coverage.rows[0].result, "正式目录与预览不一致");
    assert.equal(coverage.rows[0].offered, undefined);
    packages = [
        { ...entry, version: "1.0", checksum: undefined, md5: "b".repeat(32) },
    ];
    const mismatch = await checkFeedCoverage(device);
    assert.equal(mismatch.rows[1].source, undefined);
    assert.equal(mismatch.rows[1].offered, "1.0");
    assert.equal(mismatch.rows[1].result, "正式目录与预览不一致");
    assert.equal(mismatch.sources[0].matched, 0);
    packages = [entry, { ...entry, package: "BETA" }];
    await assert.rejects(checkFeedCoverage(device), /重复套件/);
    for (const invalid of [
        { link: "" },
        { size: 0 },
        { checksum: "bad" },
        { package: "" },
    ]) {
        packages = [{ ...entry, ...invalid }];
        await assert.rejects(checkFeedCoverage(device), /条目/);
    }
    packages = [entry];
    denied = true;
    await assert.rejects(checkFeedCoverage(device), /拒绝访问/);
    denied = false;
    latest = {
        ...device,
        snapshot: { ...device.snapshot, dsmVersion: "7.4-90081" },
    };
    await assert.rejects(checkFeedCoverage(device), /已变化/);
});
