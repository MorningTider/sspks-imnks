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
const confirm = await vite.ssrLoadModule("/src/utils/adminConfirmation.ts");
const endpoint = "/api/admin/packages/pkg%2B1/trusted-import";
const sha256 = "a1".repeat(32);
const source = "https://downloads.example/release/checksums.txt";
const target = { model: "example", arch: "r1000", firmware: "7.2-60000" };
const artifact = {
    id: "pkg+1",
    package_id: "alpha",
    version: "4.0",
    arch: "x86_64",
    sha256,
    state: "DRAFT",
    sources: ["MANUAL"],
};
const review = {
    id: "review-1",
    sha256,
    source,
    ...target,
    actor: "author",
    createdAt: 1800000000000,
    status: "VERIFIED",
    message: "测试结果",
    reviewer: null,
    reviewedAt: null,
    scope: "REPLAY",
    checks: [{ id: "deps", status: "PASSED", detail: "依赖满足" }],
};
const initial = {
    enabled: true,
    eligible: true,
    reason: "",
    targets: [target],
    current: null,
    history: [],
};

async function panel(t, callback, pkg = artifact) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        const method = options.method ?? "GET";
        if (method !== "GET")
            assert.equal(options.headers.get("X-CSRF"), "test");
        assert.equal(options.cache, "no-store");
        calls.push([
            url,
            method,
            options.body ? JSON.parse(options.body) : null,
        ]);
        const data = callback(url);
        return data instanceof Response ? data : Response.json({ data });
    });
    const { default: component } = await vite.ssrLoadModule(
        "/src/components/TrustedImportPanel.vue",
    );
    let state;
    const wrapper = {
        ...component,
        setup(props, ctx) {
            state ??= component.setup(props, ctx);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, { artifact: pkg }));
    await render();
    assert.deepEqual(calls, []);
    await state.refresh();
    return { state, render, calls };
}

test("直传草稿不预填来源与摘要，只有独立摘要、公开 HTTPS 地址、明确目标及人工确认才提交", async (t) => {
    const { state, render, calls } = await panel(t, (url) =>
        url.endsWith("/verify")
            ? { ...initial, current: { ...review, status: "RUNNING" } }
            : initial,
    );
    assert.equal(state.digest.value, "");
    assert.equal(state.source.value, "");
    state.source.value = source;
    state.digest.value = sha256;
    assert.equal(state.canSubmit.value, false);
    state.target.value = target;
    for (const invalid of [
        "http://files.example/r",
        "https://user@example.test/r",
        "https://example.test/r?a=1",
        "https://example.test/r#part",
        "https://example.test:0/r",
        "https://example.test/" + "a".repeat(1024),
    ]) {
        state.source.value = invalid;
        assert.equal(state.canSubmit.value, false);
        await state.verify();
    }
    state.source.value = source;
    state.digest.value = "ff".repeat(32);
    await state.verify();
    assert.match(await render(), /摘要不一致/);
    assert.deepEqual(calls, [[endpoint, "GET", null]]);
    state.digest.value = sha256.toUpperCase();
    const cancelled = state.verify();
    confirm.finishAdminConfirmation(false);
    await cancelled;
    assert.equal(calls.length, 1);
    const pending = state.verify();
    assert.match(confirm.pendingConfirmation.value.message, /alpha/);
    confirm.finishAdminConfirmation(true);
    await pending;
    assert.deepEqual(calls[1], [
        endpoint + "/verify",
        "POST",
        { source, sha256, ...target, confirmed: true },
    ]);
    assert.match(await render(), /核验中/);
    await state.approve();
    assert.equal(calls.length, 2);
});

test("仅按当前核验编号批准和撤销，授权后不自动签发、审批或发布", async (t) => {
    const approved = {
        ...review,
        status: "APPROVED",
        reviewer: "operator",
        reviewedAt: 1800000010000,
    };
    const { state, render, calls } = await panel(t, (url) => {
        if (url.endsWith("/approve")) return { ...initial, current: approved };
        if (url.endsWith("/revoke"))
            return {
                ...initial,
                current: { ...approved, status: "REVOKED" },
                history: [
                    {
                        ...review,
                        id: "previous-review",
                        status: "FAILED",
                        message: "前次失败",
                    },
                ],
            };
        return { ...initial, current: review };
    });
    assert.match(await render(), /依赖满足/);
    assert.match(await render(), /未验证跨版本迁移/);
    const granting = state.approve();
    assert.match(confirm.pendingConfirmation.value.message, /4.0/);
    confirm.finishAdminConfirmation(true);
    await granting;
    assert.match(await render(), /operator/);
    const revoking = state.revoke();
    confirm.finishAdminConfirmation(true);
    await revoking;
    assert.deepEqual(calls, [
        [endpoint, "GET", null],
        ...["approve", "revoke"].map((action) => [
            endpoint + "/" + action,
            "POST",
            { reviewId: "review-1", confirmed: true },
        ]),
    ]);
    const html = await render();
    assert.match(html, /已撤销/);
    assert.match(html, /前次失败/);
});

test("来源不合格、策略关闭、摘要冲突、核验失效或运行中均不能授权", async (t) => {
    let data;
    const { state, render, calls } = await panel(t, () => data ?? initial);
    for (const overrides of [
        { eligible: false },
        { enabled: false },
        { current: { ...review, sha256: "b".repeat(64) } },
        ...["RUNNING", "FAILED", "STALE", "REVOKED"].map((status) => ({
            current: { ...review, status },
        })),
    ]) {
        data = { ...initial, current: review, ...overrides };
        await state.refresh();
        await state.approve();
        assert.doesNotMatch(await render(), /批准可信导入/);
    }
    assert.ok(calls.every(([, method]) => method === "GET"));
});

test("核验读取失败时禁止沿用旧结果，重试后可恢复，已发布的版本不可直接撤销", async (t) => {
    let data = { ...initial, eligible: false, current: review };
    const { state, render, calls } = await panel(t, () => data, {
        ...artifact,
        package_id: "beta",
        state: "PUBLISHED",
    });
    data = Response.json({ msg: "无权读取" }, { status: 403 });
    await state.refresh();
    assert.match(await render(), /无权读取/);
    await state.approve();
    data = {
        ...initial,
        enabled: false,
        eligible: false,
        current: { ...review, status: "APPROVED" },
    };
    await state.refresh();
    assert.match(await render(), /下架/);
    await state.revoke();
    assert.ok(calls.every(([, method]) => method === "GET"));
});

test("核验目标消失时清空选择，审批冲突需刷新并重新确认新记录", async (t) => {
    let data = initial;
    const { state, render, calls } = await panel(t, (url) =>
        url.endsWith("/approve")
            ? Response.json({ msg: "审核记录有变更" }, { status: 409 })
            : data,
    );
    state.target.value = target;
    data = { ...initial, targets: [] };
    await state.refresh();
    assert.match(await render(), /暂无可用的 DSM 目标/);
    assert.equal(state.target.value, undefined);
    data = { ...initial, current: review };
    await state.refresh();
    const pending = state.approve();
    confirm.finishAdminConfirmation(true);
    await pending;
    assert.match(await render(), /审核记录有变更/);
    assert.doesNotMatch(await render(), /批准可信导入/);
    data = { ...initial, current: { ...review, id: "another-review" } };
    await state.refresh();
    assert.match(await render(), /批准可信导入/);
    assert.deepEqual(
        calls.filter(([, method]) => method === "POST"),
        [
            [
                endpoint + "/approve",
                "POST",
                { reviewId: "review-1", confirmed: true },
            ],
        ],
    );
});

test("可信导入关闭后仍可撤销下架版本的授权，服务端允许时可以重新核验", async (t) => {
    const approved = {
        ...review,
        status: "STALE",
        reviewer: "operator",
        reviewedAt: 1800000002000,
    };
    let data = {
        ...initial,
        enabled: false,
        eligible: false,
        current: approved,
    };
    const { state, render, calls } = await panel(t, () => data, {
        ...artifact,
        state: "UNLISTED",
    });
    assert.match(await render(), /撤销授权/);
    data = {
        ...data,
        current: {
            ...approved,
            status: "REVOKED",
            revokedBy: "tester",
            revokedAt: 1800000005000,
        },
    };
    const revoking = state.revoke();
    confirm.finishAdminConfirmation(true);
    await revoking;
    assert.equal(calls[1][0], endpoint + "/revoke");
    assert.match(await render(), /tester/);
    assert.doesNotMatch(await render(), /提交隔离核验/);
    data = { ...initial, current: data.current };
    await state.refresh();
    assert.match(await render(), /提交隔离核验/);
    data = { ...initial, current: { ...review, status: "STALE" } };
    await state.refresh();
    assert.match(await render(), /提交隔离核验/);
    assert.equal(state.digest.value, "");
    data = { ...initial, current: review };
    await state.refresh();
    assert.match(await render(), /批准可信导入/);
});
