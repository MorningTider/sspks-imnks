import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { createRenderer, h, nextTick } from "vue";
import { renderToString } from "vue/server-renderer";
import { metricAxis } from "../src/utils/workerMetrics.ts";
import { formatUptime } from "../src/utils/dateTime.ts";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());

test("可见时串行刷新，切换频率、隐藏、返回、关闭和卸载时只保留一个计时器", async (t) => {
    const { usePolling, useRefreshInterval } = await vite.ssrLoadModule(
        "/src/utils/useRefreshInterval.ts",
    );
    const stored = new Map([
        ["sspks.refresh.monitor-test", "60"],
        ["sspks.refresh.invalid", "-1"],
    ]);
    const timers = new Map();
    globalThis.document = Object.assign(new EventTarget(), { hidden: false });
    globalThis.window = {
        localStorage: {
            getItem: (k) => stored.get(k) ?? null,
            setItem: (k, v) => stored.set(k, v),
        },
        setTimeout(fn, ms) {
            timers.set(fn, ms);
            return fn;
        },
        clearTimeout(fn) {
            timers.delete(fn);
        },
    };
    t.after(() => {
        delete globalThis.window;
        delete globalThis.document;
    });
    let release;
    let calls = 0;
    const interval = useRefreshInterval("monitor-test");
    assert.equal(interval.value, 60);
    assert.equal(useRefreshInterval("invalid", 15).value, 15);
    assert.equal(useRefreshInterval("monitor-test"), interval);
    const delays = () => [...timers.values()];
    const renderer = createRenderer({
        createComment: () => ({}),
        insert() {},
        remove() {},
    });
    const app = renderer.createApp({
        setup() {
            usePolling(interval, async () => {
                calls++;
                await new Promise((resolve) => {
                    release = resolve;
                });
            });
            return () => null;
        },
    });
    app.mount({});
    assert.deepEqual(delays(), [60000]);
    interval.value = 10;
    await nextTick();
    assert.deepEqual(delays(), [10000]);
    assert.equal(stored.get("sspks.refresh.monitor-test"), "10");
    const active = timers.keys().next().value();
    interval.value = 30;
    await nextTick();
    assert.deepEqual(delays(), []);
    document.hidden = true;
    document.dispatchEvent(new Event("visibilitychange"));
    release();
    await active;
    assert.deepEqual(delays(), []);
    document.hidden = false;
    document.dispatchEvent(new Event("visibilitychange"));
    assert.equal(calls, 2);
    interval.value = 0;
    await nextTick();
    release();
    await nextTick();
    assert.deepEqual(delays(), []);
    document.dispatchEvent(new Event("visibilitychange"));
    assert.equal(calls, 2);
    assert.equal(stored.get("sspks.refresh.monitor-test"), "0");
    interval.value = 60;
    await nextTick();
    assert.deepEqual(delays(), [60000]);
    app.unmount();
    assert.deepEqual(delays(), []);
});

async function panel(path, props) {
    const { default: page } = await vite.ssrLoadModule("/src/" + path + ".vue");
    let state;
    const component = {
        ...page,
        setup(input, ctx) {
            state ??= page.setup(input, ctx);
            return state;
        },
    };
    const render = () => renderToString(h(component, props));
    await render();
    return { state, render };
}

test("交付健康按项目分别展示上游、历史最高和发布版本，兼容旧快照及缺测", async () => {
    const { state, render } = await panel("components/DeliveryHealthPanel", {});
    state.data.value = {
        projects: [],
        holds: [],
        incidents: [],
        alerts: [],
        pools: [],
    };
    assert.doesNotMatch(await render(), /项目版本对照/);
    state.data.value.versions = [];
    assert.match(await render(), /暂无版本对照记录/);
    const statuses = {
        CURRENT: "已跟踪",
        WITHDRAWN: "上游撤版",
        RESTORED: "原版本已恢复",
        REISSUED: "同名版本重新发布",
        VERIFYING: "验证中",
        REVIEW: "待复核",
        FAILED: "验证失败",
        UNKNOWN: "暂无结论",
    };
    state.data.value.versions = Object.keys(statuses).map((status, i) => ({
        project: "project-" + i,
        name: "示例 " + i,
        status,
        currentRef: i === 0 ? "v4.2.1" : null,
        highestRef: i === 0 ? "v4.3.0" : null,
        publishedVersion: i === 0 ? "4.1.9-125" : null,
        checkedAt: i === 0 ? 0 : null,
        reason: i === 5 ? "同名标签移动，等待复核" : "<核查>",
    }));
    const html = await render();
    assert.match(html, /项目版本对照/);
    assert.match(
        html,
        /示例 0.*1970-01-01 08:00:00.*v4\.2\.1.*v4\.3\.0.*4\.1\.9-125/s,
    );
    assert.match(html, /示例 1.*未检查.*上游撤版/s);
    assert.match(html, /同名标签移动，等待复核/);
    assert.match(html, /&lt;核查&gt;/);
    for (const label of Object.values(statuses))
        assert.ok(html.includes(label), label);
    assert.doesNotMatch(html, /undefined|>null</);
});

test("上游撤版、恢复和重新发布与套件撤回事件分开显示", async () => {
    const { state, render } = await panel("components/PlatformEventsPanel", {});
    state.items.value = [
        "WITHDRAWN",
        "RESTORED",
        "REISSUED",
        "RECOVERED",
        "WITHDRAWN",
    ].map((outcome, id) => ({
        id: String(id),
        category: id === 4 ? "PACKAGE" : "UPSTREAM",
        outcome,
        subject: "项目 " + id,
        occurredAt: 1000,
        read: true,
    }));
    assert.match(
        await render(),
        /上游撤版.*原版本已恢复.*同名版本重新发布.*新版已恢复跟踪.*已撤回/s,
    );
});

test("进程用量按身份独立展示，多核读数、零值、过期、旧版和已回收实例分别处理", async () => {
    const now = Date.now();
    const workers = ["alpha", "beta", "older"].map((name, index) => ({
        name,
        lastSeen: now,
        checkedAt: now,
        activity: "空闲",
        targetPlatform: "linux/arm64",
        processTrend:
            index === 2
                ? undefined
                : [
                      {
                          at: now - index * 120000,
                          cpuPercent: index ? 135 : 0,
                          rssBytes: index ? 32 * 1024 ** 2 : 0,
                      },
                  ],
    }));
    const { state, render } = await panel("components/WorkerProcessMonitor", {
        workers,
        pools: [],
        now,
    });
    assert.match(await render(), /进程 CPU趋势，选中值 0%，峰值 0%/);
    state.choice.value = "beta";
    const second = await render();
    assert.match(second, /采样已过期/);
    assert.match(second, /进程 CPU趋势，选中值 135%，峰值 135%/);
    assert.match(second, /常驻内存 RSS趋势，选中值 32 MiB/);
    assert.equal(
        metricAxis(workers[1].processTrend, "cpuPercent").maximum,
        200,
    );
    state.choice.value = "older";
    assert.match(await render(), /尚未收到进程采样/);
    state.choice.value = "retired";
    assert.match(await render(), /请重新选择实例/);
    assert.doesNotMatch(await render(), /进程 CPU趋势/);
});

test("平台使用实际采样时间，刷新出错保留历史曲线且不补零", async (t) => {
    const sample = {
        sampledAt: new Date().toISOString(),
        cpuPercent: 0,
        threadCount: 23,
        uptimeSeconds: 86461,
    };
    const { state, render } = await panel("pages/AdminPlatformMonitorPage", {});
    let ok = true;
    t.mock.method(globalThis, "fetch", async (url, options) => {
        assert.equal(url, "/api/admin/platform/monitor");
        assert.equal(options.method ?? "GET", "GET");
        if (!ok) throw new Error("网络断开");
        return Response.json({
            data: { intervalSeconds: 60, samples: [sample] },
        });
    });
    await state.refresh();
    assert.equal(state.last.value.at, Date.parse(sample.sampledAt));
    assert.match(await render(), /系统 CPU趋势，选中值 0%/);
    assert.match(await render(), /此指标暂无采样/);
    ok = false;
    await state.refresh();
    assert.match(await render(), /网络断开.*历史数据.*23 个/s);
    assert.equal(formatUptime(86461), "1 天 0 小时");
    assert.equal(formatUptime(0), "0 秒");
    assert.equal(formatUptime(null), "未上报");
});

test("平台代理巡检将失败出口展开，保留其他目标的独立结果", async (t) => {
    const { state, render } = await panel("pages/AdminPlatformMonitorPage", {});
    const probe = {
        kind: "dependency",
        selection: "local-gate",
        target: "api.nuget.org",
        status: null,
        result: "连接或读取超时",
        elapsedMillis: 2500,
        at: new Date().toISOString(),
    };
    t.mock.method(globalThis, "fetch", async () =>
        Response.json({
            data: {
                intervalSeconds: 60,
                samples: [],
                proxyChecks: [
                    {
                        ...probe,
                        kind: "git",
                        target: "github.com",
                        status: 200,
                        result: "可达",
                    },
                    probe,
                ],
            },
        }),
    );
    await state.refresh();
    const page = await render();
    assert.match(page, /<details[^>]*open[^>]*>.*平台代理巡检.*1 个需检查/s);
    assert.match(
        page,
        /local-gate.*api.nuget.org.*连接或读取超时.*github.com.*HTTP 200/s,
    );
});

test("设备监控仅在展开时呈现已采用的清单，旧脚本不虚构 CPU、内存或负载", async () => {
    const at = Date.now() - 600000;
    const device = {
        id: "unit",
        enabled: true,
        lastSyncAt: at,
        snapshot: { source: "SSH", packages: [], freeBytes: 4096 },
    };
    const props = { device, failed: false, stale: true, pending: false };
    const { state, render } = await panel(
        "components/DeviceResourceMonitor",
        props,
    );
    assert.doesNotMatch(await render(), /卷可用空间趋势/);
    state.expanded.value = true;
    const old = await render();
    assert.match(old, /历史数据/);
    assert.match(old, /inventory.sh/);
    assert.doesNotMatch(old, /CPU 使用率趋势/);
    assert.match(old, /卷可用空间趋势，选中值 4 KiB/);
    const resources = {
        cpuPercent: 25,
        memoryAvailableBytes: 0,
        memoryTotalBytes: 128,
        load1: 0,
        uptimeSeconds: 61,
    };
    const current = await panel("components/DeviceResourceMonitor", {
        ...props,
        stale: false,
        device: {
            ...device,
            snapshot: { ...device.snapshot, source: "AGENT", resources },
            resourceTrend: [{ sampledAt: at, freeBytes: 4096, resources }],
        },
    });
    current.state.expanded.value = true;
    assert.match(
        await current.render(),
        /CPU 使用率趋势，选中值 25%.*可用内存趋势，选中值 0 B.*平均负载趋势，选中值 0.00/s,
    );
});

test("平台内存区分可用、含缓存的占用、压力与同机预留，容器不套用宿主读数", async () => {
    const { state, render } = await panel("pages/AdminPlatformMonitorPage", {});
    const gib = 1024 ** 3;
    const sample = {
        sampledAt: new Date().toISOString(),
        memoryUsedBytes: 15.9 * gib,
        memoryTotalBytes: 16 * gib,
        memory: {
            source: "MACOS",
            availableBytes: 5 * gib,
            workerReserveBytes: 2 * gib,
            pressureLevel: 1,
            compressedBytes: gib,
            fileCacheBytes: 4 * gib,
            swapUsedBytes: 0,
            swapTotalBytes: 2 * gib,
        },
    };
    state.monitor.value = { intervalSeconds: 60, samples: [sample] };
    const page = await render();
    assert.match(page, /估算可用内存.*5 GiB.*68.8%/s);
    assert.match(
        page,
        /已用内存（含缓存）.*15.9 GiB.*内存压力.*正常.*同机扣除预留后.*3 GiB/s,
    );
    state.memoryPage.value = true;
    const trends = await render();
    assert.match(trends, /内存压力趋势.*正常/s);
    assert.match(trends, /已用交换区趋势.*0 B/s);
    state.monitor.value = {
        intervalSeconds: 60,
        samples: [
            { ...sample, memory: { source: "CGROUP", availableBytes: 0 } },
        ],
    };
    const limited = await render();
    assert.match(limited, /容器估算可用内存.*0 B.*100%/s);
    assert.doesNotMatch(limited, /同机扣除预留后|内存压力趋势|已用交换区趋势/);
});
