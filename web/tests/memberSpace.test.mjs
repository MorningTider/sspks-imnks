import { test, after } from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    terminalTargets,
    terminalEligible,
    draftActions,
} from "../src/utils/memberSpace.ts";

const server = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
async function mount(path, props = {}) {
    const { default: page } = await server.ssrLoadModule(
        "/src/" + path + ".vue",
    );
    let state;
    const wrapper = {
        ...page,
        setup(p, ctx) {
            state ??= page.setup(p, ctx);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    await render();
    return { state, render };
}
function api(t, reply) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        const method = options.method ?? "GET";
        if (method !== "GET")
            assert.equal(options.headers.get("X-CSRF"), "test");
        const body = options.body ? JSON.parse(options.body) : undefined;
        calls.push({ url, method, body });
        const data = reply(url, body, method);
        if (data instanceof Response) return data;
        return Response.json({ data });
    });
    return calls;
}
const username = "member";
const project = {
    projectId: "a+1",
    name: "测试工程",
    role: "REVIEWER",
    source: "WORKSPACE",
    revision: "rev1",
};
const draft = {
    id: "d+1",
    projectId: "a+1",
    creator: "author",
    digest: "b".repeat(64),
    status: "PENDING",
    createdAt: 1700000000000,
    revision: "rev1",
};
const input = { format: "YAML", content: "schema: 1" };
const device = {
    deviceId: "d+1",
    name: "测试机",
    environment: "TEST",
    terminalEligible: true,
    terminal: true,
    view: false,
    host: "example.invalid",
    username: "remote",
    port: 22,
    fingerprint: "test",
};
const access = "/api/admin/member-access";
const account = "/api/account/project-space";
const projectUrl = account + "/a%2B1";
const draftUrl = projectUrl + "/drafts/d%2B1";
const deviceUrl = "/api/account/device-space/d%2B1/terminal/";
const space = "pages/ProjectSpacePage";

test("仅已授权且有完整连接信息的测试机进入成员终端", () => {
    assert.equal(terminalEligible(device), true);
    assert.equal(
        terminalEligible({ ...device, environment: "PRODUCTION" }),
        false,
    );
    assert.equal(
        terminalEligible({ ...device, terminalEligible: false }),
        false,
    );
    const invalid = [
        { terminal: false, view: true },
        { environment: "PRODUCTION" },
        { fingerprint: "" },
        { username: null },
        { host: null },
        { port: null },
    ];
    const targets = terminalTargets([
        device,
        ...invalid.map((r) => ({ ...device, ...r })),
    ]);
    assert.equal(targets.length, 1);
    assert.equal(targets[0].id, device.deviceId);
});
test("项目审批限当前修订、指定项目、非本人待审记录，开发只读本人正文，只读角色只读摘要", () => {
    const act = (role, overrides = {}) =>
        draftActions(
            { ...project, role },
            { ...draft, ...overrides },
            username,
        );
    assert.equal(act("VIEWER").read, false);
    assert.equal(act("DEVELOPER").read, false);
    assert.equal(act("DEVELOPER", { creator: username }).read, true);
    for (const role of ["REVIEWER", "ADMIN"]) {
        assert.equal(act(role).review, true);
        assert.equal(act(role, { projectId: "b" }).read, false);
        assert.equal(act(role, { creator: username }).review, false);
        assert.equal(act(role, { revision: "old" }).review, false);
        assert.equal(act(role, { status: "APPROVED" }).review, false);
    }
    assert.equal(act("REVIEWER", { status: "APPROVED" }).import, false);
    assert.equal(act("ADMIN", { status: "APPROVED" }).import, true);
    assert.equal(
        act("ADMIN", { status: "APPROVED", revision: null }).import,
        false,
    );
});
test("管理员项目和设备权限独立保存，命令行必须通过单独确认，撤销不保留授权", async (t) => {
    const overview = {
        accounts: [username],
        projects: [{ ...project, managed: false }],
        devices: [device],
        members: [],
        grants: [],
    };
    const calls = api(t, (url, body) => {
        if (url === access) return overview;
        if (url === access + "/projects/a%2B1")
            overview.members = body.role
                ? [{ ...body, projectId: project.projectId }]
                : [];
        else if (url === access + "/devices/d%2B1")
            overview.grants =
                body.view || body.terminal
                    ? [{ ...body, deviceId: device.deviceId }]
                    : [];
        else throw new Error(url);
        return null;
    });
    const confirm = await server.ssrLoadModule(
        "/src/utils/adminConfirmation.ts",
    );
    const { state, render } = await mount("pages/AdminMemberAccessPage");
    await state.reload();
    state.username.value = username;
    state.editProject(project.projectId);
    assert.match(await render(), /首次授权/);
    state.role.value = "DEVELOPER";
    const granting = state.changeRole();
    confirm.finishAdminConfirmation(true);
    await granting;
    state.editDevice(device.deviceId);
    state.terminal.value = true;
    const cancelled = state.changeDevice();
    assert.match(confirm.pendingConfirmation.value.message, /修改测试机/);
    confirm.finishAdminConfirmation(false);
    await cancelled;
    assert.equal(calls.filter((c) => c.method === "PUT").length, 1);
    const grantingTerminal = state.changeDevice();
    confirm.finishAdminConfirmation(true);
    await grantingTerminal;
    assert.match(await render(), /撤销设备权限/);
    const revoking = state.changeDevice(true);
    confirm.finishAdminConfirmation(true);
    await revoking;
    const revokingRole = state.changeRole(true);
    confirm.finishAdminConfirmation(true);
    await revokingRole;
    assert.deepEqual(
        calls.filter((c) => c.method === "PUT").map((c) => c.body),
        [
            { username, role: "DEVELOPER" },
            { username, view: false, terminal: true, confirmTerminal: true },
            { username, view: false, terminal: false, confirmTerminal: false },
            { username, role: null },
        ],
    );
});
test("撤权后刷新清空成员可见设备，不因未获查看权而渲染设备快照", async (t) => {
    let visible = true;
    api(t, (url) => {
        if (url !== "/api/account/device-space") throw new Error(url);
        return visible
            ? [
                  {
                      ...device,
                      packages: [{ name: "仅清单可见", packageId: "p" }],
                  },
              ]
            : [];
    });
    const { state, render } = await mount("pages/DeviceSpacePage");
    await state.load();
    const list = await render();
    assert.match(list, /测试机 · 测试/);
    assert.doesNotMatch(
        list,
        /打开命令行|套件清单|仅清单可见|example\.invalid/,
    );
    state.select(device.deviceId);
    const html = await render();
    assert.match(html, /打开命令行/);
    assert.match(html, /返回我的设备/);
    assert.doesNotMatch(html, /仅清单可见|example\.invalid/);
    visible = false;
    await state.load();
    assert.doesNotMatch(
        await render(),
        /打开命令行|测试机 · 测试|返回我的设备/,
    );
    visible = true;
    await state.load();
    assert.doesNotMatch(await render(), /打开命令行|返回我的设备/);
});

test("成员设备详情按授权隔离，套件弹窗搜索全部页面，刷新与撤权不残留旧数据", async (t) => {
    const packages = Array.from({ length: 55 }, (_, i) => ({
        name: "程序" + (i + 1),
        packageId: "PKG-" + (i + 1),
        version: "1.0",
        status: "RUNNING",
    }));
    const first = {
        ...device,
        view: true,
        terminal: false,
        packages,
        status: "ONLINE",
        lastSyncAt: Date.now(),
    };
    const second = { ...device, deviceId: "second", name: "另一台" };
    const opened = [];
    const calls = api(t, () => [first, second]);
    const { state, render } = await mount("pages/DeviceSpacePage", {
        onOpenTerminal: (id) => opened.push(id),
    });
    await state.load();
    assert.doesNotMatch(
        await render(),
        /命令行|套件清单|程序55|刷新授权与清单/,
    );
    state.select(first.deviceId);
    state.openTerminal();
    assert.deepEqual(opened, []);
    assert.match(await render(), /套件清单 · 55/);
    assert.doesNotMatch(await render(), /程序1|另一台|打开命令行/);
    state.openInventory();
    const initial = await render();
    assert.match(initial, /第 1 \/ 6 页/);
    assert.match(initial, /程序10/);
    assert.doesNotMatch(initial, /程序11/);
    state.page.value = 6;
    assert.match(await render(), /程序55/);
    assert.equal(state.rows.value.length, 5);
    state.keyword.value = "pkg-52";
    assert.match(await render(), /程序52/);
    assert.doesNotMatch(await render(), /程序55/);
    state.keyword.value = "程序31";
    assert.match(await render(), /PKG-31/);
    state.keyword.value = "none";
    assert.match(await render(), /没有匹配/);
    state.keyword.value = "";
    state.page.value = 6;
    first.packages = packages.slice(0, 1);
    await state.load();
    assert.equal(state.page.value, 1);
    assert.match(await render(), /程序1/);
    first.view = false;
    first.terminal = true;
    await state.load();
    assert.equal(state.inventoryOpen.value, false);
    assert.equal(state.selected.value, undefined);
    assert.doesNotMatch(await render(), /程序1|打开命令行|返回我的设备/);
    state.select(second.deviceId);
    state.openTerminal();
    assert.deepEqual(opened, [second.deviceId]);
    state.back();
    state.openTerminal();
    assert.deepEqual(opened, [second.deviceId]);
    assert.ok(
        calls.every(
            (call) =>
                call.url === "/api/account/device-space" &&
                call.method === "GET",
        ),
    );
});
test("只读成员无草稿正文入口，拒绝越权查看或底层调用，撤权后清空项目", async (t) => {
    const item = { ...project, role: "VIEWER" };
    let visible = true;
    const calls = api(t, (url) => {
        if (url === account) return visible ? [item] : [];
        if (url === projectUrl)
            return { project: item, drafts: [draft], runs: [] };
        throw new Error(url);
    });
    const { state, render } = await mount(space, {
        username,
        administrator: false,
    });
    await state.load();
    await state.view(draft);
    const html = await render();
    assert.match(html, /仅摘要/);
    assert.doesNotMatch(html, /查看配置|提交审核|通过草稿/);
    visible = false;
    await state.load();
    assert.equal(state.selected.value, "");
    assert.equal(state.space.value, undefined);
    assert.deepEqual(
        calls.map((c) => c.url),
        [account, projectUrl, account],
    );
});
test("审核中若角色已撤回，校验权限和拒绝响应都清空已查看内容", async (t) => {
    let role = "REVIEWER";
    api(t, (url) => {
        if (url === account) return [{ ...project, role }];
        if (url === projectUrl) return { project, drafts: [draft], runs: [] };
        if (url === draftUrl) return { ...input, draft };
        return Response.json({ msg: "授权已撤销" }, { status: 403 });
    });
    const { state, render } = await mount(space, {
        username,
        administrator: false,
    });
    await state.load();
    await state.view(draft);
    assert.match(await render(), /schema: 1/);
    role = "VIEWER";
    await state.checkAccess();
    assert.doesNotMatch(await render(), /schema: 1|通过草稿/);
    role = "REVIEWER";
    await state.load();
    await state.view(draft);
    await state.review(true);
    assert.equal(state.space.value, undefined);
    assert.equal(state.document.value, undefined);
    assert.match(await render(), /授权已撤销/);
});
test("开发提交配置和当时修订，不传其他字段，不调用管理员导入接口", async (t) => {
    const calls = api(t, () => draft);
    const { state } = await mount("components/MemberDraftForm", {
        project: { ...project, role: "DEVELOPER", revision: null },
        locked: false,
    });
    state.format.value = input.format;
    state.content.value = input.content;
    await Promise.all([state.submit(), state.submit()]);
    assert.deepEqual(calls, [
        {
            url: projectUrl + "/drafts",
            method: "POST",
            body: { expectedRevision: null, ...input },
        },
    ]);
    assert.equal(state.content.value, "");
});
test("审核严格绑定所查看的摘要，驳回后刷新无自动应用，修订过期不可批准", async (t) => {
    let stored = draft;
    const calls = api(t, (url, body) => {
        if (url === account) return [project];
        if (url === projectUrl) return { project, drafts: [stored], runs: [] };
        if (url === draftUrl) return { ...input, draft: stored };
        if (url === draftUrl + "/review")
            return (stored = {
                ...draft,
                status: "REJECTED",
                reviewer: username,
                note: body.note,
            });
        throw new Error(url);
    });
    const { state, render } = await mount(space, {
        username,
        administrator: false,
    });
    await state.load();
    await state.view(stored);
    assert.match(await render(), /通过草稿/);
    state.note.value = "原因";
    await state.review(false);
    assert.match(await render(), /已驳回/);
    stored = { ...draft, revision: "old" };
    await state.view(stored);
    await state.review(true);
    assert.doesNotMatch(await render(), /通过草稿/);
    assert.deepEqual(
        calls.filter((c) => c.method !== "GET"),
        [
            {
                url: draftUrl + "/review",
                method: "POST",
                body: {
                    expectedRevision: draft.revision,
                    digest: draft.digest,
                    approved: false,
                    note: "原因",
                },
            },
        ],
    );
});
test("管理员复用通过的配置，目标修订改变后停止，不创建导入草稿", async (t) => {
    const approved = { ...draft, status: "APPROVED" };
    const doc = {
        ...input,
        digest: draft.digest,
        slots: [],
        source: project.source,
    };
    const target = { id: project.projectId, name: project.name };
    const calls = api(t, () => ({
        digest: draft.digest,
        valid: true,
        revision: "new",
        missing: [],
        changes: [],
        warnings: [],
        issues: [],
        slots: [],
    }));
    const { state } = await mount("components/WorkflowLibraryReview", {
        file: doc,
        project: target,
        projects: [target],
        reviewed: approved,
    });
    await state.compare();
    assert.match(state.error.value, /重新提交审核/);
    await state.save();
    assert.deepEqual(
        calls.map((c) => c.url),
        ["/api/admin/workflow-library/preview"],
    );
});
test("普通账号会话始终走成员接口，管理员调用保持原路由", async (t) => {
    const calls = api(t, () => null);
    const client = await server.ssrLoadModule("/src/api/deviceTerminal.ts");
    const [target] = terminalTargets([device]);
    await client.openTerminal(target, "fake", false, "member");
    await client.exchangeTerminal(target.id, "session", 80, 24, "", "member");
    await client.closeTerminal(target.id, "session", "member");
    await client.closeTerminal(target.id, "session");
    assert.deepEqual(
        calls.map((c) => c.url),
        [
            deviceUrl + "open",
            deviceUrl + "exchange",
            deviceUrl + "close",
            "/api/admin/devices/d%2B1/terminal/close",
        ],
    );
    assert.equal(calls[0].body.productionConfirmed, false);
    assert.equal(calls[1].body.password, undefined);
});
