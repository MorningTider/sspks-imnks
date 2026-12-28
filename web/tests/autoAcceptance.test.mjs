import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { createRenderer, h, nextTick, ssrContextKey } from "vue";
import { setImmediate } from "node:timers/promises";
import { renderToString } from "vue/server-renderer";
import {
    adoptPlan,
    checkLabel,
    parsePolicy,
    policyProblem,
    summarizeChecks,
} from "../src/utils/autoAcceptance.ts";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { default: Page } = await vite.ssrLoadModule(
    "/src/pages/AdminAutoAcceptancePage.vue",
);
const projects = [
    { id: "other", name: "第二个项目" },
    { id: "flow A", parentName: "独立仓库", name: "测试流水线" },
];
const path = "/api/admin/upstream/projects";
const endpoint = path + "/flow%20A/auto-acceptance";
const provider = "test-provider";
const overview = {
    revision: 2,
    available: true,
    policy: { mode: "AUTO", ai: false },
    artifact: {
        id: "current",
        packageId: "demo-a",
        version: "2-1",
        sha256: "7".repeat(64),
    },
    reports: [],
    providers: [provider],
};
const checks = [
    { id: "archive", status: "PASSED", detail: "安装包结构正常" },
    { id: "http", status: "FAILED", detail: "服务超时" },
    { id: "files", status: "UNCOVERED", detail: "未检测到路径" },
    { id: "api", status: "SKIPPED", detail: "依赖检查失败" },
];
const entry = {
    id: "history",
    revision: 1,
    artifactId: "previous",
    runId: "run-id",
    createdAt: 1751200000000,
    status: "FAILED",
    aiStatus: "REJECTED",
    report: {
        schemaVersion: 1,
        packageId: "demo-a",
        version: "1-1",
        previousVersion: "1-0",
        scope: "CROSS",
        status: "FAILED",
        sha256: "8".repeat(64),
        fingerprint: "9".repeat(64),
        capabilities: ["http", "files"],
        evidence: [{ kind: "http", source: "INFO", value: "8080" }],
        checks,
        diagnostics: ["检查健康路径"],
        plan: { port: 8080 },
    },
};

async function mount(t, responses, initialProjectId = projects[1].id) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        calls.push([
            url,
            options.method ?? "GET",
            options.body && JSON.parse(options.body),
        ]);
        if (options.body) assert.equal(options.headers.get("X-CSRF"), "test");
        assert.ok(responses.length, "unexpected request " + url);
        const next = responses.shift();
        return next instanceof Response ? next : Response.json({ data: next });
    });
    let state;
    const wrapper = {
        ...Page,
        setup(input, context) {
            state ??= Page.setup(input, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, { initialProjectId }));
    // 真正挂载组合式函数，确保定时器挂载和卸载与实际页面一致。
    const timers = new Map();
    globalThis.window = {
        setTimeout(fn, ms) {
            timers.set(fn, ms);
            return fn;
        },
        clearTimeout(fn) {
            timers.delete(fn);
        },
    };
    globalThis.document = new EventTarget();
    const app = createRenderer({
        createComment: () => ({}),
        insert() {},
        remove() {},
    }).createApp({
        setup(_, ctx) {
            state = Page.setup({ initialProjectId }, ctx);
            return () => null;
        },
    });
    app.provide(ssrContextKey, { modules: new Set() });
    t.after(() => {
        app.unmount();
        delete globalThis.window;
        delete globalThis.document;
        assert.equal(timers.size, 0);
    });
    app.mount({});
    await setImmediate();
    return { state, render, calls, timers };
}

test("预览分析完整草稿，采纳后由用户保存，执行只引用已保存修订", async (t) => {
    const policy = {
        mode: "REQUIRED",
        ai: true,
        aiProvider: provider,
        required: ["restart"],
    };
    const preview = {
        ...entry,
        status: "PREVIEW",
        runId: null,
        aiStatus: "OFF",
        report: {
            ...entry.report,
            status: "PREVIEW",
            plan: { mode: "AUTO", port: 8080 },
        },
    };
    const saved = { ...policy, port: 8080 };
    const { state, calls, render } = await mount(t, [
        projects,
        overview,
        preview,
        { ...overview, revision: 3, policy: saved },
        entry,
    ]);
    assert.match(await render(), /独立仓库 \/ 测试流水线/);
    state.draft.value = JSON.stringify(policy);
    await state.run("current");
    assert.equal(calls.length, 2);
    await state.generate();
    const html = await render();
    assert.match(html, /尚未执行应用验收/);
    assert.match(html, /待验收/);
    assert.match(html, /未覆盖/);
    assert.match(html, /INFO/);
    assert.doesNotMatch(html, /通过 1|重验此版本/);
    state.adopt();
    assert.equal(state.screen.value, "policy");
    assert.equal(state.preview.value, undefined);
    assert.deepEqual(JSON.parse(state.draft.value), saved);
    const editor = await render();
    assert.match(editor, /接口响应/);
    assert.match(editor, /业务样本写入与读回/);
    await state.save();
    assert.equal(state.dirty.value, false);
    await state.run("current");
    assert.deepEqual(calls, [
        [path, "GET", undefined],
        [endpoint, "GET", undefined],
        [
            endpoint + "/preview",
            "POST",
            { revision: 2, policy, artifactId: "current" },
        ],
        [endpoint, "PUT", { revision: 2, policy: saved }],
        [endpoint + "/run", "POST", { revision: 3, artifactId: "current" }],
    ]);
});

test("验收报告区分未执行、未覆盖和失败，重验针对历史安装包并轮询后端", async (t) => {
    const running = {
        ...entry,
        id: "new",
        status: "RUNNING",
        report: null,
        runId: null,
    };
    const complete = {
        ...entry,
        id: "new",
        status: "UNCOVERED",
        report: {
            ...entry.report,
            status: "UNCOVERED",
            scope: "STATIC",
            checks: [],
        },
    };
    const { state, render, calls, timers } = await mount(t, [
        projects,
        { ...overview, reports: [entry] },
        running,
        { ...overview, reports: [complete, entry] },
    ]);
    const html = await render();
    for (const text of [
        "1-0 → 1-1",
        "历史配置",
        "AI 场景未被采纳",
        "未执行 1",
        "未覆盖 1",
        "通过 1",
        "失败 1",
        "检查健康路径",
        "流程跟踪",
        "重验此版本",
    ])
        assert.ok(html.includes(text), text);
    await state.run(state.selected.value.artifactId);
    assert.deepEqual(calls[2], [
        endpoint + "/run",
        "POST",
        { revision: 2, artifactId: "previous" },
    ]);
    assert.equal(state.canRun.value, false);
    assert.match(await render(), /报告会自动更新/);
    assert.deepEqual([...timers.values()], [4000]);
    state.interval.value = 0;
    await nextTick();
    assert.equal(timers.size, 0);
    assert.match(await render(), /请手动刷新查看进度/);
    state.interval.value = 60;
    await nextTick();
    assert.deepEqual([...timers.values()], [60000]);
    await timers.keys().next().value();
    assert.equal(timers.size, 0);
    state.interval.value = 4;
    assert.equal(state.canRun.value, true);
    assert.equal(state.selected.value.status, "UNCOVERED");
    assert.match(await render(), /未验证应用启动/);
});

test("未部署工具时可查看历史报告，但不能预览、保存或运行", async (t) => {
    const { state, render, calls } = await mount(t, [
        projects,
        { ...overview, available: false, reports: [entry] },
    ]);
    assert.match(await render(), /工具未就绪/);
    assert.match(await render(), /服务超时/);
    state.draft.value = '{"mode":"REQUIRED"}';
    await state.generate();
    await state.save();
    await state.run("current");
    assert.equal(calls.length, 2);
});

test("接口契约、随包回执和临时服务的备份恢复、重置分别展示", async (t) => {
    const stages = [
        "services.postgres.backup",
        "services.postgres.restore",
        "services.mysql.backup",
        "services.mysql.restore",
        "services.redis.reset",
        "services.rabbitmq.reset",
        "services.mysql",
    ];
    const uncovered = {
        ...entry,
        status: "UNCOVERED",
        report: {
            ...entry.report,
            status: "UNCOVERED",
            capabilities: ["delivery", "services"],
            evidence: [
                { kind: "contract", source: "git", value: "a".repeat(64) },
            ],
            checks: [
                {
                    id: "dependency.postgres",
                    status: "UNCOVERED",
                    detail: "缺少版本",
                },
                ...stages.map((id) => ({
                    id,
                    status: "PASSED",
                    detail: "完成",
                })),
            ],
        },
    };
    const { render } = await mount(t, [
        projects,
        { ...overview, reports: [uncovered] },
    ]);
    const html = await render();
    for (const text of [
        "随包迁移回执",
        "接口契约摘要",
        "PostgreSQL 依赖版本",
        "PostgreSQL · 备份",
        "PostgreSQL · 恢复并读回",
        "MySQL · 备份",
        "MySQL · 恢复并读回",
        "MySQL 实例读写",
        "Redis · 重置为空实例",
        "RabbitMQ · 重置为空实例",
        "仍允许流水线继续",
    ])
        assert.ok(html.includes(text), text);
    assert.equal(checkLabel("dependency.redis"), "Redis 依赖版本");
    assert.equal(checkLabel("services.redis.custom"), "services.redis.custom");
    assert.equal(checkLabel("services.other.reset"), "services.other.reset");
});

test("无包时仍可提前配置，版本冲突保留草稿，错误 JSON 不发请求", async (t) => {
    const { state, render, calls } = await mount(t, [
        projects,
        { ...overview, artifact: null },
        Response.json({ msg: "修订冲突" }, { status: 409 }),
    ]);
    assert.match(await render(), /暂无可用安装包/);
    await state.run(state.overview.value.artifact?.id);
    state.select("policy");
    state.draft.value = "{";
    assert.match(await render(), /JSON 格式有误/);
    await state.generate();
    await state.save();
    assert.equal(calls.length, 2);
    state.draft.value = '{"mode":"REQUIRED"}';
    await state.save();
    assert.equal(state.error.value, "修订冲突");
    assert.equal(state.dirty.value, true);
    assert.equal(JSON.parse(state.draft.value).mode, "REQUIRED");
    assert.equal(state.overview.value.revision, 2);
});

test("缺少项目权限时不误用其他项目，显式切换后隔离预览和报告", async (t) => {
    const { state, render, calls } = await mount(
        t,
        [projects, { ...overview, reports: [entry] }, overview],
        "missing",
    );
    assert.equal(calls.length, 1);
    assert.match(await render(), /不存在或无访问权限/);
    await state.changeProject({ target: { value: projects[1].id } });
    assert.match(await render(), /服务超时/);
    await state.changeProject({ target: { value: projects[0].id } });
    assert.equal(state.selected.value, undefined);
    assert.match(await render(), /还没有验收报告/);
    assert.equal(calls[2][0], path + "/other/auto-acceptance");
});

test("计划补齐遗漏字段并保留本项目场景、验收门槛与 AI 设置", () => {
    const first = { id: "read", phase: "VERIFY", path: "/one" };
    const second = { id: "verify", phase: "RESTART", path: "/two" };
    const merged = adoptPlan(
        {
            ai: true,
            aiProvider: "untrusted",
            required: ["http"],
            checks: [{ ...first, path: "/replace" }, second],
        },
        { required: ["process"], checks: [first] },
    );
    assert.deepEqual(merged, {
        ai: false,
        required: ["process"],
        checks: [first, second],
    });
    assert.deepEqual(summarizeChecks(checks), {
        PASSED: 1,
        FAILED: 1,
        SKIPPED: 1,
        UNCOVERED: 1,
    });
    for (const value of [
        "null",
        "[]",
        '{"unknown":1}',
        '{"services":[null]}',
        '{"checks":[{}]}',
        '{"required":["toString"]}',
    ])
        assert.throws(() => parsePolicy(value));
    for (const policy of [
        { ai: true },
        { retries: 3 },
        { port: 0 },
        { healthPath: "//remote" },
        { services: [{ kind: "mysql", version: "" }] },
        { checks: [first, first] },
    ])
        assert.ok(policyProblem(policy, [provider]));
});
