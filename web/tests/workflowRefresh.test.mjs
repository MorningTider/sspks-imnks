import assert from "node:assert/strict";
import { after, test } from "node:test";
import { setImmediate } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { createRenderer, h, nextTick, reactive, ssrContextKey } from "vue";
import { renderToString } from "vue/server-renderer";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { default: Monitor } = await vite.ssrLoadModule(
    "/src/pages/AdminWorkflowMonitorPage.vue",
);
const { default: Checks } = await vite.ssrLoadModule(
    "/src/components/WorkflowScheduleHistory.vue",
);
const { default: Replay } = await vite.ssrLoadModule(
    "/src/components/RecipeReplay.vue",
);
const { default: Logs } = await vite.ssrLoadModule(
    "/src/components/WorkflowBuildMonitor.vue",
);

test("全局运行监控的两个视图共用一个刷新选项，项目调度记录可以独立选择", async () => {
    for (const view of ["runs", "checks"]) {
        const html = await renderToString(
            h({
                ...Monitor,
                setup(props, context) {
                    const state = Monitor.setup(props, context);
                    state.view.value = view;
                    state.interval.value = 0;
                    return state;
                },
            }),
        );
        assert.equal(html.match(/class="refresh-interval"/g)?.length, 1);
        assert.match(html, /<option value="0"[^>]* selected>关闭/);
        assert.equal(html.match(/>\s*刷新\s*<\/button>/g)?.length, 1);
    }
    const history = await renderToString(h(Checks, { projectId: "alpha" }));
    assert.match(history, /<option value="15"[^>]* selected>15 秒/);
});

// 挂载实际 setup，手动推进一次前台刷新，不依赖浏览器和真实等待时间。
async function mount(t, component, props, response) {
    const timers = new Map();
    globalThis.window = {
        setTimeout(callback, delay) {
            timers.set(callback, delay);
            return callback;
        },
        clearTimeout(id) {
            timers.delete(id);
        },
    };
    globalThis.document = Object.assign(new EventTarget(), {
        visibilityState: "visible",
        hidden: false,
    });
    const calls = [];
    const writes = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        calls.push(url);
        if ((options.method ?? "GET") !== "GET") writes.push(url);
        return Response.json({ data: await response(url) });
    });
    const renderer = createRenderer({
        createComment: () => ({}),
        insert() {},
        remove() {},
    });
    let state;
    const app = renderer.createApp({
        setup(_, context) {
            state = component.setup(props, context);
            return () => null;
        },
    });
    app.provide(ssrContextKey, { modules: new Set() });
    t.after(() => {
        app.unmount();
        delete globalThis.window;
        delete globalThis.document;
        assert.equal(timers.size, 0);
        assert.deepEqual(writes, []);
    });
    app.mount({});
    await setImmediate();
    return {
        state,
        calls,
        delays: () => [...timers.values()],
        tick: () => timers.keys().next().value(),
    };
}

test("上游检查服从监控页频率，暂停、补查和未提交的筛选不会触发意外查询", async (t) => {
    const props = reactive({ active: true, refreshSeconds: 10 });
    const { state, calls, delays, tick } = await mount(
        t,
        Checks,
        props,
        () => ({
            items: [],
            page: 1,
            pageSize: 20,
            total: 0,
        }),
    );
    assert.deepEqual(delays(), [10000]);
    state.keyword.value = "未提交";
    props.refreshSeconds = 60;
    await nextTick();
    assert.deepEqual(delays(), [60000]);
    assert.equal(calls.length, 1);
    await tick();
    assert.equal(calls.length, 2);
    assert.equal(calls[1], calls[0]);
    assert.equal(state.keyword.value, "未提交");
    state.retrying.value = "in-flight";
    await tick();
    assert.equal(calls.length, 2);
    state.retrying.value = "";
    props.active = false;
    await nextTick();
    assert.deepEqual(delays(), []);
    props.active = true;
    props.refreshSeconds = 0;
    await nextTick();
    document.dispatchEvent(new Event("visibilitychange"));
    assert.deepEqual(delays(), []);
    assert.equal(calls.length, 2);
    await state.refresh();
    assert.equal(calls.length, 3);
    assert.deepEqual(delays(), []);
});

test("试构建按所选频率刷新，结束后自动停止", async (t) => {
    let replayState = "QUEUED";
    const { state, calls, delays, tick } = await mount(
        t,
        Replay,
        { project: "beta", taskId: "custom-task" },
        () => [{ id: "change", replayState }],
    );
    assert.deepEqual(delays(), [5000]);
    state.interval.value = 0;
    await nextTick();
    assert.deepEqual(delays(), []);
    state.interval.value = 30;
    await nextTick();
    assert.deepEqual(delays(), [30000]);
    assert.equal(calls.length, 1);
    replayState = "SUCCEEDED";
    await tick();
    assert.equal(calls.length, 2);
    assert.deepEqual(delays(), []);
});

test("日志推送正常时跳过轮询，断开后恢复，关闭轮询仍可手动读取", async (t) => {
    let stream;
    const previous = globalThis.EventSource;
    globalThis.EventSource = class {
        constructor() {
            stream = this;
        }
        close() {}
    };
    t.after(() => {
        if (previous) globalThis.EventSource = previous;
        else delete globalThis.EventSource;
    });
    const { state, calls, delays, tick } = await mount(
        t,
        Logs,
        { buildId: "job" },
        (url) =>
            url.endsWith("/progress") ? { task: { state: "RUNNING" } } : [],
    );
    const reads = () => calls.filter((url) => url.endsWith("/progress")).length;
    state.interval.value = 15;
    await nextTick();
    assert.deepEqual(delays(), [15000]);
    stream.onmessage({ data: JSON.stringify({ text: "current log" }) });
    await tick();
    assert.equal(reads(), 1);
    stream.onerror();
    await tick();
    assert.equal(reads(), 2);
    state.interval.value = 0;
    await nextTick();
    assert.deepEqual(delays(), []);
    state.refreshLogs();
    await setImmediate();
    assert.equal(reads(), 3);
    assert.deepEqual(delays(), []);
});

test("构建历史只在等待取消时定时读取，完成后保留手动刷新", async (t) => {
    const { default: Tasks } = await vite.ssrLoadModule(
        "/src/components/BuildTaskPanel.vue",
    );
    let count = 1;
    const { state, calls, delays, tick } = await mount(
        t,
        Tasks,
        { mode: "history" },
        (url) =>
            url.includes("/history?")
                ? {
                      page: 1,
                      items: [],
                      projects: [],
                      stateCounts: [{ state: "CANCELLING", count }],
                  }
                : {},
    );
    const reads = () => calls.filter((url) => url.includes("/history?")).length;
    assert.deepEqual(delays(), [3000]);
    state.interval.value = 10;
    await nextTick();
    assert.deepEqual(delays(), [10000]);
    assert.equal(reads(), 1);
    count = 0;
    await tick();
    assert.equal(reads(), 2);
    assert.deepEqual(delays(), []);
    await state.refreshView();
    assert.equal(reads(), 3);
});

test("流程跟踪仅更新选中的运行，保留草稿，关闭后仍可手动刷新", async (t) => {
    const { default: Editor } = await vite.ssrLoadModule(
        "/src/pages/AdminWorkflowPage.vue",
    );
    const run = { id: "example", nodes: [], steps: [], state: "RUNNING" };
    const path = "/api/admin/upstream/projects/alpha/workflow/runs/example";
    const { state, calls, delays, tick } = await mount(t, Editor, {}, (url) =>
        url === path ? { ...run, state: "WAITING" } : [],
    );
    calls.length = 0;
    state.projectId.value = "alpha";
    state.configuration.value = { steps: [], revision: "unsaved" };
    state.showRun(run);
    state.approvalNote.value = "保留我的审批意见";
    state.interval.value = 60;
    await nextTick();
    assert.deepEqual(delays(), [60000]);
    assert.deepEqual(calls, []);
    await tick();
    assert.deepEqual(calls, [path]);
    assert.equal(state.selectedRun.value.state, "WAITING");
    assert.equal(state.configuration.value.revision, "unsaved");
    assert.equal(state.approvalNote.value, "保留我的审批意见");
    state.interval.value = 0;
    await nextTick();
    state.refreshRunView();
    await setImmediate();
    assert.deepEqual(delays(), []);
    assert.deepEqual(calls, [path, path]);
    assert.equal(state.historyChanged.value, 1);
});
