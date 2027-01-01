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
const { default: Panel } = await vite.ssrLoadModule(
    "/src/components/RepositoryRetentionPanel.vue",
);
const { pendingConfirmation, finishAdminConfirmation } =
    await vite.ssrLoadModule("/src/utils/adminConfirmation.ts");

const path = "/api/admin/repository/retention";
const packageId = "demo";
const query = "?packageId=demo";
const policy = {
    enabled: false,
    keepHistory: 2,
    minimumAgeDays: 0,
    dailyTime: "03:00",
};
const status = {
    packageId,
    ...policy,
    zone: "Asia/Shanghai",
    lastRunAt: "2026-12-01T19:00:00Z",
    lastDeleted: 4,
    lastFailed: 1,
};
const preview = {
    packageId,
    count: 103,
    sizeBytes: 1572864,
    items: [
        {
            id: "old",
            packageId: "demo",
            displayName: "示例",
            version: "1.8-3",
            arch: "armv8",
            sizeBytes: 4096,
            publishedAt: "2026-01-01T00:00:00Z",
        },
    ],
};

async function setup(t, handle, onChanged) {
    const requests = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf") {
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        }
        const method = options.method ?? "GET";
        if (method !== "GET") {
            assert.equal(options.headers.get("X-CSRF"), "test");
            assert.equal(
                options.headers.get("Content-Type"),
                "application/json",
            );
        }
        const body = options.body && JSON.parse(options.body);
        requests.push({ url, method, body });
        if (handle) return handle(method, url);
        return Response.json({
            data: method === "POST" ? preview : { ...status, ...body },
        });
    });
    let state;
    const component = {
        ...Panel,
        setup(props, context) {
            state ??= Panel.setup(props, context);
            return state;
        },
    };
    const render = () =>
        renderToString(
            h(component, { packageId, displayName: "示例", onChanged }),
        );
    await render();
    await state.load();
    return { state, render, requests };
}

test("每个套件行有独立清理入口，关闭再切换套件时显示正确的名称和 ID", async () => {
    const name = "/src/pages/AdminPackagesPage.vue";
    const { state, render } = await packageForm(name, { section: "packages" });
    assert.doesNotMatch(await render(), /清理策略/);
    const other = { ...artifact, id: "other", package_id: "example-main" };
    state.data.value = {
        items: [artifact, other],
        total: 2,
        page: 1,
        pageSize: 25,
        versionCounts: { "example-test": 1, "example-main": 1 },
    };
    const summary = await render();
    assert.equal(summary.match(/aria-haspopup="dialog"/g).length, 2);
    assert.match(
        summary,
        /查看版本.*清理策略 · example-test.*查看版本.*清理策略 · example-main/s,
    );
    assert.doesNotMatch(summary, /已发布版本清理策略/);
    state.openRetention(artifact);
    assert.match(
        await render(),
        /<dialog.*已发布版本清理策略.*Example.*套件 ID example-test/s,
    );
    state.closeRetention();
    assert.doesNotMatch(await render(), /<dialog/);
    state.openRetention(other);
    const dialog = (await render()).split("<dialog").at(-1);
    assert.match(dialog, /Example.*套件 ID example-main/s);
    assert.doesNotMatch(dialog, /example-test|全库/);
    state.closeRetention();
    state.data.value.items = [
        { ...artifact, state: "DELETING" },
        { ...other, state: "PURGED" },
    ];
    assert.doesNotMatch(await render(), /清理策略/);
    state.data.value.items = [artifact, other];
    state.selectedPackage.value = artifact;
    assert.doesNotMatch(await render(), /清理策略/);
    for (const section of ["upload", "reviews"]) {
        const hidden = await packageForm(name, { section });
        hidden.state.data.value = state.data.value;
        assert.doesNotMatch(await hidden.render(), /清理策略/);
    }
});

test("策略或预览数据属于另一套件时禁止误用", async (t) => {
    const { state, render, requests } = await setup(t, (method) =>
        Response.json({
            data:
                method === "GET"
                    ? status
                    : {
                          ...preview,
                          items: [{ ...preview.items[0], packageId: "other" }],
                      },
        }),
    );
    state.draft.value.enabled = true;
    await state.review();
    assert.match(await render(), /预览与当前套件不符/);
    assert.equal(state.preview.value, undefined);
    await state.save();
    assert.equal(requests.length, 2);
    const other = await packageForm(
        "/src/components/RepositoryRetentionPanel.vue",
        { packageId: "other", displayName: "另一个套件" },
    );
    await other.state.load();
    assert.match(await other.render(), /清理策略与当前套件不符/);
    assert.equal(other.state.draft.value, undefined);
    assert.equal(requests.at(-1).url, path + "?packageId=other");
});

test("两个套件的参数、执行结果和清理预览独立，地址按 ID 编码", async (t) => {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        calls.push(url);
        if (url === path + "?packageId=demo")
            return Response.json({
                data: { ...status, enabled: true, keepHistory: 5 },
            });
        if (url === path + "/preview?packageId=demo")
            return Response.json({ data: preview });
        return Response.json({
            data: {
                ...status,
                packageId: "a+b",
                lastRunAt: null,
                lastDeleted: 0,
                lastFailed: 0,
            },
        });
    });
    const panel = "/src/components/RepositoryRetentionPanel.vue";
    const first = await packageForm(panel, { packageId, displayName: "示例" });
    await first.state.load();
    await first.state.review();
    assert.equal(first.state.draft.value.keepHistory, 5);
    assert.equal(first.state.preview.value.count, 103);
    const next = await packageForm(panel, {
        packageId: "a+b",
        displayName: "示例",
    });
    await next.state.load();
    const html = await next.render();
    assert.match(html, /已关闭.*尚未执行/s);
    assert.doesNotMatch(html, /2026-12-02|103 个安装包/);
    assert.deepEqual(next.state.draft.value, policy);
    assert.equal(calls.at(-1), path + "?packageId=a%2Bb");
});

test("只读预览显示总数、空间、明细和最近结果，保存前复查预览与确认", async (t) => {
    const { state, render, requests } = await setup(t);
    assert.deepEqual(state.draft.value, policy);
    assert.deepEqual(requests[0], {
        url: path + query,
        method: "GET",
        body: undefined,
    });
    assert.match(await render(), /已下架的文件仍占用空间/);
    assert.match(await render(), /2026-12-02 03:00:00/);
    await state.review();
    const html = await render();
    assert.match(html, /103 个安装包，SPK 文件合计 1.5 MiB/);
    assert.match(html, /实际释放空间取决于文件系统和快照/);
    assert.match(html, /仅列出前 1 个/);
    assert.match(html, /示例.*demo.*1.8-3.*armv8.*2026-01-01 08:00:00.*4 KiB/s);
    assert.deepEqual(requests.at(-1), {
        url: path + "/preview" + query,
        method: "POST",
        body: policy,
    });
    state.draft.value.enabled = true;
    assert.equal(state.canSave.value, true);
    state.draft.value.keepHistory = 0;
    await state.save();
    assert.equal(state.preview.value, undefined);
    assert.equal(pendingConfirmation.value, undefined);
    assert.equal(requests.length, 2);
    await state.review();
    const canceled = state.save();
    assert.match(
        pendingConfirmation.value.message,
        /仅检查「示例」.*套件 ID demo.*只保留最新版.*不设发布保护期.*103 个安装包.*无法恢复/,
    );
    finishAdminConfirmation(false);
    await canceled;
    assert.equal(requests.length, 3);
    const saving = state.save();
    finishAdminConfirmation(true);
    await saving;
    assert.deepEqual(requests.at(-1), {
        url: path + query,
        method: "PUT",
        body: { ...policy, enabled: true, keepHistory: 0 },
    });
    assert.equal(state.preview.value, undefined);
    assert.match(await render(), /已启用 · 每日 03:00/);
    state.draft.value.enabled = false;
    await state.save();
    assert.equal(requests.at(-1).body.enabled, false);
    assert.equal(pendingConfirmation.value, undefined);
});

test("立即清理要确认已保存策略和完整预览，成功后更新结果并通知刷新", async (t) => {
    const enabled = { ...status, enabled: true };
    const result = { ...preview, count: 1, sizeBytes: 4096 };
    let updates = 0;
    const { state, render, requests } = await setup(
        t,
        (method, url) => {
            if (method === "GET") return Response.json({ data: enabled });
            if (url === path + "/preview" + query)
                return Response.json({ data: result });
            return Response.json({
                data: {
                    ...enabled,
                    lastDeleted: 1,
                    lastFailed: 0,
                    lastRunAt: "2026-12-05T04:02:01Z",
                },
            });
        },
        () => updates++,
    );
    assert.match(
        await render(),
        /发布新版本后不会立即清理.*每组至少保留 3 个版本/s,
    );
    await state.runNow();
    assert.equal(requests.length, 1);
    await state.review();
    assert.match(await render(), /立即清理 1 个安装包/);
    state.draft.value.enabled = false;
    await state.runNow();
    state.draft.value.enabled = true;
    state.draft.value.keepHistory = 3;
    await state.review();
    await state.runNow();
    assert.equal(pendingConfirmation.value, undefined);
    state.draft.value.keepHistory = 2;
    await state.review();
    const cancel = state.runNow();
    assert.match(
        pendingConfirmation.value.message,
        /示例.*套件 ID demo.*1 个安装包.*4 KiB.*无法恢复.*03:00/,
    );
    finishAdminConfirmation(false);
    await cancel;
    assert.equal(requests.length, 4);
    const run = state.runNow();
    await state.runNow();
    finishAdminConfirmation(true);
    await run;
    assert.equal(requests.length, 5);
    assert.deepEqual(requests.at(-1), {
        url: path + "/run" + query,
        method: "POST",
        body: { policy: { ...policy, enabled: true }, artifactIds: ["old"] },
    });
    assert.equal(updates, 1);
    assert.equal(state.preview.value, undefined);
    assert.match(await render(), /2026-12-05 12:02:01.*清理 1 个.*失败 0 个/s);
});

test("禁用、空列表、截断或重复明细不能立即清理，候选变化要重新预览", async (t) => {
    let enabled = false;
    let result = { ...preview, count: 1 };
    const { state, render, requests } = await setup(t, (method, url) => {
        if (method === "GET")
            return Response.json({ data: { ...status, enabled } });
        if (url === path + "/preview" + query)
            return Response.json({ data: result });
        return Response.json({ msg: "清理范围已变化" }, { status: 409 });
    });
    await state.review();
    await state.runNow();
    enabled = true;
    await state.load();
    for (const invalid of [
        { ...preview, count: 0, items: [] },
        preview,
        { ...preview, count: 2 },
        { ...preview, count: 2, items: [...preview.items, ...preview.items] },
        { ...preview, count: 1, items: [{ ...preview.items[0], id: "" }] },
    ]) {
        result = invalid;
        await state.review();
        await state.runNow();
        assert.equal(pendingConfirmation.value, undefined);
    }
    result = { ...preview, count: 1 };
    await state.review();
    const run = state.runNow();
    finishAdminConfirmation(true);
    await run;
    assert.match(await render(), /清理范围已变化.*重新读取/s);
    await state.runNow();
    assert.equal(state.preview.value, undefined);
    assert.equal(requests.filter((r) => r.url.includes("/run")).length, 1);
});

test("未完成预览、无效输入和预览失败均不能启用清理", async (t) => {
    const { state, render, requests } = await setup(t, (method) =>
        method === "GET"
            ? Response.json({ data: status })
            : Response.json({ msg: "预览失败" }, { status: 500 }),
    );
    state.draft.value.enabled = true;
    await state.save();
    for (const value of [
        { keepHistory: -1 },
        { keepHistory: 101 },
        { minimumAgeDays: 1.2 },
        { minimumAgeDays: 3651 },
        { dailyTime: "24:00" },
    ]) {
        state.draft.value = { ...policy, enabled: true, ...value };
        assert.ok(state.invalid.value);
        await state.review();
    }
    assert.equal(requests.length, 1);
    state.draft.value = { ...policy, enabled: true };
    await state.review();
    assert.match(await render(), /预览失败/);
    await state.save();
    assert.equal(requests.length, 2);
    assert.equal(pendingConfirmation.value, undefined);
});

const artifact = {
    id: "old-id",
    package_id: "example-test",
    display_name: "Example",
    version: "1.8-3",
    arch: "armv8",
    sha256: "a".repeat(64),
    size_bytes: 1572864,
    state: "UNLISTED",
};

async function packageForm(name, props) {
    const { default: component } = await vite.ssrLoadModule(name);
    let state;
    const wrapper = {
        ...component,
        setup(props, context) {
            state ??= component.setup(props, context);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}

test("同名套件能按 ID 区分，版本页明确下架保留，已清理包不显示旧大小", async () => {
    const { state, render } = await packageForm(
        "/src/pages/AdminPackagesPage.vue",
        { section: "packages" },
    );
    state.data.value = {
        items: [
            artifact,
            {
                ...artifact,
                id: "main",
                package_id: "example",
                state: "PUBLISHED",
            },
        ],
        total: 2,
        page: 1,
        pageSize: 25,
        versionCounts: { "example-test": 2, example: 1 },
    };
    const summary = await render();
    assert.match(summary, /套件 ID example-test/);
    assert.doesNotMatch(summary, />套件 ID example</);
    state.selectedPackage.value = artifact;
    state.data.value.items[1] = {
        ...artifact,
        id: "cleared",
        state: "PURGED",
        size_bytes: 8388608,
    };
    const html = await render();
    assert.match(html, /套件 ID example-test/);
    assert.match(html, /已下架.*文件仍保留 · 1.5 MiB/s);
    assert.match(html, /文件已清理.*SPK 0 字节/s);
    assert.doesNotMatch(html, /8 MiB/);
    const cancel = state.deleteVersion(artifact);
    assert.match(
        pendingConfirmation.value.message,
        /Example.*套件 ID example-test.*1.8-3.*armv8.*1.5 MiB/,
    );
    finishAdminConfirmation(false);
    await cancel;
});

const withdrawn = {
    ...artifact,
    id: "withdrawn-id",
    version: "1.8-1",
    state: "WITHDRAWN",
};

test("已发布版本不能直接删除，撤回版本的确认框标明目标及文件删除后果", async () => {
    const { state, render } = await packageForm(
        "/src/pages/AdminPackagesPage.vue",
        { section: "packages" },
    );
    state.selectedPackage.value = withdrawn;
    state.data.value = {
        items: [{ ...artifact, state: "PUBLISHED" }, withdrawn],
        total: 2,
        page: 1,
        pageSize: 25,
        versionCounts: { "example-test": 2 },
    };
    assert.equal((await render()).match(/删除版本/g)?.length, 1);
    const cancel = state.deleteVersion(withdrawn);
    assert.match(
        pendingConfirmation.value.message,
        /example-test.*1\.8-1.*armv8.*1\.5 MiB.*已撤回.*永久删除.*SPK 文件.*无法恢复/,
    );
    assert.doesNotMatch(pendingConfirmation.value.message, /更高版本/);
    finishAdminConfirmation(false);
    await cancel;
});

test("全部版本已撤回时逐个确认删除，删除最后一个版本后回到套件列表", async (t) => {
    const { state, render } = await packageForm(
        "/src/pages/AdminPackagesPage.vue",
        { section: "packages" },
    );
    const latest = { ...artifact, state: "WITHDRAWN" };
    let items = [latest, withdrawn];
    const page = () => ({ items, total: items.length, page: 1, pageSize: 25 });
    state.selectedPackage.value = latest;
    state.data.value = page();
    const deleted = [];
    const reads = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        if (options.method === "DELETE") {
            deleted.push(url);
            items = items.filter(
                (item) => url !== "/api/admin/packages/" + item.id,
            );
            return Response.json({ data: null });
        }
        reads.push(url);
        return Response.json({ data: page() });
    });
    assert.equal((await render()).match(/删除版本/g)?.length, 2);
    for (const [index, target] of [latest, withdrawn].entries()) {
        const deleting = state.deleteVersion(target);
        assert.ok(pendingConfirmation.value.message.includes(target.version));
        assert.equal(deleted.length, index);
        finishAdminConfirmation(true);
        await deleting;
        assert.equal(deleted.at(-1), "/api/admin/packages/" + target.id);
        assert.equal(state.error.value, "");
        assert.ok(!(await render()).includes(target.version));
    }
    assert.equal(deleted.length, 2);
    assert.equal(state.selectedPackage.value, undefined);
    assert.match(reads.at(-1), /grouped=true/);
});

test("已撤回版本仍被引用时，保留列表并显示服务端拒绝删除的原因", async (t) => {
    const { state, render } = await packageForm(
        "/src/pages/AdminPackagesPage.vue",
        { section: "packages" },
    );
    state.selectedPackage.value = withdrawn;
    state.data.value = { items: [withdrawn], total: 1, page: 1, pageSize: 25 };
    t.mock.method(globalThis, "fetch", async (url) =>
        url === "/api/public/csrf"
            ? Response.json({ data: { headerName: "X-CSRF", token: "test" } })
            : Response.json({ msg: "验收源正在使用此版本" }, { status: 409 }),
    );
    const deleting = state.deleteVersion(withdrawn);
    finishAdminConfirmation(true);
    await deleting;
    assert.match(await render(), /验收源正在使用此版本.*1\.8-1.*删除版本/s);
});

test("自动验证包只允许查看与删除，不显示签名、供源、发布和实机验收", async (t) => {
    const verified = { ...artifact, state: "VERIFICATION_ONLY" };
    t.mock.method(globalThis, "fetch", async (url) =>
        Response.json({ data: url.includes("/versions?") ? [verified] : null }),
    );
    const { state, render } = await packageForm(
        "/src/components/PackageVersionDialog.vue",
        { artifact: verified },
    );
    await state.showHistory(verified);
    const html = await render();
    assert.match(html, /仅验证.*隔离运行验证.*删除版本/s);
    assert.doesNotMatch(html, /审核通过|发布此版本|查看旧版未绑定设备|设备验收与供源回退|恢复自动发布|保存网页分类/);
});

test("详情切换到另一历史版本后删除确认收到当前版本的完整包信息", async (t) => {
    const latest = {
        ...artifact,
        id: "new-id",
        version: "2.0-1",
        state: "PUBLISHED",
    };
    const calls = [];
    t.mock.method(globalThis, "fetch", async (path, options) => {
        calls.push(options.method ?? "GET");
        const data = path.includes("/versions?")
            ? [latest, artifact, withdrawn]
            : null;
        return Response.json({ data });
    });
    let selected;
    const { state, render } = await packageForm(
        "/src/components/PackageVersionDialog.vue",
        {
            artifact: latest,
            onDeleteVersion: (item) => {
                selected = item;
            },
        },
    );
    await state.showHistory(latest);
    const cancel = state.unlistHistory();
    assert.match(
        pendingConfirmation.value.message,
        /example-test.*2.0-1.*文件仍保留/,
    );
    finishAdminConfirmation(false);
    await cancel;
    await state.showHistory(artifact);
    assert.match(
        await render(),
        /套件 ID.*example-test.*文件仍保留 · 1.5 MiB/s,
    );
    state.deleteHistory();
    assert.deepEqual(selected, artifact);
    await state.showHistory(withdrawn);
    const html = await render();
    assert.match(html, /删除版本/);
    assert.doesNotMatch(html, /发布此版本/);
    state.deleteHistory();
    assert.deepEqual(selected, withdrawn);
    assert.ok(calls.every((method) => method === "GET"));
});

test("noarch 手动发布必须明确选择设备或声明无必需依赖，切换版本清空上次目标", async (t) => {
    const { state, render } = await packageForm(
        "/src/pages/AdminPackagesPage.vue",
        { section: "packages" },
    );
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        if (options.method === "POST") {
            calls.push([url, options.body && JSON.parse(options.body)]);
            return Response.json({ data: null });
        }
        return Response.json({
            data: { items: [], page: 1, pageSize: 25, total: 0 },
        });
    });
    const portable = { ...artifact, arch: "noarch" };
    const target = {
        deviceId: "test",
        model: "synology_armv8_test",
        architecture: "armv8",
        firmware: "7.2-64570",
    };
    state.publish(portable);
    assert.match(await render(), /所有兼容设备均可看到此版本/);
    await state.publishNoarch();
    assert.equal(calls.length, 0);
    state.publicationTarget.value = target;
    await state.publishNoarch();
    assert.deepEqual(calls, [["/api/admin/packages/old-id/publish", target]]);
    state.publish({ ...portable, id: "new-id" });
    assert.equal(state.publicationTarget.value, null);
    state.useDevice.value = false;
    await state.publishNoarch();
    assert.deepEqual(calls[1], [
        "/api/admin/packages/new-id/publish",
        undefined,
    ]);
});
