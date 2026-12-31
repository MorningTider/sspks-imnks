import { test, after } from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    capacity,
    cpu,
    groupHosts,
    isStale,
    metrics,
    percent,
    poolRate,
    poolTrend,
} from "../src/utils/workerResources.ts";

const now = Date.now();
const GiB = 1024 ** 3;
const host = "a".repeat(64);
function worker(name, id = host, age = 0) {
    return {
        name,
        hostArchitecture: "arm64",
        targetPlatform: "linux/amd64",
        lastSeen: now - age,
        checkedAt: now - age,
        activity: "等待匹配任务",
        check: {
            state: "READY",
            freeBytes: 64 * GiB,
            resources: id
                ? {
                      hostId: id,
                      os: "macos",
                      memoryBytes: 16 * GiB,
                      availableBytes: 10 * GiB,
                      diskBytes: 128 * GiB,
                      cpuCores: 8,
                      cpuPercent: 0,
                      dockerCores: 4,
                      dockerMemoryBytes: 8 * GiB,
                      dockerUsedBytes: null,
                      dockerCpuPercent: null,
                      taskMemoryBytes: GiB,
                      taskCpuMillis: 400,
                  }
                : null,
        },
        scheduling: {
            reason: "已达到本机并发上限",
            hostLimit: 2,
            hostRunning: 2,
            globalRunning: 4,
            globalLimit: 8,
            reservedMemoryBytes: 3 * GiB,
            reservedCpuMillis: 2400,
            taskMemoryBytes: 2 * GiB,
            taskCpuMillis: 1000,
            basis: "任务预算",
        },
    };
}
test("同一主机只用最新一份资源数据，过期实例不计入执行中或在线，缺失标识不合并", () => {
    const stale = { ...worker("a", host, 90001), taskId: "old" };
    const fresh = { ...worker("b"), taskId: "new" };
    const [first, second, ...unknown] = groupHosts(
        [
            stale,
            fresh,
            worker("c", "b".repeat(64)),
            worker("d", null),
            worker("e", null),
        ],
        now,
    );
    assert.equal(first.members.length, 2);
    assert.equal(first.sample.name, "b");
    assert.equal(first.online, 1);
    assert.equal(first.running, 1);
    assert.equal(first.outdated, false);
    assert.notEqual(first.key, second.key);
    assert.equal(unknown.length, 2);
    assert.equal(isStale(stale, now), true);
    assert.equal(isStale(worker("local", host, 90000), now), false);
});
test("零占用、可用容量和未上报指标互不混淆", () => {
    const [hostCpu, memory, disk, dockerCpu, dockerMemory] = metrics(
        worker("w"),
    );
    assert.equal(hostCpu.value, "0%");
    assert.equal(hostCpu.load, 0);
    assert.equal(memory.value, "10 GiB");
    assert.equal(memory.load, 37.5);
    assert.equal(disk.load, 50);
    assert.equal(dockerCpu.value, "未上报");
    assert.equal(dockerMemory.load, undefined);
    assert.equal(capacity(0), "0 B");
    assert.equal(cpu(0), "0 mCPU");
    assert.equal(cpu(null), "未上报");
    assert.equal(percent(null), "未上报");
    assert.equal(metrics(worker("old", null))[2].value, "64 GiB");
    const missing = worker("no-live-memory");
    missing.check.resources.availableBytes = null;
    missing.check.availableMemoryBytes = 8 * GiB;
    assert.equal(metrics(missing)[1].value, "未上报");
    missing.check.resources = null;
    assert.equal(metrics(missing)[1].value, "8 GiB");
    assert.equal(metrics(missing)[1].label, "预检内存可用");
});

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
async function mount(name, props) {
    const { default: Panel } = await vite.ssrLoadModule(
        "/src/components/" + name + ".vue",
    );
    let state;
    const wrapper = {
        ...Panel,
        setup(input, context) {
            state ??= Panel.setup(input, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}
test("独立获取节点状态，告警失败时可看实测、申请和预留，节点失败后不把旧快照当成实时状态", async (t) => {
    let fail = false;
    t.mock.method(globalThis, "fetch", async (url) => {
        if (url.endsWith("/environment"))
            return Response.json({ data: { executor: "HTTP_WORKER" } });
        if (url.endsWith("/workers") && !fail)
            return Response.json({
                data: [{ ...worker("w"), taskId: "building" }],
            });
        return Response.json({ msg: "异常" }, { status: 503 });
    });
    const { state, render } = await mount("BuildEnvironmentStatus", {
        management: true,
    });
    await state.refresh();
    const html = await render();
    assert.match(html, /暂时无法读取运行告警/);
    assert.match(html, /已达到本机并发上限/);
    assert.match(html, /本机并发 2 \/ 2/);
    assert.match(html, /全局并发 4 \/ 8/);
    assert.match(html, /本机预留 2,400 mCPU · 3 GiB/);
    assert.match(html, /任务申请 1,000 mCPU · 2 GiB/);
    assert.match(html, /CPU 400 mCPU · 内存 1 GiB/);
    fail = true;
    await state.refresh();
    const failed = await render();
    assert.match(failed, /暂时无法读取Worker 节点/);
    assert.doesNotMatch(failed, /已达到本机并发上限|暂无 Worker 上报/);
});
test("关闭调度时不展示虚构的单机上限，主机标识缺失或资源上报过期时隐藏主机预留", async () => {
    for (const [node, hostLimit] of [
        [worker("disabled"), 0],
        [worker("legacy", null), 2],
        [worker("stale", host, 90001), 2],
    ]) {
        node.scheduling.hostLimit = hostLimit;
        const { render } = await mount("WorkerNode", { worker: node, now });
        const html = await render();
        assert.match(
            html,
            hostLimit === 0 ? /未启用资源调度/ : /本机并发待采集/,
        );
        assert.doesNotMatch(html, /本机预留|本机并发 2/);
        assert.match(html, /全局并发 4 \/ 8/);
    }
});
test("旧版策略载入后保留关闭状态，保存调度阈值不改变其他设置", async (t) => {
    const settings = {
        revision: 3,
        maxConcurrentBuilds: 1,
        protectedIds: ["fixed"],
        environments: [],
        runtime: { publisher: "origin" },
        services: { zone: "UTC" },
    };
    let submitted;
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url.endsWith("/csrf"))
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        if (url.endsWith("/revisions")) return Response.json({ data: [] });
        if (url.endsWith("/limits"))
            return Response.json({
                data: { buildSeconds: 1800, registries: [], mirrors: [] },
            });
        if (options.method === "PUT") submitted = JSON.parse(options.body);
        return Response.json({ data: submitted ?? settings });
    });
    const { state, render } = await mount("AutomationSettingsPanel", {
        section: "workers",
    });
    await state.load();
    const footer = (await render()).match(/<footer\b.*?<\/footer>/s)?.[0];
    assert.ok(footer);
    assert.match(footer, /保存策略.*class="revision-picker".*历史修订/s);
    assert.match(footer, /max="2".*class="secondary".*载入修订/s);
    assert.equal(state.policy.value.resourceScheduling, false);
    assert.equal(state.policy.value.maxBuildsPerHost, 2);
    assert.equal(state.policy.value.cpuPressurePercent, 85);
    assert.equal(state.policy.value.memoryHeadroomMiB, 2048);
    assert.equal(state.policy.value.dockerHeadroomMiB, 1024);
    Object.assign(state.policy.value, {
        resourceScheduling: true,
        maxBuildsPerHost: 3,
        maxConcurrentBuilds: 6,
        cpuPressurePercent: 80,
        memoryHeadroomMiB: 1024,
        dockerHeadroomMiB: 512,
    });
    assert.match(await render(), /条件恢复后自动继续/);
    await state.save();
    assert.equal(submitted.resourceScheduling, true);
    assert.equal(submitted.maxBuildsPerHost, 3);
    assert.equal(submitted.maxConcurrentBuilds, 6);
    assert.equal(submitted.cpuPressurePercent, 80);
    assert.equal(submitted.memoryHeadroomMiB, 1024);
    assert.equal(submitted.dockerHeadroomMiB, 512);
    assert.deepEqual(submitted.services, settings.services);
    assert.deepEqual(submitted.protectedIds, settings.protectedIds);
});

function dynamicPool() {
    const active = "wi-" + "a".repeat(20);
    const retiring = "wi-" + "b".repeat(20);
    return {
        pool: "mac-prod",
        hostId: host,
        resources: worker("probe").check.resources,
        targetPlatform: "linux/arm64",
        lastSeen: now,
        capacity: 16,
        enabled: [active, "wi-" + "c".repeat(20)],
        members: [
            { name: active, pid: 123, busy: false },
            { name: retiring, pid: 456, busy: true },
        ],
        events: [
            { at: now - 1000, action: "扩容", detail: "等待时间达到阈值" },
        ],
        reason: "等待新进程启动",
        policy: {
            mode: "FIXED",
            revision: 1,
            fixed: 2,
            minimum: 1,
            maximum: 4,
            scaleUpSeconds: 30,
            idleSeconds: 600,
            cooldownSeconds: 180,
        },
    };
}

test("按进程报告显示启动中、执行、排空和销毁状态，离线不报告实际数量", async () => {
    const pool = dynamicPool();
    pool.members.push({ name: "wi-" + "d".repeat(20), pid: null, busy: false });
    const panel = await mount("WorkerPoolPanel", { pool, now });
    const html = await panel.render();
    assert.match(html, /实际进程\s*<strong[^>]*>2</);
    assert.match(html, /目标实例\s*<strong[^>]*>2</);
    assert.match(html, /主机上限\s*<strong[^>]*>16</);
    assert.match(
        html,
        /wi-aaaaaaaa<.*运行中 · 空闲.*PID 123.*wi-aaaaaaaaaaaaaaaaaaaa/s,
    );
    assert.match(html, /正在排空.*PID 456/s);
    assert.match(html, /启动中/);
    assert.match(html, /销毁中/);
    assert.match(html, /等待时间达到阈值/);
    const stale = await mount("WorkerPoolPanel", { pool, now: now + 45001 });
    const last = await stale.render();
    assert.match(
        last,
        /管理进程离线.*实际进程\s*<strong[^>]*>—<.*上次 PID 123/s,
    );
    assert.doesNotMatch(last, /运行中 · 空闲/);
    assert.doesNotMatch(last, /保存实例策略/);
    const settings = await mount("WorkerPoolPanel", {
        pool,
        now: now + 45001,
        view: "settings",
    });
    assert.match(await settings.render(), /<fieldset[^>]*disabled/);
});

test("管理页清空全部实例后仍保留管理入口，刷新失败标记离线，旧版无池接口不显示", async (t) => {
    const pool = { ...dynamicPool(), members: [], enabled: [] };
    pool.policy.mode = "AUTO";
    pool.policy.minimum = 0;
    let status = 200;
    t.mock.method(globalThis, "fetch", async (url) => {
        if (url.endsWith("/worker-pools"))
            return Response.json({ data: [pool] }, { status });
        if (url.endsWith("/environment"))
            return Response.json({ data: { executor: "HTTP_WORKER" } });
        return Response.json({ data: [] });
    });
    const settingsPage = await mount("BuildEnvironmentStatus", {
        management: true,
        settings: true,
    });
    assert.equal(settingsPage.state.showQueue.value, false);
    await settingsPage.state.refresh();
    assert.match(await settingsPage.render(), /常驻实例数.*最大实例数/s);

    const changes = [];
    const panel = await mount("BuildEnvironmentStatus", {
        management: true,
        onSettings: (active) => changes.push(active),
    });
    await panel.state.refresh();
    const page = await panel.render();
    assert.match(page, /当前没有 Worker 执行进程/);
    assert.match(page, /目标 linux\/arm64.*内存可用 10 GiB \/ 16 GiB/s);
    assert.doesNotMatch(page, /常驻实例数|保存实例策略/);
    panel.state.selectView("settings");
    const settings = await panel.render();
    assert.match(settings, /常驻实例数.*最大实例数/s);
    assert.doesNotMatch(settings, /当前没有 Worker 执行进程|资源趋势/);
    panel.state.selectView("nodes");
    assert.deepEqual(changes, [true, false]);
    assert.doesNotMatch(page, /暂无 Worker 上报|尚未收到预检报告/);
    const compact = await mount("BuildEnvironmentStatus", {
        management: false,
    });
    await compact.state.refresh();
    const summary = await compact.render();
    assert.match(summary, /空闲待命，按需启动/);
    assert.doesNotMatch(
        summary,
        /保存实例策略|暂无 Worker 上报|尚未收到预检报告/,
    );
    status = 503;
    await panel.state.refresh();
    assert.match(await panel.render(), /刷新失败.*状态。下方为上次同步的记录/s);
    status = 404;
    await panel.state.refresh();
    const legacy = await panel.render();
    assert.doesNotMatch(legacy, /实例池|暂时无法读取/);
    assert.match(legacy, /暂无 Worker 上报/);
});

test("保存与轮询重叠时合并补读一次，区分目标、实际和排空状态", async (t) => {
    const pool = dynamicPool();
    const first = Promise.withResolvers();
    let reads = 0;
    t.mock.method(globalThis, "fetch", async (url) => {
        if (url.endsWith("/environment"))
            return Response.json({ data: { executor: "HTTP_WORKER" } });
        if (!url.endsWith("/worker-pools")) return Response.json({ data: [] });
        if (++reads === 1) return first.promise;
        return Response.json({ data: [{ ...pool, enabled: [pool.enabled[0]] }] });
    });
    const { state } = await mount("BuildEnvironmentStatus", { management: true });
    const poll = state.refresh();
    state.refreshAfterSave();
    state.refreshAfterSave();
    first.resolve(Response.json({ data: [pool] }));
    await poll;
    assert.equal(reads, 2);
    const panel = await mount("WorkerPoolPanel", {
        pool: state.activePool.value,
        now,
        view: "settings",
    });
    assert.match(await panel.render(), /目标实例 1 · 实际进程 2.*等待退出 1/s);
});

test("模式切换仅提交当前模式字段，固定数量可为零，自动模式和修订均受校验", async (t) => {
    const pool = dynamicPool();
    const submissions = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url.endsWith("/csrf"))
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        assert.equal(url, "/api/admin/builds/worker-pools/mac-prod");
        assert.equal(options.method, "PUT");
        assert.equal(options.headers.get("X-CSRF"), "test");
        const body = JSON.parse(options.body);
        submissions.push(body);
        return Response.json({
            data: { ...body, revision: body.revision + 1 },
        });
    });
    const { state, render } = await mount("WorkerPoolPanel", {
        pool,
        now,
        view: "settings",
    });
    const change = async (values) => {
        Object.assign(state.draft.value, values);
        await state.save();
    };
    await change({ fixed: 17 });
    await change({ fixed: "" });
    await change({ mode: "AUTO", minimum: 5, maximum: 4 });
    assert.match(await render(), /常驻实例数不能超过最大实例数/);
    await change({ minimum: -1 });
    await change({ minimum: 1, idleSeconds: 29 });
    await change({ idleSeconds: 600, scaleUpSeconds: 4 });
    await change({ scaleUpSeconds: 30, cooldownSeconds: 3601 });
    assert.equal(submissions.length, 0);
    await change({ cooldownSeconds: 180, minimum: 0, maximum: 8 });
    assert.deepEqual(submissions[0], {
        ...pool.policy,
        mode: "AUTO",
        minimum: 0,
        maximum: 8,
    });
    await change({ mode: "DRAIN" });
    assert.deepEqual(submissions[1], {
        ...submissions[0],
        revision: 2,
        mode: "DRAIN",
    });
    await change({ mode: "FIXED", fixed: 0 });
    assert.deepEqual(submissions[2], {
        ...submissions[1],
        revision: 3,
        mode: "FIXED",
        fixed: 0,
    });
    assert.equal(state.dirty.value, false);
});

test("其他管理员修改策略时保留未提交草稿，禁止覆盖服务器修订", async (t) => {
    const { reactive, nextTick } = await import("vue");
    const pool = reactive(dynamicPool());
    const { state, render } = await mount("WorkerPoolPanel", {
        pool,
        now,
        view: "settings",
    });
    state.draft.value.fixed = 3;
    pool.policy = { ...pool.policy, revision: 2, fixed: 4 };
    await nextTick();
    assert.match(await render(), /当前编辑内容已保留/);
    assert.equal(state.draft.value.fixed, 3);
    const fetch = t.mock.method(globalThis, "fetch", async () =>
        Response.json({ data: null }),
    );
    await state.save();
    assert.equal(fetch.mock.callCount(), 0);
    state.reset();
    assert.equal(state.draft.value.fixed, 4);
    assert.equal(state.dirty.value, false);
});

function managedPool() {
    const pool = dynamicPool();
    Object.assign(pool.policy, {
        mode: "AUTO",
        scaleUpCooldownSeconds: 30,
        startupTimeoutSeconds: 60,
        startupRetries: 3,
        cacheLimitMiB: 4096,
        cacheRetentionDays: 7,
    });
    pool.members.push({
        name: pool.enabled[1],
        busy: false,
        pid: null,
        failures: 2,
        retryAt: now + 30000,
    });
    pool.events.push({ at: now, action: "启动失败", detail: "准备重试" });
    pool.stats = {
        starts: 9,
        startupFailures: 1,
        averageStartupMillis: 950,
        averageQueueMillis: 13000,
        recoveries: 2,
        destroyed: 7,
        cleanupPending: 3,
        containersRemoved: 6,
        directoriesRemoved: 5,
        cacheBytesRemoved: GiB,
        cacheHits: 3,
        cacheMisses: 1,
        cleanupErrors: 0,
    };
    pool.trend = [0, 1, 2].map((i) => ({
        at: now - (2 - i) * 60000,
        cpuPercent: [25, null, 0][i],
        availableBytes: GiB * (i + 1),
        freeBytes: 50 * GiB,
        dockerUsedBytes: null,
        running: 2,
        busy: i,
    }));
    return pool;
}

test("启动和缓存统计区分无样本、缺测、零命中，趋势按时间断开未上报的区段", () => {
    assert.equal(poolRate(0, 0), "暂无样本");
    assert.equal(poolRate(null, 0), "未上报");
    assert.equal(poolRate(0, 3), "0%");
    const { trend } = managedPool();
    assert.equal(poolTrend(trend, "dockerUsedBytes", now), null);
    const cpu = poolTrend(trend, "cpuPercent", now);
    assert.equal(cpu.peak, 25);
    assert.equal(cpu.marker.y, 45);
    assert.equal(cpu.path.includes("L"), false);
    assert.equal(poolTrend(trend, "cpuPercent", now - 60000).marker, undefined);
    trend[2].at += 300000;
    const mem = poolTrend(trend, "availableBytes", now);
    assert.equal(mem.path.match(/M/g).length, 2);
    assert.equal(mem.path.match(/L/g).length, 1);
});

test("实例池显示重试时间、伸缩告警与累计统计，切换采样点不混淆当前状态和历史", async () => {
    const pool = managedPool();
    const { render } = await mount("WorkerPoolPanel", { pool, now });
    const html = await render();
    assert.match(html, /繁忙实例\s*<strong[^>]*>1</);
    assert.match(html, /等待重试.*已失败 2 次.*下次重试.*北京时间/s);
    assert.match(html, /1 条需关注/);
    assert.doesNotMatch(html, /启动成功率|缓存命中率|保存实例策略/);
    const monitor = await mount("WorkerPoolPanel", {
        pool,
        now,
        view: "monitor",
    });
    const chart = await monitor.render();
    assert.doesNotMatch(chart, /保存实例策略|执行实例|查看采样|<select/);
    assert.match(chart, /启动成功率.*90%.*950 毫秒.*13 秒/s);
    assert.match(chart, /缓存命中率.*75%.*1 GiB/s);
    assert.match(chart, /当前待清理实例.*3/s);
    const stale = await mount("WorkerPoolPanel", { pool, now: now + 45001 });
    assert.doesNotMatch(await stale.render(), /下次重试|3 个实例待清理/);
    const metrics = await mount("ResourceTrends", {
        lines: [["cpuPercent", "主机 CPU", value => value + "%", "#087b74"]],
        samples: pool.trend,
        stale: false,
    });
    assert.match(await metrics.render(), /主机 CPU趋势，选中值 0%，峰值 25%/);
    metrics.state.pinSample(pool.trend[1].at);
    assert.match(
        await metrics.render(),
        /主机 CPU趋势，选中值 未上报，峰值 25%/,
    );
    metrics.state.showLatest();
    assert.match(await metrics.render(), /主机 CPU趋势，选中值 0%，峰值 25%/);
    const empty = await mount("WorkerPoolMetrics", {
        stats: pool.stats,
        samples: [],
        stale: false,
    });
    assert.match(await empty.render(), /暂无资源采样/);
});

test("悬停或键盘固定历史点时，趋势标题仍显示最新采样时间和进程数", async () => {
    const at = Date.parse("2026-12-29T03:44:39+08:00");
    const { state, render } = await mount("ResourceTrends", {
        lines: [["running", "实际进程", (n) => n + " 个", "#087b74"]],
        samples: [{ at, running: 2 }, { at: at + 60000, running: 1 }],
        stale: false,
    });
    const latest = /最新 03:45:39\s*<strong[^>]*>1 个<\/strong>/;
    state.hover({
        clientX: 0,
        pointerType: "mouse",
        currentTarget: { getBoundingClientRect: () => ({ left: 0, width: 100 }) },
    });
    const hovered = await render();
    assert.match(hovered, latest);
    assert.match(hovered, /历史 03:44:39 · 2 个/);
    state.stopHover();
    state.navigate({ key: "ArrowLeft", preventDefault() {} });
    const pinned = await render();
    assert.match(pinned, latest);
    assert.match(pinned, /已固定 03:44:39 · 2 个/);
    assert.match(pinned, /aria-valuetext="2026-12-29 03:44:39 2 个"/);
    state.navigate({ key: "Escape" });
    const cleared = await render();
    assert.doesNotMatch(cleared, /已固定|历史/);
    assert.match(cleared, /aria-valuetext="2026-12-29 03:45:39 1 个"/);
});

test("过期且末次采样缺测时，跨日固定的零值不会回填标题", async () => {
    const at = Date.parse("2026-12-28T23:59:30+08:00");
    const { state, render } = await mount("ResourceTrends", {
        lines: [["cpuPercent", "主机 CPU", percent, "#087b74"]],
        samples: [{ at, cpuPercent: 0 }, { at: at + 60000, cpuPercent: null }],
        stale: true,
    });
    state.pinSample(at);
    const html = await render();
    assert.match(html, /上次 00:00:30\s*<strong[^>]*>未上报<\/strong>/);
    assert.match(html, /已固定 12-28 23:59:30 · 0%/);
});

test("扩容冷却、缩容冷却、启动和缓存预算分别校验；排空时不误保存隐藏中的草稿", async (t) => {
    const pool = managedPool();
    const submissions = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url.endsWith("/csrf"))
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        const body = JSON.parse(options.body);
        submissions.push(body);
        return Response.json({
            data: { ...body, revision: body.revision + 1 },
        });
    });
    const { state, render } = await mount("WorkerPoolPanel", {
        pool,
        now,
        view: "settings",
    });
    assert.match(
        await render(),
        /扩容冷却.*缩容冷却.*启动超时.*启动重试次数.*缓存上限.*缓存保留/s,
    );
    for (const [name, bad] of [
        ["scaleUpCooldownSeconds", 4],
        ["cooldownSeconds", 3601],
        ["startupTimeoutSeconds", 9],
        ["startupRetries", 11],
        ["cacheLimitMiB", 255],
        ["cacheRetentionDays", 366],
    ]) {
        state.draft.value[name] = bad;
        await state.save();
        assert.ok(state.invalid.value);
        state.reset();
    }
    assert.equal(submissions.length, 0);
    Object.assign(state.draft.value, {
        scaleUpCooldownSeconds: 15,
        cooldownSeconds: 240,
        startupRetries: 0,
        cacheLimitMiB: 1024,
    });
    await state.save();
    assert.deepEqual(submissions[0], {
        ...pool.policy,
        scaleUpCooldownSeconds: 15,
        cooldownSeconds: 240,
        startupRetries: 0,
        cacheLimitMiB: 1024,
    });
    Object.assign(state.draft.value, {
        mode: "DRAIN",
        startupRetries: 5,
        cacheRetentionDays: 14,
        scaleUpCooldownSeconds: 30,
    });
    await state.save();
    assert.deepEqual(submissions[1], {
        ...submissions[0],
        mode: "DRAIN",
        revision: 2,
    });
});

test("刷新不切换当前实例池，受管节点只出现一次，节点、监控和配置各自展示", async (t) => {
    const a = managedPool();
    const b = {
        ...managedPool(),
        pool: "second",
        members: [],
        enabled: [],
        reason: "等待空闲回收",
    };
    const workers = [
        { ...worker(a.enabled[0]), taskId: "build12345" },
        worker("independent"),
    ];
    let pools = [a, b];
    t.mock.method(globalThis, "fetch", async (url) =>
        Response.json({
            data: url.endsWith("/worker-pools")
                ? pools
                : url.endsWith("/workers")
                  ? workers
                  : url.endsWith("/environment")
                    ? { executor: "HTTP_WORKER" }
                    : [],
        }),
    );
    const { state, render } = await mount("BuildEnvironmentStatus", {
        management: true,
    });
    await state.refresh();
    assert.deepEqual(
        state.independent.value.map((w) => w.name),
        ["independent"],
    );
    assert.match(await render(), /执行实例.*build1234.*独立节点.*independent/s);
    pools = [b, a];
    await state.refresh();
    assert.equal(state.activePool.value.pool, a.pool);
    state.selectedPool.value = b.pool;
    const other = await render();
    assert.match(other, /等待空闲回收/);
    assert.doesNotMatch(other, /build1234/);
    state.selectView("monitor");
    const monitor = await render();
    assert.match(monitor, /运行统计与资源趋势/);
    assert.doesNotMatch(monitor, /执行实例|保存实例策略|independent/);
    state.openPolicy();
    const settings = await render();
    assert.match(settings, /常驻实例数.*保存实例策略/s);
    assert.doesNotMatch(settings, /运行统计与资源趋势|执行实例|independent/);
    state.queue.value = true;
    assert.doesNotMatch(await render(), /保存实例策略/);
});
