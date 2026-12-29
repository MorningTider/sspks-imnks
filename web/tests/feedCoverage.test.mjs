import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { matchCoverage, inventoryProblem, inventoryWarning, checkFeedCoverage } =
    await vite.ssrLoadModule("/src/utils/feedCoverage.ts");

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
    denied = true;
    await assert.rejects(checkFeedCoverage(device), /拒绝访问/);
    denied = false;
    latest = {
        ...device,
        snapshot: { ...device.snapshot, dsmVersion: "7.4-90081" },
    };
    await assert.rejects(checkFeedCoverage(device), /已变化/);
});
