import assert from "node:assert/strict";
import { after, test } from "node:test";
import { setImmediate } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { suggestInfo } from "../src/utils/containerRecipes.ts";
import { renderToString } from "vue/server-renderer";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { default: Automation } = await vite.ssrLoadModule(
    "/src/components/ProjectAutomation.vue",
);
const { default: Spk } = await vite.ssrLoadModule(
    "/src/components/ReleaseSpkSetup.vue",
);
const { default: Projects } = await vite.ssrLoadModule(
    "/src/components/UpstreamPreview.vue",
);

const { default: Suggested } = await vite.ssrLoadModule(
    "/src/components/SuggestedChecks.vue",
);

const path = "/api/admin/upstream/projects";
async function form(component, props) {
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

function requests(t, responses) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf") {
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        }
        const body = options.body && JSON.parse(options.body);
        calls.push([url, options.method ?? "GET", body]);
        if (options.method === "POST") {
            assert.equal(options.headers.get("X-CSRF"), "test");
            if (body)
                assert.equal(
                    options.headers.get("Content-Type"),
                    "application/json",
                );
        }
        const next = await responses.shift();
        return next instanceof Response ? next : Response.json({ data: next });
    });
    return calls;
}

const project = {
    id: "existing",
    name: "Example",
    repository: "https://github.com/owner/example",
    source: "RELEASE",
};
const candidate = {
    source: "RELEASE",
    commitSha: "f".repeat(40),
    ref: "stable-v4.9.1.2",
    assets: [
        { name: "source.tar.gz", digest: null },
        { name: "app_4.9.1.2_x86_64.spk", digest: "sha256:" + "a".repeat(64) },
        { name: "app_4.9.1.2_arm64.spk", digest: "sha256:" + "b".repeat(64) },
    ],
};
const empty = { revision: null, monitorOnly: false };
const monitor = {
    monitorOnly: true,
    revision: "saved-r1",
    calendar: { frequency: "HOURLY", minute: 37 },
};
const enabled = { scheduled: true, revision: "full-r2" };
const workflowPath = path + "/existing/workflow";
const checkPath = path + "/existing/candidate";
const setupPath = workflowPath + "/initialize";
const inventoryX86 = {
    model: "synology_v1000_1621+",
    arch: "v1000",
    firmware: "7.3-86009",
};
const inventoryArm = {
    model: "synology_rtd1296_220j",
    arch: "rtd1296",
    firmware: "7.2-64570",
};

test("顶栏只保留统一接入，同仓库忽略大小写和 .git/，打开已有项目等待确认", async (t) => {
    const calls = requests(t, [[project]]);
    const opened = [];
    const { state, render } = await form(Projects, {
        onOpenProjectSection: (...args) => opened.push(args),
    });
    const html = await render();
    assert.doesNotMatch(html, /仅检测新版本|启用检测/);
    assert.match(html, /自动接入/);
    assert.match(html, /自动匹配已同步的群晖/);
    assert.match(html, /原生优先.*立即构建，验收和自动审批通过后发布/);
    assert.match(html, /SPK_DATA_DIR 的快照.*外部数据库和容器卷需单独配置/);
    state.quickUrl.value = "https://GitHub.com/Owner/EXAMPLE.git/";
    await Promise.all([state.connectRepository(), state.connectRepository()]);
    assert.deepEqual(calls, [[path, "GET", undefined]]);
    assert.deepEqual(state.setupProject.value, project);
    assert.equal(state.setupArchitecture.value, "auto");
    assert.equal(state.quick.value, false);
    state.editWorkflow();
    assert.deepEqual(opened, [["workflow", project.id]]);
    assert.equal(state.setupProject.value, undefined);
});

test("同仓库对应多个项目时需明确选中项目，不自动转换首个项目", async (t) => {
    const calls = requests(t, [[project, { ...project, id: "alternate" }]]);
    const { state } = await form(Projects, {});
    state.quickUrl.value = project.repository;
    await state.connectRepository();
    assert.equal(calls.length, 1);
    assert.equal(state.setupProject.value, undefined);
    assert.match(state.projectNotice.value, /多个项目/);
});

for (const [mode, source, prefix, refName, minute] of [
    ["source", "LATEST_TAG", "stable-", "stable-", 10],
    ["source", "BRANCH", "", "prod", 0],
    ["source", "RELEASE", "app-", "", 23],
    ["release", "RELEASE", "build-", "", 40],
]) {
    test("接入方式和查新条件独立 · " + mode + " · " + source, async (t) => {
        const saved = { ...project, source };
        const calls = requests(t, [
            [],
            candidate,
            saved,
            { items: [saved], total: 1, page: 1, pageSize: 20 },
        ]);
        const { state, render } = await form(Projects, {});
        state.quickMode.value = mode;
        state.sourceTrigger.value = source;
        state.quickUrl.value = project.repository;
        state.branchFilter.value = "prod";
        state.checkMinute.value = minute;
        state.tagFilter.value = prefix;
        assert.match(await render(), /从源码构建 SPK/);
        await state.connectRepository();
        assert.equal(calls.length, 4);
        const query = new URL(calls[1][0], "https://test.invalid").searchParams;
        assert.equal(query.get("source"), source);
        assert.equal(query.get("ref") ?? "", refName);
        assert.equal(
            query.get("releaseTagPrefix") ?? "",
            source === "RELEASE" ? prefix : "",
        );
        const [url, method, body] = calls[2];
        assert.equal(url, path);
        assert.equal(method, "POST");
        assert.equal(body.name, "example");
        assert.equal(body.refName, refName);
        assert.equal(body.source, source);
        assert.equal(body.releaseAssetSuffix, "");
        assert.equal(state.setupMinute.value, minute);
        assert.equal(state.setupMode.value, mode);
        assert.equal(state.quick.value, false);
    });
}

test("已有自定义流水线只允许进入编排，不检测、不分析、不覆盖", async (t) => {
    const calls = requests(t, [{ revision: "custom", monitorOnly: false }]);
    const { state, render } = await form(Automation, { project, quick: true });
    await state.load(true);
    const html = await render();
    assert.match(html, /已有流水线.*不会覆盖/);
    assert.match(html, /编排流水线/);
    assert.doesNotMatch(html, /重新分析|启用自动发布/);
    await state.initialize();
    assert.deepEqual(calls, [[workflowPath, "GET", undefined]]);
});

function analysis() {
    return [
        {
            protectedIds: [],
            environments: [
                {
                    name: "go",
                    image: "sha256:" + "a".repeat(64),
                    executor: "shell",
                },
            ],
        },
        { firmware: "7.2.1-69057", architecture: "x86_64" },
        {
            commitSha: candidate.commitSha,
            buildLocations: [
                {
                    workDirectory: ".",
                    templates: ["go"],
                    entries: ["func main()"],
                },
            ],
            unknowns: [],
        },
    ];
}
const tag = { ...project, source: "LATEST_TAG", refName: "synology-" };
const tagCandidate = {
    ...candidate,
    source: "TAG",
    ref: "synology-1.2.3",
    assets: [],
};

test("选择平台源码打包时，即使 Release 有多个 SPK 也只提交源码构建配方", async (t) => {
    const calls = requests(t, [empty, candidate, ...analysis(), enabled]);
    const { state, render } = await form(Automation, {
        project,
        mode: "source",
    });
    await state.load();
    assert.equal(state.releaseMode.value, false);
    assert.match(await render(), /构建应用 → 生成 SPK/);
    await state.initialize();
    const [url, , body] = calls.at(-1);
    assert.equal(url, setupPath);
    assert.ok(body.recipe.stages.length);
    assert.ok(body.recipe.packageInfo);
    assert.equal("release" in body, false);
});

test("选择成品模式时没有附件会停止，不能自行切到源码构建", async (t) => {
    const calls = requests(t, [empty, { ...candidate, assets: [] }]);
    const { state, render } = await form(Automation, {
        project,
        mode: "release",
    });
    await state.load();
    assert.match(await render(), /未发现成品 SPK/);
    assert.equal(calls.length, 2);
});

test("旧项目已绑定成品规则时不静默切换到源码构建", async (t) => {
    const calls = requests(t, [monitor]);
    const { state, render } = await form(Automation, {
        project: { ...project, releaseAssetSuffix: ".spk" },
        mode: "source",
    });
    await state.load();
    assert.match(await render(), /清除附件规则/);
    assert.equal(calls.length, 1);
});

test("旧监控用原前缀和时间，明确确认后才提交当前修订及首次源码构建", async (t) => {
    const calls = requests(t, [monitor, tagCandidate, ...analysis(), enabled]);
    let saved = 0;
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
        minute: 10,
        onSaved: () => saved++,
    });
    await state.load(true);
    const html = await render();
    assert.match(html, /每小时第 37 分/);
    assert.match(html, /synology-/);
    assert.match(html, /首次运行立即加入队列/);
    assert.match(html, /人工审批/);
    assert.match(html, /<button type="submit" disabled/);
    await state.initialize();
    assert.equal(calls.length, 5);
    assert.deepEqual(calls[1], [checkPath, "POST", undefined]);
    state.confirmed.value = true;
    await Promise.all([state.initialize(), state.initialize()]);
    assert.equal(saved, 1);
    assert.equal(calls.length, 6);
    const [url, method, body] = calls.at(-1);
    assert.equal(url, setupPath);
    assert.equal(method, "POST");
    assert.equal(body.expectedRevision, monitor.revision);
    assert.equal(body.approvalMode, "MANUAL");
    assert.equal(body.startNow, true);
    assert.equal(body.commitSha, tagCandidate.commitSha);
    assert.match(body.recipe.packageInfo, /version="1\.2\.3"/);
    assert.equal(body.fallback, null);
    assert.equal("minute" in body || "release" in body, false);
});

test("新接入源码项目有明确配方时自动分析、运行并提交预设时间", async (t) => {
    const calls = requests(t, [empty, tagCandidate, ...analysis(), enabled]);
    const { state } = await form(Automation, {
        project: tag,
        quick: true,
        minute: 10,
    });
    await state.load(true);
    assert.equal(calls.length, 6);
    const [url, , body] = calls.at(-1);
    assert.equal(url, setupPath);
    assert.equal(body.startNow, true);
    assert.equal(body.minute, 10);
    assert.equal("expectedRevision" in body, false);
});

test("INFO 识别带前缀的数字修订标签，忽略修订号前导零，不接受无效后缀", () => {
    const info = (tag) =>
        suggestInfo("", "https://example.org/repo", tag, "", "", false);
    assert.match(info("platform-v2.3.4.5-r00042"), /version="2\.3\.4\.5-42"/);
    assert.match(info("v2.3.4-r999999999"), /version="2\.3\.4-999999999"/);
    assert.match(info("release-2.3.4-15"), /version="2\.3\.4-15"/);
    for (const tag of [
        "v2.3.4-r0",
        "v2.3.4-r1000000000",
        "v2.3.4-R1",
        "v2.3.4-rc1",
    ]) {
        assert.doesNotMatch(info(tag), /version=/);
    }
});

test("带 -r 修订号的上游标签保留原文，INFO 预览和自动接入使用标准套件版本", async (t) => {
    const tagged = { ...tagCandidate, ref: "synology-v3.11.0-r10095" };
    const calls = requests(t, [empty, tagged, ...analysis(), enabled]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    const html = await render();
    assert.match(html, /synology-v3\.11\.0-r10095/);
    assert.match(html, /INFO 建议版本.*3\.11\.0-10095/);
    assert.match(html, /已占用的修订号会自动跳过/);
    assert.equal(calls.at(-1)[0], setupPath);
    assert.match(
        calls.at(-1)[2].recipe.packageInfo,
        /version="3\.11\.0-10095"/,
    );
});

test("新项目多架构未选择时不提交，生成可复用规则，确认权限后只提交 Release 参数", async (t) => {
    const calls = requests(t, [
        empty,
        candidate,
        { profiles: [inventoryX86] },
        enabled,
    ]);
    const { state, render } = await form(Automation, { project, quick: true });
    await state.load(true);
    const html = await render();
    assert.match(html, /改从源码构建/);
    assert.match(html, /有权再分发/);
    assert.doesNotMatch(html, /source.tar.gz|重新分析/);
    assert.deepEqual(calls, [
        [workflowPath, "GET", undefined],
        [checkPath, "POST", undefined],
        ["/api/admin/platform/settings/target", "GET", undefined],
    ]);
    let initialized;
    const release = await form(Spk, {
        assets: state.spks.value,
        tag: state.version.value,
        busy: false,
        onEnable: (payload) => {
            initialized = state.initialize(payload);
        },
    });
    const fields = release.state;
    assert.equal(fields.assetName.value, "");
    fields.packageId.value = "App_Server-7.2";
    fields.confirmed.value = true;
    fields.enable();
    assert.equal(initialized, undefined);
    fields.assetName.value = candidate.assets[1].name;
    fields.selectAsset();
    assert.equal(fields.pattern.value, "app_{version}_x86_64.spk");
    assert.equal(fields.confirmed.value, false);
    fields.pattern.value = ".spk";
    assert.match(fields.issue.value, /唯一匹配/);
    fields.pattern.value = "app_{version}_x86_64.spk";
    fields.enable();
    assert.equal(initialized, undefined);
    fields.confirmed.value = true;
    fields.enable();
    await initialized;
    assert.deepEqual(calls[3], [
        setupPath,
        "POST",
        {
            startNow: true,
            commitSha: candidate.commitSha,
            target: inventoryX86,
            release: {
                packageId: "App_Server-7.2",
                ref: candidate.ref,
                assetName: candidate.assets[1].name,
                digest: candidate.assets[1].digest,
                pattern: "app_{version}_x86_64.spk",
            },
        },
    ]);
});

test("已有指定规则的 Release 监控沿用规则和修订，完全跳过源码分析", async (t) => {
    const calls = requests(t, [
        monitor,
        candidate,
        { profiles: [inventoryArm] },
        enabled,
    ]);
    const rule = "app_{version}_arm64.spk";
    const { state, render } = await form(Automation, {
        project: { ...project, releaseAssetSuffix: rule },
    });
    await state.load();
    const html = await render();
    assert.match(html, /沿用项目附件规则/);
    assert.match(html, /app_4\.9\.1\.2_arm64.spk/);
    assert.doesNotMatch(html, /x86_64|改从源码构建|重新分析/);
    await state.analyze();
    assert.equal(calls.length, 3);
    let initialized;
    const fields = (
        await form(Spk, {
            assets: state.spks.value,
            tag: state.version.value,
            busy: false,
            savedPattern: rule,
            onEnable: (payload) => {
                initialized = state.initialize(payload);
            },
        })
    ).state;
    fields.packageId.value = "MyApp";
    fields.confirmed.value = true;
    fields.enable();
    await initialized;
    assert.deepEqual(calls[3], [
        setupPath,
        "POST",
        {
            startNow: true,
            commitSha: candidate.commitSha,
            expectedRevision: monitor.revision,
            approvalMode: "MANUAL",
            target: inventoryArm,
            release: {
                packageId: "MyApp",
                ref: candidate.ref,
                assetName: candidate.assets[2].name,
                digest: candidate.assets[2].digest,
                pattern: rule,
            },
        },
    ]);
});

test("无摘要、规则有歧义或套件 ID 无效时禁止发布", async () => {
    const enabled = [];
    const props = {
        tag: candidate.ref,
        busy: false,
        onEnable: (payload) => enabled.push(payload),
    };
    for (const options of [
        { assets: [{ name: "app.spk", digest: null }] },
        { assets: [{ name: "app.spk", digest: "sha256:wrong" }] },
        { assets: candidate.assets.slice(1), savedPattern: ".spk" },
        { assets: candidate.assets.slice(1), savedPattern: "missing.spk" },
    ]) {
        const { state } = await form(Spk, { ...props, ...options });
        state.packageId.value = "App";
        state.confirmed.value = true;
        state.enable();
        assert.ok(state.issue.value);
    }
    const { state } = await form(Spk, {
        ...props,
        assets: [candidate.assets[1]],
    });
    for (const invalid of ["", "_a", "-app", "a/b", "..", "a".repeat(129)]) {
        state.packageId.value = invalid;
        state.confirmed.value = true;
        state.enable();
    }
    assert.equal(enabled.length, 0);
});

test("已有规则但当前 Release 缺少 SPK 时显示错误，不会降级为源码自动构建", async (t) => {
    const calls = requests(t, [monitor, { ...candidate, assets: [] }]);
    const { state, render } = await form(Automation, {
        project: { ...project, releaseAssetSuffix: "x86_64.spk" },
    });
    await state.load(true);
    assert.match(await render(), /未发现符合项目规则的 SPK/);
    assert.equal(calls.length, 2);
});

test("无过滤规则的 Release 也允许主动选择从源码构建，等待提交后才启用", async (t) => {
    const calls = requests(t, [
        empty,
        candidate,
        { profiles: [] },
        ...analysis(),
        enabled,
    ]);
    const { state, render } = await form(Automation, { project, quick: true });
    await state.load(true);
    await state.switchSource();
    assert.match(await render(), /改用 Release 中的 SPK/);
    assert.equal(calls.length, 6);
    await state.initialize();
    assert.equal(calls.at(-1)[0], setupPath);
    assert.ok(calls.at(-1)[2].recipe);
    assert.equal("release" in calls.at(-1)[2], false);
});

test("已有项目尚未配置流水线，顶栏再次接入只分析，明确提交后才开始构建", async (t) => {
    const calls = requests(t, [
        [tag],
        empty,
        tagCandidate,
        ...analysis(),
        enabled,
    ]);
    const page = await form(Projects, {});
    page.state.quickUrl.value = tag.repository;
    await page.state.connectRepository();
    const { state, render } = await form(Automation, {
        project: page.state.setupProject.value,
        quick: page.state.quick.value,
    });
    await state.load(page.state.quick.value);
    assert.equal(calls.length, 6);
    assert.match(await render(), /启用自动发布并立即构建/);
    await state.initialize();
    const [url, , body] = calls.at(-1);
    assert.equal(url, setupPath);
    assert.equal(body.startNow, true);
    assert.equal("expectedRevision" in body || "minute" in body, false);
});

test("确认后修订冲突时显示错误，重新加载后识别自定义流程，不重试覆盖", async (t) => {
    const calls = requests(t, [
        monitor,
        tagCandidate,
        ...analysis(),
        Response.json({ msg: "流程已更新，请重新读取" }, { status: 409 }),
        { revision: "custom", monitorOnly: false },
    ]);
    const { state, render } = await form(Automation, { project: tag });
    await state.load();
    state.confirmed.value = true;
    await state.initialize();
    assert.match(await render(), /流程已更新，请重新读取/);
    await state.load();
    const html = await render();
    assert.match(html, /已有流水线/);
    assert.doesNotMatch(html, /启用自动发布/);
    assert.equal(calls.filter(([url]) => url === setupPath).length, 1);
    assert.equal(calls.length, 7);
});

test("优先采用远端默认分支，保存实际引用", async (t) => {
    const branch = { ...project, source: "BRANCH", refName: "dev/trunk" };
    const calls = requests(t, [
        [],
        { commitSha: null },
        { commitSha: null },
        { ...candidate, source: "BRANCH", ref: "dev/trunk", assets: [] },
        branch,
        { items: [branch], total: 1, page: 1, pageSize: 20 },
    ]);
    const { state } = await form(Projects, {});
    state.quickUrl.value = project.repository;
    await state.connectRepository();
    assert.match(calls[3][0], /source=DEFAULT_BRANCH/);
    assert.equal(calls[4][2].source, "BRANCH");
    assert.equal(calls[4][2].refName, "dev/trunk");
});

test("未公布默认分支且没有指定备用分支，不猜测或创建项目", async (t) => {
    const calls = requests(t, [[], {}, {}, {}]);
    const { state, render } = await form(Projects, {});
    state.quickUrl.value = project.repository;
    await state.connectRepository();
    assert.equal(calls.length, 4);
    assert.ok(calls.every(([, method]) => method === "GET"));
    assert.equal(state.branchFilter.value, "");
    assert.match(await render(), /请填写备用分支/);
});

test("自动接入只查询显式备用分支，核实提交后保存", async (t) => {
    const branch = { ...project, source: "BRANCH", refName: "stable/next" };
    const calls = requests(t, [
        [],
        {},
        {},
        {},
        { ...candidate, source: "BRANCH", ref: branch.refName },
        branch,
        { items: [branch], total: 1, page: 1, pageSize: 20 },
    ]);
    const { state } = await form(Projects, {});
    state.quickUrl.value = project.repository;
    state.quickFallback.value = branch.refName;
    await state.connectRepository();
    const query = new URL(calls[4][0], "https://test.invalid").searchParams;
    assert.equal(query.get("source"), "BRANCH");
    assert.equal(query.get("ref"), branch.refName);
    assert.equal(calls[5][2].source, "BRANCH");
    assert.equal(calls[5][2].refName, branch.refName);
    assert.equal(state.quickFallback.value, "");
});
test("备用分支的预览与输入不符时不创建项目", async (t) => {
    const calls = requests(t, [
        [],
        {},
        {},
        {},
        { ...candidate, source: "BRANCH", ref: "other" },
    ]);
    const { state } = await form(Projects, {});
    state.quickUrl.value = project.repository;
    state.quickFallback.value = "stable/next";
    await state.connectRepository();
    assert.ok(calls.every(([, method]) => method === "GET"));
    assert.match(state.projectNotice.value, /未能确认备用分支/);
});

test("项目选择 API 身份不影响正式发行与标签，也不会当成 Git 拉取凭证", async (t) => {
    const calls = requests(t, [candidate]);
    const { state } = await form(Projects, {});
    state.credentials.value = [
        {
            id: "api1",
            name: "平台默认",
            origin: "https://api.github.com",
            enabled: true,
            githubApiBound: true,
        },
        {
            id: "api2",
            name: "项目查询",
            origin: "https://api.github.com",
            enabled: true,
        },
        { id: "git", name: "Git", origin: "https://github.com", enabled: true },
    ];
    state.repository.value = project.repository;
    assert.equal(state.defaultApi.value.id, "api1");
    assert.equal(state.gitCredentials.value.length, 1);
    state.credentialChoice.value = "api:api2";
    assert.equal(state.credentialId.value, "");
    assert.equal(state.invalidCredential.value, false);
    assert.equal(state.supportsReleaseOptions.value, true);
    state.source.value = "LATEST_TAG";
    state.gitRef.value = "synology-";
    await state.preview();
    const preview = new URL(calls[0][0], "https://localhost");
    assert.equal(preview.searchParams.get("githubCredentialId"), "api2");
    assert.equal(preview.searchParams.has("credentialId"), false);
    assert.equal(preview.searchParams.get("source"), "LATEST_TAG");
    state.repository.value = "https://github.com.example.net/other/demo";
    assert.equal(state.invalidCredential.value, true);
    state.repository.value = project.repository;
    state.credentialChoice.value = "git";
    assert.equal(state.githubCredentialId.value, "");
    assert.equal(state.useGitHubRelease.value, false);
});

const goTools = [{ tool: "go", constraint: ">=1.21", evidence: "go.mod" }];
const resolution = {
    template: "go",
    platform: "linux/amd64",
    image: "example.invalid/go@sha256:" + "b".repeat(64),
    tag: "1.22",
    lock: "linux/amd64;go=1.22.0",
    versions: { go: "1.22.0" },
    source: "registry",
    environment: null,
};
const armResolution = {
    ...resolution,
    platform: "linux/arm64",
    image: "example.invalid/go@sha256:" + "c".repeat(64),
    lock: "linux/arm64;go=1.22.0",
};
function sourceTools() {
    const inputs = analysis();
    inputs[2].buildLocations[0].tools = goTools;
    return inputs;
}

test("只输入仓库地址，匹配群晖 ARM64，按正式版本与原生优先策略初始化", async (t) => {
    const inputs = sourceTools();
    inputs[1].architecture = "armv8";
    const current = { ...candidate, ref: "v1.2.3", assets: [] };
    const created = { ...project, deploymentPolicy: "NATIVE_PREFERRED" };
    const calls = requests(t, [
        [],
        current,
        created,
        { items: [created], total: 1, page: 1, pageSize: 20 },
        empty,
        current,
        ...inputs,
        armResolution,
        enabled,
    ]);
    const page = await form(Projects, {});
    page.state.quickUrl.value = project.repository;
    await page.state.connectRepository();
    assert.equal(calls[2][2].deploymentPolicy, "NATIVE_PREFERRED");
    assert.equal(calls[2][2].source, "RELEASE");
    const { state } = await form(Automation, {
        project: page.state.setupProject.value,
        architecture: page.state.setupArchitecture.value,
        quick: page.state.quick.value,
    });
    await state.load(page.state.quick.value);
    assert.equal(calls.at(-2)[2].platform, "linux/arm64");
    assert.equal(calls.at(-1)[0], setupPath);
    assert.match(calls.at(-1)[2].recipe.packageInfo, /^arch="armv8"$/m);
    assert.equal(
        calls.at(-1)[2].recipe.stages[0].toolchainLock,
        armResolution.lock,
    );
});

test("没有唯一可用架构时等待明确选择，不默认 x86 或直接发布", async (t) => {
    const inputs = sourceTools();
    inputs[1].architecture = null;
    const calls = requests(t, [
        empty,
        tagCandidate,
        inputs[0],
        inputs[1],
        ...inputs,
        armResolution,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.match(await render(), /没有唯一可用的目标架构/);
    await state.initialize();
    assert.equal(calls.length, 4);
    await state.chooseTarget({ target: { value: "armv8" } });
    assert.equal(calls.at(-1)[2].platform, "linux/arm64");
    assert.equal(calls.filter(([url]) => url === setupPath).length, 0);
    await state.initialize();
    assert.match(calls.at(-1)[2].recipe.packageInfo, /^arch="armv8"$/m);
});

test("原生优先遇到 Compose 清单仍展示唯一原生入口，等待核对服务依赖", async (t) => {
    const inputs = sourceTools();
    inputs[2].composeFiles = ["compose.yaml"];
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...inputs,
        resolution,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: { ...tag, deploymentPolicy: "NATIVE_PREFERRED" },
        quick: true,
    });
    await state.load(true);
    assert.match(await render(), /此原生配方不包含清单中的服务/);
    assert.equal(calls.filter(([url]) => url === setupPath).length, 0);
    await state.initialize();
    assert.equal(calls.at(-1)[2].recipe.stages[0].autoToolchain, "go");
});

test("自动接入按目录和目标架构解析工具版本，固定镜像和版本锁", async (t) => {
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...sourceTools(),
        resolution,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.deepEqual(calls[5], [
        "/api/admin/toolchains/resolve",
        "POST",
        { template: "go", platform: "linux/amd64", tools: goTools },
    ]);
    assert.match(await render(), /go.mod/);
    assert.match(await render(), /go 1.22.0/);
    const [url, , body] = calls.at(-1);
    assert.equal(url, setupPath);
    assert.equal(body.fallback, null);
    assert.equal(body.recipe.stages[0].image, resolution.image);
    assert.match(
        body.recipe.serviceScript,
        /SPK_DATA_DIR="\$SYNOPKG_PKGVAR"\/'data'/,
    );
    assert.deepEqual(body.recipe.upgradePolicy, {
        paths: ["data"],
        rules: {
            lifecycle: {
                persistentPaths: ["data"],
                verifyStart: true,
                verifyStop: true,
                allowRestore: true,
            },
        },
    });
    assert.equal(body.recipe.cleanupAfterUpgrade, false);
    assert.equal(body.recipe.stages[0].autoToolchain, "go");
    assert.equal(body.recipe.stages[0].toolchainLock, resolution.lock);
});

for (const [template, output, artifactPath, launch, tool] of [
    [
        "cargo",
        "target/release/shelf",
        "target/release/shelf",
        "./shelf",
        "rust",
    ],
    ["cmake", "dist/bin/lantern", "dist", "./dist/bin/lantern", "cmake"],
]) {
    test(template + " 唯一的可执行产物直接进入组包与升级策略", async (t) => {
        const inputs = analysis();
        inputs[2].buildLocations = [
            {
                workDirectory: ".",
                templates: [template],
                outputs: [output],
                tools: [{ tool, constraint: "*", evidence: template }],
            },
        ];
        const match = {
            ...resolution,
            template,
            versions: { [tool]: "1.2.3" },
            lock: "linux/amd64;" + tool + "=1.2.3",
        };
        const calls = requests(t, [
            empty,
            tagCandidate,
            ...inputs,
            match,
            enabled,
        ]);
        const { state } = await form(Automation, { project: tag, quick: true });
        await state.load(true);
        const [url, , body] = calls.at(-1);
        assert.equal(url, setupPath);
        assert.equal(body.recipe.stages[0].artifactPath, artifactPath);
        assert.ok(body.recipe.serviceScript.includes("exec " + launch));
        assert.deepEqual(body.recipe.upgradePolicy.paths, ["data"]);
    });
}

test("自动接入保留无归档的预设工具锁，重新固定镜像可退出自动选型", async (t) => {
    const inputs = sourceTools();
    const environment = inputs[0].environments[0];
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...inputs,
        {
            ...resolution,
            environment,
            image: environment.image,
            source: "PRESET",
        },
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.match(await render(), /新提交将复核工具版本/);
    const stage = calls.at(-1)[2].recipe.stages[0];
    assert.equal(stage.image, environment.image);
    assert.equal(stage.autoToolchain, "preset:go");
    assert.equal(stage.toolchainLock, resolution.lock);
    state.pinImage();
    const fixed = state.draft(state.preset.value).stages[0];
    assert.equal(fixed.image, stage.image);
    assert.equal("autoToolchain" in fixed, false);
    assert.equal("toolchainLock" in fixed, false);
});

test("匹配固定预设时不附加自动标记", async (t) => {
    const inputs = sourceTools();
    const environment = inputs[0].environments[0];
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...inputs,
        { ...resolution, environment, image: environment.image, lock: null },
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.match(await render(), /匹配预设 go/);
    const stage = calls.at(-1)[2].recipe.stages[0];
    assert.equal(stage.image, environment.image);
    assert.equal("autoToolchain" in stage, false);
    assert.equal("toolchainLock" in stage, false);
});

test("顶栏选择 ARM64 后源码快速接入的解析平台、预览、INFO、镜像和锁一致", async (t) => {
    const calls = requests(t, [
        [tag],
        empty,
        tagCandidate,
        ...sourceTools(),
        armResolution,
        enabled,
    ]);
    const page = await form(Projects, {});
    assert.match(await page.render(), /源码目标架构/);
    page.state.quickMode.value = "release";
    assert.doesNotMatch(await page.render(), /源码目标架构/);
    page.state.quickMode.value = "auto";
    page.state.quickArchitecture.value = "armv8";
    page.state.quickUrl.value = tag.repository;
    await page.state.connectRepository();
    assert.equal(page.state.setupArchitecture.value, "armv8");
    const { state, render } = await form(Automation, {
        project: tag,
        architecture: page.state.setupArchitecture.value,
        quick: true,
    });
    await state.load(true);
    assert.equal(calls.at(-2)[2].platform, "linux/arm64");
    const [url, , body] = calls.at(-1);
    assert.equal(url, setupPath);
    assert.match(body.recipe.packageInfo, /^arch="armv8"$/m);
    assert.equal(body.recipe.stages[0].image, armResolution.image);
    assert.equal(body.recipe.stages[0].toolchainLock, armResolution.lock);
    const html = await render();
    assert.match(html, /value="armv8"[^>]*selected/);
    assert.match(html, /arch=&quot;armv8&quot;/);
    assert.match(html, /linux\/arm64/);
});

test("源码切换架构撤销确认，延迟的成功与失败都不能覆盖最新解析", async (t) => {
    const oldArm = Promise.withResolvers();
    const oldIntel = Promise.withResolvers();
    const calls = requests(t, [
        monitor,
        tagCandidate,
        ...sourceTools(),
        resolution,
        oldArm.promise,
        oldIntel.promise,
        armResolution,
        enabled,
    ]);
    const { state, render } = await form(Automation, { project: tag });
    await state.load();
    state.confirmed.value = true;
    const first = state.changeArchitecture({ target: { value: "armv8" } });
    await setImmediate();
    assert.equal(state.matched.value, undefined);
    assert.equal(state.confirmed.value, false);
    assert.match(await render(), /正在匹配 armv8/);
    await state.initialize();
    assert.equal(calls.at(-1)[0], "/api/admin/toolchains/resolve");
    const second = state.changeArchitecture({ target: { value: "x86_64" } });
    await setImmediate();
    await state.changeArchitecture({ target: { value: "armv8" } });
    oldIntel.resolve(resolution);
    oldArm.resolve(Response.json({ msg: "早期请求失败" }, { status: 503 }));
    await Promise.all([first, second]);
    assert.equal(state.matched.value.image, armResolution.image);
    assert.equal(state.matchError.value, "");
    assert.equal(state.localEnvironment.value, undefined);
    assert.equal(state.resolving.value, false);
    await state.initialize();
    assert.equal(calls.filter(([url]) => url === setupPath).length, 0);
    state.confirmed.value = true;
    await state.initialize();
    const { recipe } = calls.at(-1)[2];
    assert.match(recipe.packageInfo, /^arch="armv8"$/m);
    assert.equal(recipe.stages[0].toolchainLock, armResolution.lock);
    assert.equal(calls.filter(([url]) => url.includes("/analysis?")).length, 1);
});

test("手动固定镜像后不切换架构，恢复自动匹配后允许按新目标重新解析", async (t) => {
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...sourceTools(),
        resolution,
        armResolution,
        enabled,
    ]);
    const { state, render } = await form(Automation, { project: tag });
    await state.load();
    state.pinImage();
    await state.changeArchitecture({ target: { value: "armv8" } });
    assert.equal(calls.length, 6);
    assert.equal(state.architecture.value, "x86_64");
    assert.equal(state.localEnvironment.value.image, resolution.image);
    assert.match(await render(), /已固定镜像/);
    state.selectMatched();
    await state.changeArchitecture({ target: { value: "armv8" } });
    state.pinImage();
    await state.initialize();
    const { recipe } = calls.at(-1)[2];
    assert.match(recipe.packageInfo, /^arch="armv8"$/m);
    assert.equal(recipe.stages[0].image, armResolution.image);
    assert.equal("autoToolchain" in recipe.stages[0], false);
});

test("成品 SPK 和固定配方保留原架构，目标不一致时不会自动发布", async (t) => {
    const calls = requests(t, [
        empty,
        candidate,
        { profiles: [] },
        ...analysis(),
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project,
        architecture: "armv8",
    });
    await state.load(true);
    assert.doesNotMatch(await render(), /目标架构/);
    await state.switchSource();
    assert.match(await render(), /此配方固定使用 x86_64/);
    await state.initialize();
    assert.equal(calls.length, 6);
    state.acceptFixedTarget();
    await state.initialize();
    assert.match(calls.at(-1)[2].recipe.packageInfo, /^arch="x86_64"$/m);
});

test("无法匹配时禁止自动提交现有预设，允许用户显式固定镜像", async (t) => {
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...sourceTools(),
        Response.json({ msg: "无法匹配" }, { status: 409 }),
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.equal(calls.length, 6);
    assert.match(await render(), /项目构建镜像/);
    assert.equal(state.localEnvironment.value.image, "");
    state.localEnvironment.value.image = resolution.image;
    await state.initialize();
    const stage = calls.at(-1)[2].recipe.stages[0];
    assert.equal(stage.image, resolution.image);
    assert.equal("autoToolchain" in stage, false);
    assert.equal("toolchainLock" in stage, false);
});

test("多模板时等待明确选择，只发送所选模板要求", async (t) => {
    const inputs = sourceTools();
    inputs[2].buildLocations[0].templates = ["go", "gradle"];
    inputs[2].buildLocations[0].tools = [
        ...goTools,
        { tool: "jdk", constraint: "21", evidence: "build.gradle" },
    ];
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...inputs,
        ...inputs,
        resolution,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.equal(calls.length, 5);
    assert.match(await render(), /构建目录与模板/);
    assert.match(await render(), /jdk 21/);
    await state.chooseTemplate({ target: { value: "0" } });
    assert.deepEqual(calls.at(-1), [
        "/api/admin/toolchains/resolve",
        "POST",
        { template: "go", platform: "linux/amd64", tools: goTools },
    ]);
    assert.equal(state.item.value.template, "go");
    state.pinImage();
    assert.equal(state.localEnvironment.value.image, resolution.image);
    state.selectMatched();
    assert.equal(state.localEnvironment.value, undefined);
});

function withNode(architecture = "x86_64") {
    const inputs = analysis();
    inputs[2].buildLocations = [];
    inputs[2].onboardingMatches = [
        {
            id: "rule-1",
            name: "通用原生服务",
            script: {
                runtime: "shell",
                workDirectory: "services/api",
                image: "registry.example.org/sdk@sha256:" + "d".repeat(64),
                command: "make package",
            },
            onboarding: {
                architecture,
                matchFiles: ["Makefile", "app.config"],
                artifactPath: "dist",
                startCommand: "./dist/server",
                readyCommand: "./dist/check",
                port: 8100,
                dataDirectory: "app/state",
                dependencyArchiveSha256: "c".repeat(64),
            },
        },
    ];
    return inputs;
}

test("仅匹配到节点库时先展示脚本，确认后按固定提交和目标架构复制配方", async (t) => {
    const inputs = withNode("armv8");
    inputs[1].architecture = "armv8";
    const calls = requests(t, [empty, tagCandidate, ...inputs, enabled]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    const html = await render();
    assert.match(html, /核对节点库脚本/);
    for (const text of [
        "Makefile",
        "make package",
        "./dist/check",
        "registry.example.org/sdk@",
        "app/state",
        "armv8",
    ]) {
        assert.ok(html.includes(text), text);
    }
    await state.initialize();
    assert.equal(calls.length, 5);
    state.confirmed.value = true;
    await state.initialize();
    assert.equal(calls.at(-1)[0], setupPath);
    const { recipe, fallback, commitSha, startNow } = calls.at(-1)[2];
    assert.equal(commitSha, candidate.commitSha);
    assert.ok(startNow);
    assert.equal(fallback, null);
    assert.equal(recipe.stages.length, 1);
    const [stage] = recipe.stages;
    const { script, onboarding } = inputs[2].onboardingMatches[0];
    for (const key of ["workDirectory", "command", "image"])
        assert.equal(stage[key], script[key]);
    assert.equal(stage.executor, "shell");
    assert.equal(stage.artifactPath, "dist");
    assert.equal(
        stage.dependencyArchiveSha256,
        onboarding.dependencyArchiveSha256,
    );
    assert.match(recipe.packageInfo, /arch="armv8"/);
    assert.match(recipe.packageInfo, /adminport="8100"/);
    assert.match(recipe.serviceScript, /\.\/dist\/server/);
    assert.match(recipe.serviceScript, /\.\/dist\/check/);
    assert.deepEqual(recipe.upgradePolicy.paths, ["app/state"]);
});

test("节点库和内置方案同时匹配时等待选择，按节点 ID 重新核对，无默认执行", async (t) => {
    const inputs = withNode();
    inputs[2].buildLocations = analysis()[2].buildLocations;
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...inputs,
        ...inputs,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.equal(calls.length, 5);
    assert.equal(state.item.value, undefined);
    assert.match(await render(), /有多种构建方案/);
    assert.equal(state.alternatives.value.length, 2);
    await state.chooseTemplate({ target: { value: "1" } });
    assert.equal(state.item.value.node.id, "rule-1");
    assert.equal(state.confirmed.value, false);
    await state.initialize();
    assert.equal(calls.length, 8);
    assert.ok(!calls.some(([url]) => url === setupPath));
});

test("多个同名节点分开选择，节点已删除时不替换为其他方案", async (t) => {
    const inputs = withNode();
    inputs[2].onboardingMatches.push({
        ...inputs[2].onboardingMatches[0],
        id: "rule-2",
    });
    const calls = requests(t, [empty, tagCandidate, ...inputs, ...withNode()]);
    const { state } = await form(Automation, { project: tag, quick: true });
    await state.load(true);
    assert.equal(state.alternatives.value.length, 2);
    await state.chooseTemplate({ target: { value: "1" } });
    assert.match(state.error.value, /不再匹配/);
    assert.equal(state.item.value, undefined);
    assert.ok(!calls.some(([url]) => url === setupPath));
});

for (const situation of ["架构不符", "未完成扫描", "已关闭接入窗口"]) {
    test(situation + "时不自动创建流水线", async (t) => {
        const inputs =
            situation === "已关闭接入窗口"
                ? analysis()
                : withNode(situation === "架构不符" ? "armv8" : "x86_64");
        if (situation === "未完成扫描") inputs[2].analysisTruncated = true;
        const calls = requests(t, [empty, tagCandidate, ...inputs]);
        const { state } = await form(Automation, { project: tag, quick: true });
        const pending = state.load(true);
        if (situation === "已关闭接入窗口") state.open.value = false;
        await pending;
        if (situation === "架构不符")
            assert.match(state.error.value, /不支持目标架构/);
        if (situation === "未完成扫描")
            assert.match(state.error.value, /扫描不完整/);
        assert.equal(state.alternatives.value.length, 0);
        assert.equal(calls.length, 5);
    });
}

test("已保存项目区单独展示接入设置，删除操作收进更多并保持项目关联", async (t) => {
    const { state, render } = await form(Projects, {});
    state.projectPage.value = {
        items: [project],
        page: 1,
        pageSize: 25,
        total: 1,
    };
    const html = await render();
    assert.match(
        html,
        /接入 Git 项目.*自动接入会做什么.*已保存项目.*接入设置.*更多操作/s,
    );
    assert.doesNotMatch(html, /删除项目/);
    assert.equal((html.match(/>\s*自动接入\s*<\/button>/g) ?? []).length, 1);
    let focused = false;
    const trigger = {
        getBoundingClientRect: () => ({ left: 40, bottom: 200 }),
        focus() {
            focused = true;
        },
    };
    state.openProjectMenu({ currentTarget: trigger }, project);
    assert.equal(state.projectMenu.value.project.id, project.id);
    assert.match(await render(), /编辑项目.*删除项目.*删除项目及历史/s);
    state.closeProjectMenu(true);
    assert.ok(focused);
    assert.equal(state.projectMenu.value, undefined);
});

test("Go 模块缺少 main 证据，不把工具库直接作为服务发布", async (t) => {
    const input = sourceTools();
    input[2].buildLocations[0].entries = [];
    const calls = requests(t, [empty, tagCandidate, ...input, resolution]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.equal(state.start.value, "");
    assert.equal(
        calls.some(([url]) => url === setupPath),
        false,
    );
    assert.match(await render(), /未确认 Go 主程序/);
});

test("自动接入显示子模块和混合语言风险，仅在复核后创建流水线", async (t) => {
    const input = sourceTools();
    input[2].gitlinkCount = 2;
    input[2].buildLocations[0].entries = ["func main()"];
    input[2].buildLocations.push({
        workDirectory: "frontend",
        templates: ["npm"],
        checks: ["缺少 build 脚本"],
    });
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...input,
        ...input,
        resolution,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    const html = await render();
    assert.match(html, /2 个 Git 子模块/);
    assert.match(html, /多种技术栈/);
    assert.match(html, /自动验收策略/);
    assert.match(html, /安装包结构/);
    await state.chooseTemplate({ target: { value: "0" } });
    assert.equal(state.start.value, "./dist/app");
    await state.initialize();
    assert.equal(
        calls.some(([url]) => url === setupPath),
        false,
    );
    state.confirmed.value = true;
    await state.initialize();
    assert.equal(calls.at(-1)[0], setupPath);
});

test("容器端口只推荐 TCP，存储和依赖服务需确认，不向审批接口写入推断结果", async (t) => {
    const input = sourceTools();
    input[2].containers = [
        {
            file: "compose.yaml",
            ports: ["5678:1234"],
            volumes: ["/data"],
            dependencies: ["db"],
            checks: [],
        },
    ];
    input[2].composeFiles = ["compose.yaml"];
    const calls = requests(t, [empty, tagCandidate, ...input, resolution]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    const html = await render();
    assert.match(html, /TCP 端口/);
    assert.match(html, /文件持久化/);
    assert.match(html, /依赖服务/);
    assert.doesNotMatch(html, /已验证 HTTP/);
    assert.equal(
        calls.some(
            ([url]) => url.includes("auto-acceptance") || url === setupPath,
        ),
        false,
    );
});

test("快速接入可以打开对应项目的自动验收页，不触发流水线", async (t) => {
    const calls = requests(t, [[project]]);
    const opened = [];
    const { state } = await form(Projects, {
        onOpenProjectSection: (...args) => opened.push(args),
    });
    state.quickUrl.value = project.repository;
    await state.connectRepository();
    state.editAcceptance();
    assert.deepEqual(opened, [["auto-acceptance", project.id]]);
    assert.equal(state.setupProject.value, undefined);
    assert.deepEqual(calls, [[path, "GET", undefined]]);
});

const observed = { ...candidate, checkedAt: "2026-12-01T00:00:00Z" };
test("上游项目检查区分撤版、原版本恢复、同名重新发布和跟踪新版", async () => {
    const { state, render } = await form(Projects, {});
    state.editorOpen.value = true;
    for (const [change, label] of Object.entries({
        WITHDRAWN: "上游撤版",
        RESTORED: "原版本已恢复",
        REISSUED: "同名版本重新发布",
        RECOVERED: "新版已恢复跟踪",
    })) {
        state.candidate.value = {
            ...observed,
            assets: [],
            commitSha: change === "WITHDRAWN" ? null : observed.commitSha,
            change,
        };
        assert.ok((await render()).includes(label), change);
    }
});

test("按已检测提交读取仓库建议，显式勾选后仅补充草稿中缺少的模块", async (t) => {
    const report = {
        ...analysis()[2],
        evidence: ["openapi.yaml"],
        containers: [{ ports: ["5353/udp"] }],
    };
    const calls = requests(t, [observed, { analysis: report }]);
    const draft = {
        mode: "AUTO",
        required: ["files", "process"],
        dataPaths: ["data"],
        ai: false,
        port: 8080,
    };
    const changes = [];
    const { state, render } = await form(Suggested, {
        projectId: project.id,
        modelValue: JSON.stringify(draft),
        "onUpdate:modelValue": (value) => changes.push(JSON.parse(value)),
    });
    assert.equal(calls.length, 0);
    await state.readSuggestions();
    const html = await render();
    assert.match(html, /接口描述文件/);
    assert.doesNotMatch(html, /TCP 端口/);
    assert.deepEqual(changes, []);
    state.selected.value = ["process", "http", "tcp"];
    state.applySuggestions();
    assert.deepEqual(changes, [
        { ...draft, required: ["files", "process", "http"] },
    ]);
    assert.deepEqual(calls, [
        [checkPath, "GET", undefined],
        [
            path + "/existing/analysis?commitSha=" + candidate.commitSha,
            "GET",
            undefined,
        ],
    ]);
});

test("候选版本变化或分析失败时不采纳历史建议，保留无效草稿供手工修正", async (t) => {
    const report = analysis()[2];
    requests(t, [
        observed,
        { analysis: { ...report, commitSha: "e".repeat(40) } },
        observed,
        { analysis: report, errorCode: "FAILED" },
        observed,
        { analysis: report },
    ]);
    const { state, render } = await form(Suggested, {
        projectId: project.id,
        modelValue: "{",
        "onUpdate:modelValue": () => assert.fail("不能覆盖草稿"),
    });
    for (let i = 0; i < 2; i++) {
        await state.readSuggestions();
        assert.match(await render(), /没有可用的仓库分析/);
        assert.equal(state.report.value, null);
    }
    await state.readSuggestions();
    state.selected.value = ["archive"];
    state.applySuggestions();
    assert.match(await render(), /策略 JSON 格式有误/);
});

test("子目录未找到构建模板时，即使根目录有 Go 主程序也要复核", async (t) => {
    const input = sourceTools();
    input[2].buildLocations.push({
        workDirectory: "frontend",
        templates: [],
        checks: ["缺少当前目录的锁文件，请检查工作区根目录"],
    });
    const calls = requests(t, [empty, tagCandidate, ...input, resolution]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.equal(
        calls.some(([url]) => url === setupPath),
        false,
    );
    assert.match(await render(), /frontend.*缺少当前目录的锁文件/);
});

test("Dockerfile 构建阶段名称不作为进程和重启证据", async (t) => {
    const analysis = {
        commitSha: observed.commitSha,
        buildLocations: [
            {
                workDirectory: ".",
                templates: ["buildkit"],
                entries: ["stage/build", "stage/runtime"],
            },
        ],
    };
    requests(t, [observed, { analysis }]);
    const { state } = await form(Suggested, {
        projectId: project.id,
        modelValue: "{}",
    });
    await state.readSuggestions();
    assert.deepEqual(
        state.suggestions.value.checks.flatMap((group) => group.modules),
        ["archive"],
    );
});

test("已授权 GitLab 子组仓库可直接接入，协议编辑只提交来源和修订", async (t) => {
    const origin = "https://git.example:9443";
    const assigned = { origin, provider: "GITLAB", revision: 2 };
    const saved = {
        ...project,
        repository: origin + "/group/team/service",
        name: "service",
    };
    const calls = requests(t, [
        [{ ...assigned, provider: "GIT", revision: 1 }],
        assigned,
        [],
        candidate,
        saved,
        { items: [saved], total: 1, page: 1, pageSize: 20 },
    ]);
    const { state, render } = await form(Projects, {});
    await state.loadForges();
    assert.match(await render(), /来源协议与附件能力/);
    state.draftProviders.value[origin] = "GITLAB";
    await state.saveForge(state.forges.value[0]);
    assert.deepEqual(calls[1], [
        "/api/admin/upstream/forges",
        "PUT",
        { ...assigned, revision: 1 },
    ]);
    state.quickUrl.value = saved.repository + ".git";
    await state.connectRepository();
    assert.equal(calls[4][2].repository, saved.repository + ".git");
    assert.equal(calls[4][2].source, "RELEASE");
    assert.equal(calls[4][2].name, "service");
    assert.equal(calls[4][2].githubCredentialId, undefined);
});

test("通用 Git 选择最高稳定标签，没有发行附件时不创建取件流程", async (t) => {
    const origin = "https://git.example";
    const saved = {
        ...project,
        repository: origin + "/service.git",
        source: "LATEST_TAG",
    };
    const calls = requests(t, [
        [{ origin, provider: "GIT", revision: 0 }],
        [],
        { ...candidate, source: "TAG", assets: [] },
        saved,
        { items: [saved], total: 1, page: 1, pageSize: 20 },
    ]);
    const { state } = await form(Projects, {});
    await state.loadForges();
    state.quickUrl.value = saved.repository;
    state.quickMode.value = "release";
    await state.connectRepository();
    assert.match(state.projectNotice.value, /通用 Git/);
    assert.equal(calls.length, 1);
    state.quickMode.value = "auto";
    await state.connectRepository();
    assert.match(calls[2][0], /source=LATEST_TAG/);
    assert.equal(calls[3][2].source, "LATEST_TAG");
    assert.equal(calls[3][2].name, "service");
    assert.equal(calls[3][2].repository, saved.repository);
});

test("多个已同步目标等待明确选择，按实际芯片选择构建环境并冻结固件", async (t) => {
    const inputs = sourceTools();
    inputs[1].profiles = [
        { ...inventoryX86, buildArchitecture: "x86_64" },
        { ...inventoryArm, buildArchitecture: "armv8" },
    ];
    const calls = requests(t, [
        empty,
        tagCandidate,
        inputs[0],
        inputs[1],
        ...inputs,
        armResolution,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.match(await render(), /明确选择目标/);
    await state.initialize();
    assert.equal(calls.length, 4);
    await state.selectProfile({ target: { value: state.keyOf(inventoryArm) } });
    assert.equal(calls.at(-1)[2].platform, "linux/arm64");
    await state.initialize();
    const [url, , body] = calls.at(-1);
    assert.equal(url, setupPath);
    assert.deepEqual(body.target, inventoryArm);
    assert.match(body.recipe.packageInfo, /^os_min_ver="7.2-64570"$/m);
    assert.match(body.recipe.packageInfo, /^arch="armv8"$/m);
});
test("成品自动发布没有有效机型时不回退到固定机型", async (t) => {
    const calls = requests(t, [empty, candidate, { profiles: [] }]);
    const { state, render } = await form(Automation, { project });
    await state.load();
    assert.match(await render(), /没有已同步的有效机型/);
    await state.initialize({ packageId: "App", assetName: "app.spk" });
    assert.equal(calls.length, 3);
});

test("Compose 自动接入按 ARM64 设备写入 INFO，预备与归档只选同架构镜像", async (t) => {
    const [policy, target, layout] = analysis();
    const arm = "sha256:" + "b".repeat(64);
    policy.environments[0].platform = "linux/amd64";
    policy.environments.push({
        name: "arm",
        image: arm,
        executor: "shell",
        platform: "linux/arm64",
    });
    target.profiles = [{ ...inventoryArm, buildArchitecture: "armv8" }];
    layout.buildLocations = [];
    layout.containerAllowed = true;
    layout.composeFiles = ["compose.yaml"];
    layout.containers = [
        {
            file: "compose.yaml",
            digest: "a".repeat(64),
            service: "app",
            image: "example/app@sha256:" + "c".repeat(64),
            ports: ["5678:1234"],
            volumes: [],
            dependencies: [],
            checks: [],
        },
    ];
    const calls = requests(t, [
        empty,
        tagCandidate,
        policy,
        target,
        layout,
        enabled,
    ]);
    const { state } = await form(Automation, {
        project: { ...tag, deploymentPolicy: "CONTAINER_ALLOWED" },
        quick: true,
    });
    await state.load(true);
    if (calls.at(-1)[0] !== setupPath) {
        state.confirmed.value = true;
        await state.initialize();
    }
    const [url, , body] = calls.at(-1);
    assert.equal(url, setupPath, state.error.value);
    assert.deepEqual(body.target, inventoryArm);
    assert.match(body.recipe.packageInfo, /^arch="armv8"$/m);
    assert.match(
        body.recipe.packageInfo,
        /^install_dep_packages="ContainerManager>=1432"$/m,
    );
    assert.deepEqual(
        body.recipe.stages.map((step) => [step.executor, step.image]),
        [
            ["shell", arm],
            ["compose", arm],
        ],
    );
});

const serverNodeTools = [
    { tool: "node", constraint: ">=22", evidence: "package.json" },
];
const serverNodeMatch = {
    ...resolution,
    template: "npm",
    image: "example.invalid/node@sha256:" + "a".repeat(64),
    versions: { node: "22.0.0" },
    lock: "linux/amd64;node=22.0.0",
};
function webAndGo() {
    const inputs = sourceTools();
    inputs[2].buildLocations[0].plan = {
        goTarget: ".",
        webDirectory: "ui",
        webOutput: "ui/dist",
    };
    inputs[2].buildLocations.push({
        workDirectory: "ui",
        templates: ["npm"],
        tools: serverNodeTools,
    });
    return inputs;
}
test("确认 go:embed 指向相邻的前端产物后，分步锁定两个镜像再由 Go 组包", async (t) => {
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...webAndGo(),
        resolution,
        serverNodeMatch,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.equal(calls.at(-1)[0], setupPath, (await render()).slice(0, 1400));
    const recipe = calls.at(-1)[2].recipe;
    assert.equal(recipe.packageStep, "app");
    assert.equal(recipe.stages.length, 2);
    const [web, go] = recipe.stages;
    assert.equal(web.workDirectory, "ui");
    assert.equal(web.toolchainLock, serverNodeMatch.lock);
    assert.equal(web.image, serverNodeMatch.image);
    assert.deepEqual(go.inputSteps, ["web"]);
    assert.equal(go.toolchainLock, resolution.lock);
    assert.match(go.command, /test ! -L .\/ui/);
    assert.match(go.command, /cp -R -- \/stage-inputs\/web\/dist .\/ui\/dist/);
    assert.match(go.command, /go build -mod=readonly -o dist\/app [.]$/);
    assert.match(recipe.serviceScript, /exec .\/dist\/app/);
});
test("前端和服务端的目标架构不一致时不调度", async (t) => {
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...webAndGo(),
        resolution,
        { ...serverNodeMatch, platform: "linux/arm64" },
    ]);
    const { state } = await form(Automation, { project: tag, quick: true });
    await state.load(true);
    assert.equal(calls.filter(([url]) => url === setupPath).length, 0);
    assert.equal(calls.at(-1)[2].template, "npm");
});
test("独立 Node.js 入口只接受指定的 DSM 运行时和 dist 文件名", async (t) => {
    const inputs = sourceTools();
    inputs[2].buildLocations = [
        {
            workDirectory: "api",
            templates: ["npm"],
            tools: serverNodeTools,
            entries: ["scripts.start"],
            plan: { nodeEntry: "dist/server.cjs" },
        },
    ];
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...inputs,
        serverNodeMatch,
        enabled,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    state.executable.value = "/var/packages/runtime22/target/bin/node";
    await state.load(true);
    assert.equal(calls.at(-1)[0], setupPath, (await render()).slice(0, 1400));
    const recipe = calls.at(-1)[2].recipe;
    assert.match(recipe.packageInfo, /install_dep_packages="runtime22"/);
    assert.match(
        recipe.serviceScript,
        /^#!\/bin\/sh\n# sspks-node=dist\/server.cjs\n/,
    );
    assert.match(
        recipe.serviceScript,
        /exec \/var\/packages\/runtime22\/target\/bin\/node .\/dist\/server.cjs/,
    );
});
test("未确认群晖上的 Node.js 运行时保留提示，不自动接入", async (t) => {
    const inputs = sourceTools();
    inputs[2].buildLocations = [
        {
            workDirectory: "api",
            templates: ["npm"],
            tools: serverNodeTools,
            entries: ["scripts.start"],
            plan: { nodeEntry: "dist/server.cjs" },
        },
    ];
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...inputs,
        serverNodeMatch,
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    assert.equal(calls.filter(([url]) => url === setupPath).length, 0);
    assert.match(await render(), /请核实 DSM 启动环境能直接运行 node/);
});

test("确认后返回后台回执，重新进入只轮询该请求，不再次触发初始化", async (t) => {
    const task = { id: "queue1", state: "PENDING" };
    const pending = { ...empty, onboarding: task };
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...sourceTools(),
        resolution,
        pending,
        pending,
        { ...enabled, onboarding: { ...task, state: "ENABLED" } },
    ]);
    const first = await form(Automation, { project: tag, quick: true });
    await first.state.load(true);
    assert.match(await first.render(), /关闭，后台继续/);
    first.state.stopPolling();
    const again = await form(Automation, { project: tag, quick: true });
    await again.state.load(true);
    await again.state.checkOnboarding();
    assert.equal(again.state.pending.value, "");
    assert.equal(again.state.error.value, "");
    assert.equal(calls.filter(([url]) => url === setupPath).length, 1);
});
test("只显示本次接入失败的原因，不自动重试或把失败报告为已调度", async (t) => {
    const task = { id: "queue2", state: "PENDING" };
    const calls = requests(t, [
        { ...empty, onboarding: task },
        {
            ...empty,
            onboarding: { ...task, state: "FAILED", message: "提交已变化" },
        },
    ]);
    const { state, render } = await form(Automation, {
        project: tag,
        quick: true,
    });
    await state.load(true);
    await state.checkOnboarding();
    assert.match(await render(), /提交已变化/);
    assert.equal(calls.filter(([url]) => url === setupPath).length, 0);
});

test("按已授权版本接入只提交授权 ID 与新套件信息，默认人工审批且允许单独选用自动发布", async (t) => {
    const request = {
        grantId: "scope",
        packageInfo: 'package="new-app"\nversion="1.3.1"',
    };
    const calls = requests(t, [
        empty,
        tagCandidate,
        ...sourceTools(),
        resolution,
        enabled,
        enabled,
    ]);
    const { state } = await form(Automation, { project: tag });
    await state.load(false);
    await state.applyRecipe(request);
    assert.equal(calls.at(-1)[0], setupPath);
    assert.deepEqual(calls.at(-1)[2].reuse, request);
    assert.equal(calls.at(-1)[2].approvalMode, "MANUAL");
    assert.ok(!("recipe" in calls.at(-1)[2]));
    await state.applyRecipe(request, true);
    assert.equal(calls.at(-1)[2].approvalMode, "AUTO");
});

test("复用预览带入源架构，套件 ID 和版本取自目标项目", async (t) => {
    const { default: Grants } = await vite.ssrLoadModule(
        "/src/components/RecipeGrants.vue",
    );
    const calls = requests(t, [
        {
            versions: [],
            issued: [],
            received: [{ id: "scope", recipeKey: "web", version: 1 }],
        },
        {
            packageInfo: 'package="original"\narch="armv8"\nversion="0.0.1"\n',
            stages: [{ stepKey: "web", executor: "npm" }],
            packageStep: "web",
            serviceScript: "#!/bin/sh",
        },
    ]);
    const { state, render } = await form(Grants, {
        project: tag,
        commit: tagCandidate.commitSha,
        version: "1.3.2",
        disabled: false,
        allowReceive: true,
    });
    await state.load();
    state.grant.value = "scope";
    await state.inspect();
    assert.equal(calls.at(-1)[0], workflowPath + "/recipe-grants/scope");
    assert.match(state.packageInfo.value, /package="example-native"/);
    assert.match(state.packageInfo.value, /version="1.3.2"/);
    assert.match(state.packageInfo.value, /arch="armv8"/);
    assert.match(await render(), /启用并首跑，发布前人工审批/);
    assert.equal(state.reviewed.value, false);
});

test("后台识别受理后可关页，在接入设置读取已保存报告，不自动提交审批", async (t) => {
    const pending = { id: "scan", state: "PENDING", mode: "source" };
    const ready = {
        ...pending,
        state: "READY",
        commitSha: tagCandidate.commitSha,
    };
    const [policy, target, report] = analysis();
    const calls = requests(t, [
        { ...empty, discovery: { state: "IDLE" } },
        pending,
        { ...empty, discovery: pending },
        ready,
        { ...empty, discovery: ready },
        tagCandidate,
        policy,
        target,
        { analysis: report },
    ]);
    const first = await form(Automation, {
        project: tag,
        quick: true,
        mode: "source",
    });
    await first.state.load(true);
    assert.match(await first.render(), /后台检测版本并识别仓库声明/);
    first.state.stopPolling();
    const reopened = await form(Automation, { project: tag, mode: "source" });
    await reopened.state.load();
    await reopened.state.checkOnboarding();
    assert.equal(reopened.state.error.value, "");
    assert.match(await reopened.render(), /构建应用 → 生成 SPK/);
    assert.deepEqual(
        calls.filter(([, method]) => method === "POST"),
        [[workflowPath + "/discovery?mode=source", "POST", undefined]],
    );
    assert.ok(
        calls.some(
            ([url, method]) => url.includes("/analysis?") && method === "GET",
        ),
    );
});

test("关页后候选发生变化时不使用过期的后台分析", async (t) => {
    const calls = requests(t, [
        {
            ...empty,
            discovery: {
                state: "READY",
                mode: "source",
                commitSha: "e".repeat(40),
            },
        },
        tagCandidate,
    ]);
    const { state } = await form(Automation, { project: tag, mode: "source" });
    await state.load();
    assert.match(state.error.value, /版本发生变化/);
    assert.equal(calls.length, 2);
    assert.ok(calls.every(([, method]) => method === "GET"));
});
