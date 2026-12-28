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
