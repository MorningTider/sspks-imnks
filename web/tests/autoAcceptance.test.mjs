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

test("流程跟踪在已完成的运行下直接显示校验节点的验收范围", async () => {
    const { default: Monitor } = await vite.ssrLoadModule(
        "/src/components/WorkflowRunMonitor.vue",
    );
    const run = {
        id: "flow",
        state: "SUCCEEDED",
        steps: [{ id: "verify", kind: "VERIFY_SPK", after: [] }],
        nodes: [
            {
                id: "verify",
                state: "SUCCEEDED",
                log: [],
                message: "仅完成静态校验，未启动应用，未验证实际数据读写。",
            },
        ],
    };
    const rendered = await renderToString(
        h(Monitor, {
            run,
            title: () => "本次校验",
            labels: { SUCCEEDED: "完成" },
            active: "verify",
            status: () => "完成",
            graph: true,
            follow: false,
        }),
    );
    assert.match(rendered, /应用验收范围/);
    assert.match(rendered, /仅完成静态校验，未启动应用/);
    assert.doesNotMatch(rendered, /验收通过/);
});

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

function mockRequests(t, responses) {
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
    return calls;
}

async function mount(t, responses, initialProjectId = projects[1].id) {
    const calls = mockRequests(t, responses);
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
        required: ["restart", "install", "uninstall"],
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
    assert.match(editor, /候选包全新安装/);
    assert.match(editor, /候选包卸载/);
    assert.match(editor, /不会操作 NAS/);
    assert.equal(checkLabel("install"), "候选包全新安装");
    assert.equal(checkLabel("uninstall"), "候选包卸载");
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

test("已审批模板复制后允许覆盖端口、绑定精确修订，模板变更不影响项目；可载入历史策略", async (t) => {
    const origin = {
        id: "shared",
        revision: 3,
        name: "Web 服务",
        approvedBy: "reviewer",
        policy: { required: ["http"], port: 8080 },
    };
    const stored = {
        ...overview,
        revision: 3,
        policy: { required: ["http"], port: 8090, ai: false },
        history: [
            {
                revision: 3,
                templateId: "shared",
                templateRevision: 3,
                templateName: "Web 服务",
            },
            { revision: 2 },
        ],
    };
    const { state, calls, render } = await mount(t, [
        projects,
        overview,
        stored,
        overview.policy,
    ]);
    await state.useTemplate(origin);
    assert.equal(state.dirty.value, true);
    assert.equal(state.screen.value, "policy");
    assert.match(await render(), /Web 服务/);
    state.draft.value = JSON.stringify({
        ...JSON.parse(state.draft.value),
        port: 8090,
    });
    await state.save();
    assert.deepEqual(calls.at(-1), [
        endpoint,
        "PUT",
        {
            revision: 2,
            policy: stored.policy,
            template: { id: "shared", revision: 3 },
        },
    ]);
    assert.equal(state.dirty.value, false);
    await state.restore(stored.history[1]);
    assert.deepEqual(calls.at(-1), [
        endpoint + "/revisions/2",
        "GET",
        undefined,
    ]);
    assert.equal(JSON.parse(state.draft.value).mode, "AUTO");
    assert.equal(state.dirty.value, true);
    assert.equal(state.reference.value, undefined);
    assert.equal(origin.policy.port, 8080);
});

test("模板导出只保留名称和声明，拒绝导入审批状态、额外字段和模型凭据", async () => {
    const { parseBundle, exportBundle } = await vite.ssrLoadModule(
        "/src/utils/acceptanceTemplates.ts",
    );
    const template = {
        name: "HTTP",
        policy: { required: ["http"] },
        id: "secret",
        actor: "admin",
        approvedBy: "reviewer",
        revision: 3,
    };
    const exported = exportBundle(template);
    assert.deepEqual(JSON.parse(exported), {
        schemaVersion: 1,
        name: "HTTP",
        policy: template.policy,
    });
    assert.deepEqual(parseBundle(exported), {
        name: "HTTP",
        policy: template.policy,
    });
    for (const invalid of [
        { approvedBy: "evil" },
        { schemaVersion: 2 },
        { policy: { aiProvider: "private" } },
        { policy: { foo: "bar" } },
        { policy: { port: -1 } },
    ]) {
        assert.throws(() =>
            parseBundle(
                JSON.stringify({ ...JSON.parse(exported), ...invalid }),
            ),
        );
    }
});

test("模板库支持预览、审批、引用和从旧版本回滚为待审批修订", async (t) => {
    const { default: Panel } = await vite.ssrLoadModule(
        "/src/components/AcceptanceTemplatesPanel.vue",
    );
    const { finishAdminConfirmation } = await vite.ssrLoadModule(
        "/src/utils/adminConfirmation.ts",
    );
    const library = "/api/admin/verification-templates";
    const first = {
        id: "shared",
        name: "Web 服务",
        revision: 1,
        policy: { required: ["http"], port: 8080 },
    };
    const approved = { ...first, approvedBy: "reviewer" };
    const second = {
        ...first,
        revision: 2,
        policy: { ...first.policy, port: 9090 },
    };
    const calls = mockRequests(t, [
        [],
        { ...entry, status: "PREVIEW" },
        first,
        approved,
        second,
        approved,
        { ...first, revision: 3 },
    ]);
    const applied = [];
    let state;
    const app = createRenderer({
        createComment: () => ({}),
        insert() {},
        remove() {},
    }).createApp({
        setup(_, ctx) {
            state = Panel.setup(
                {
                    projectId: projects[1].id,
                    revision: overview.revision,
                    artifact: overview.artifact,
                    projectDraft: JSON.stringify(overview.policy),
                    disabled: false,
                },
                {
                    ...ctx,
                    emit(event, value) {
                        if (event === "apply") applied.push(value);
                    },
                },
            );
            return () => null;
        },
    });
    app.provide(ssrContextKey, { modules: new Set() });
    t.after(() => app.unmount());
    app.mount({});
    await setImmediate();
    assert.deepEqual(calls, [[library, "GET", undefined]]);
    state.name.value = first.name;
    state.policy.value = JSON.stringify(first.policy);
    await nextTick();
    await state.previewTemplate();
    assert.equal(state.preview.value.status, "PREVIEW");
    assert.deepEqual(calls.at(-1), [
        endpoint + "/preview",
        "POST",
        { revision: 2, artifactId: "current", policy: first.policy },
    ]);
    await state.save();
    assert.deepEqual(calls.at(-1), [
        library,
        "POST",
        { revision: 0, name: first.name, policy: first.policy },
    ]);
    assert.equal(state.preview.value, undefined);
    state.apply();
    assert.equal(applied.length, 0);
    const approval = state.approve();
    finishAdminConfirmation(true);
    await approval;
    assert.deepEqual(calls.at(-1), [library + "/shared/1/approve", "POST", {}]);
    state.apply();
    assert.deepEqual(applied, [approved]);
    state.policy.value = JSON.stringify(second.policy);
    await state.save();
    assert.deepEqual(calls.at(-1), [
        library + "/shared",
        "PUT",
        { revision: 1, name: second.name, policy: second.policy },
    ]);
    await state.choose({ target: { value: "shared/1" } });
    const rollback = state.save();
    finishAdminConfirmation(true);
    await rollback;
    assert.deepEqual(calls.at(-1), [
        library + "/shared",
        "PUT",
        { revision: 2, name: first.name, policy: first.policy },
    ]);
    assert.equal(state.selected.value.revision, 3);
    assert.equal(state.selected.value.approvedBy, undefined);
    assert.equal(state.problem.value, "");
});

test("受信绑定按来源和协议筛选，刷新失败时清除旧结果，全程只读", async (t) => {
    const { default: Panel } = await vite.ssrLoadModule(
        "/src/components/TrustedBindingsPanel.vue",
    );
    const endpoint = "/api/admin/verification-bindings";
    const rows = [
        {
            packageId: "service-a",
            rule: "health",
            platform: "linux/arm64",
            phase: "verify",
            protocol: "HTTP",
            source: "OPERATOR",
        },
        {
            packageId: "service-b",
            rule: "database",
            platform: "linux/amd64",
            phase: "upgrade",
            protocol: "MIGRATION",
            source: "BASELINE",
        },
    ];
    const calls = mockRequests(t, [rows, new Response("", { status: 503 }), []]);
    let state;
    const app = createRenderer({
        createComment: () => ({}),
        insert() {},
        remove() {},
    }).createApp({
        setup(_, ctx) {
            state = Panel.setup({}, ctx);
            return () => null;
        },
    });
    app.provide(ssrContextKey, { modules: new Set() });
    t.after(() => app.unmount());
    app.mount({});
    await setImmediate();
    assert.equal(state.matches.value.length, 2);
    for (const query of ["数据库迁移", "升级迁入", "SERVICE-B"]) {
        state.filter.value = query;
        assert.deepEqual(state.matches.value, [rows[1]]);
    }
    state.filter.value = "部署追加";
    assert.deepEqual(state.matches.value, [rows[0]]);
    await state.refresh();
    assert.ok(state.error.value);
    assert.equal(state.rows.value.length, 0);
    await state.refresh();
    assert.equal(state.error.value, "");
    assert.equal(state.matches.value.length, 0);
    assert.deepEqual(calls, Array(3).fill([endpoint, "GET", undefined]));
});

test("组合验收的模块版本和媒体断言在编辑后保留", () => {
    const content={modules:[{id:"process",revision:1},{id:"database",revision:3}],checks:[{id:"cover",phase:"VERIFY",path:"/cover",media:"png"}]};
    assert.deepEqual(parsePolicy(JSON.stringify(content)),content);
    assert.throws(()=>parsePolicy(JSON.stringify({...content,modules:[{id:"test",revision:-1}]})));
});
