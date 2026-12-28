import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";
import {
    readLibraryFile,
    gitFileError,
    safeDraft,
    templateChanges,
    templateGroups,
    importPlan,
    canSaveDraft,
} from "../src/utils/workflowLibrary.ts";

const vite = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const root = "/api/admin/workflow-library";
const git = "/api/admin/workflow-git/p%2B1";
const project = { id: "p+1", name: "目标项目", source: "WORKSPACE" };
const repo = {
    id: "repo",
    name: "来源项目",
    source: "RELEASE",
    repository: "https://example.invalid/project",
};
const projects = [project, repo];
const page = "/src/pages/AdminWorkflowLibraryPage.vue";
const panel = "/src/components/WorkflowLibraryReview.vue";
const file = {
    format: "JSON",
    source: "WORKSPACE",
    digest: "a".repeat(64),
    content: JSON.stringify({ schema: 1, steps: [{ kind: "SCRIPT" }] }),
    slots: [
        {
            key: "git",
            kind: "GIT_CREDENTIAL",
            label: "确认项目凭证",
            node: "source",
        },
        { key: "run", kind: "SCRIPT", label: "脚本正文", node: "step1" },
    ],
};
const entry = {
    id: "latest",
    name: "测试模板",
    version: 2,
    digest: file.digest,
    createdAt: 1700000000000,
    creator: "operator",
    source: "WORKSPACE",
    description: "适用于独立流程",
};
const first = { ...entry, id: "old", version: 1, digest: "b".repeat(64) };
const preview = {
    valid: true,
    revision: "revision-1",
    digest: file.digest,
    slots: file.slots,
    issues: [],
    missing: [],
    warnings: ["目标未缓存构建镜像"],
    changes: [{ kind: "ADDED", path: "/steps/0" }],
};
const saved = {
    id: "draft",
    projectId: project.id,
    revision: preview.revision,
    digest: file.digest,
    templateId: null,
    creator: "operator",
    createdAt: 1700000000000,
};
const source = {
    sourceProjectId: repo.id,
    commit: "a".repeat(40),
    path: "ci/flow.yaml",
};
const comparison = {
    ...source,
    projectId: project.id,
    format: "YAML",
    content: "schema: 1",
    digest: file.digest,
    previousDigest: first.digest,
    projectRevision: "revision-1",
    changeCount: 1,
    truncated: false,
    changes: [{ path: "", kind: "ADDED" }],
};

async function view(path, props = {}) {
    const { default: Page } = await vite.ssrLoadModule(path);
    let state;
    const wrapper = {
        ...Page,
        setup(parameters, ctx) {
            state ??= Page.setup(parameters, ctx);
            return state;
        },
    };
    const render = () => renderToString(h(wrapper, props));
    const html = await render();
    return { state, render, html };
}

function api(t, reply) {
    const calls = [];
    t.mock.method(globalThis, "fetch", async (url, options) => {
        if (url === "/api/public/csrf")
            return Response.json({
                data: { headerName: "X-CSRF", token: "test" },
            });
        const method = options.method ?? "GET";
        if (method !== "GET") {
            assert.equal(options.headers.get("X-CSRF"), "test");
            assert.equal(
                options.headers.get("Content-Type"),
                "application/json",
            );
        }
        const body = options.body ? JSON.parse(options.body) : undefined;
        calls.push({ url, method, body });
        const data = reply(url, body, method);
        if (data instanceof Response) return data;
        return Response.json({ data });
    });
    return calls;
}

test("限制文件大小和字符编码，Git 只接受项目、完整提交和相对配置路径", async () => {
    assert.deepEqual(
        await readLibraryFile(new File(["schema: 1"], "plan.yml")),
        { content: "schema: 1", format: "YAML" },
    );
    assert.equal(
        (await readLibraryFile(new File(["{}"], "plan.JSON"))).format,
        "JSON",
    );
    for (const f of [
        new File(["x"], "plan.sh"),
        new File(["  "], "plan.yml"),
        new File(["1".repeat(262145)], "plan.json"),
        new File([Uint8Array.of(0xff)], "plan.yaml"),
    ])
        await assert.rejects(readLibraryFile(f));
    assert.equal(gitFileError(source), "");
    for (const invalid of [
        { sourceProjectId: "" },
        { commit: "HEAD" },
        { commit: "A".repeat(40) },
        ...[
            "/tmp/a.json",
            "ci/../a.yaml",
            ".git/a.yml",
            "ci//a.json",
            "ci/other.txt",
            "ci/a.yml?token",
        ].map((path) => ({ path })),
    ])
        assert.ok(gitFileError({ ...source, ...invalid }));
});

test("版本按名称分组，比较 JSON 的增删改路径，不回显内容，限制展示数量", () => {
    assert.deepEqual(templateGroups([first, entry]), [[entry, first]]);
    const changes = templateChanges(
        '{"remove":"sensitive","steps":[1]}',
        '{"new/value":2,"steps":[3]}',
    );
    assert.equal(changes.total, 3);
    assert.deepEqual(
        changes.changes.map((d) => d.path),
        ["/remove", "/steps/0", "/new~1value"],
    );
    assert.ok(!JSON.stringify(changes).includes("sensitive"));
    assert.equal(
        templateChanges("[]", JSON.stringify(Array(201).fill(0))).changes
            .length,
        200,
    );
    assert.equal(templateChanges('{"a":1,"b":2}', '{"b":2,"a":1}').total, 0);
});

test("模板市场把格式和搜索放在一个表单，空结果保留已提交的关键词", async (t) => {
    const calls = api(t, () => []);
    const { state, render, html } = await view(page);
    const toolbar = html.match(/<form\b[^>]*>[\s\S]*?<\/form>/)?.[0];
    assert.ok(toolbar);
    assert.match(toolbar, /文件格式.*<select.*搜索模板.*type="search".*搜索/s);
    assert.match(html, /暂无模板/);
    state.keyword.value = "文章";
    await state.submitFormat();
    state.keyword.value = "尚未检索";
    assert.match(await render(), /没有找到与「文章」匹配的模板/);
    assert.equal(calls.length, 1);
    assert.ok(calls[0].url.startsWith(root + "/templates?"));
    state.selectTab("export");
    assert.match(await render(), /请先选择目标项目/);
    assert.doesNotMatch(await render(), /文件格式/);
});

test("检索模板后可比较上一版本，切换项目时不沿用原绑定", async (t) => {
    const calls = api(t, (url) => {
        if (url === "/api/admin/upstream/projects") return projects;
        if (url.startsWith(root + "/templates?")) return [first, entry];
        if (url === root + "/templates/latest?format=JSON") return file;
        if (url === root + "/templates/old?format=JSON")
            return {
                ...file,
                digest: first.digest,
                content: '{"schema":1,"steps":[]}',
            };
        throw new Error(url);
    });
    const { state, render } = await view(page, {
        initialProjectId: project.id,
    });
    await state.initialize();
    assert.equal(state.project.value.id, project.id);
    state.keyword.value = "模板 +";
    await state.search();
    assert.match(calls[2].url, /keyword=.*%2B/);
    await state.previewTemplate(state.groups.value[0]);
    assert.equal(state.delta.value.total, 1);
    const html = await render();
    assert.match(html, /模板差异/);
    assert.match(html, /确认项目凭证/);
    assert.match(html, /脚本正文/);
    const id = state.inspected.value;
    state.projectId.value = repo.id;
    state.switchProject();
    assert.ok(state.inspected.value > id);
    assert.equal(state.file.value.digest, file.digest);
    assert.ok(calls.every((c) => c.method === "GET"));
});

test("发布同名模板前比较已保存修订，锁定版本号和规范摘要", async (t) => {
    const calls = api(t, (url, _, method) => {
        if (url.startsWith(root + "/export?")) return file;
        if (url.startsWith(root + "/templates?")) return [first];
        if (url === "/api/admin/workflow-library/templates/old?format=JSON")
            return { ...file, digest: first.digest, content: "{}" };
        if (url === root + "/templates" && method === "POST") return entry;
        throw new Error(url);
    });
    const { state } = await view(page, { initialProjectId: project.id });
    state.projects.value = projects;
    state.selectTab("export");
    await state.submitFormat();
    state.templateName.value = entry.name;
    state.description.value = entry.description;
    await state.publish();
    assert.equal(calls.length, 1);
    await state.preparePublication();
    assert.equal(state.previous.value.version, 1);
    await Promise.all([state.publish(), state.publish()]);
    assert.equal(state.error.value, "");
    assert.deepEqual(calls.at(-1).body, {
        projectId: project.id,
        name: entry.name,
        description: entry.description,
        previousVersion: 1,
        expectedDigest: file.digest,
    });
    assert.equal(calls.filter((c) => c.method === "POST").length, 1);
    assert.equal(state.prepared.value, false);
});

test("缺少绑定时阻止保存，修改任一输入必须重新预览，保存只写草稿", async (t) => {
    const calls = api(t, (url, body) => {
        if (url === root + "/preview")
            return body.bindings.run
                ? preview
                : { ...preview, valid: false, missing: ["run"] };
        if (url === root + "/drafts") return { ...saved, templateId: entry.id };
        throw new Error(url);
    });
    const { state, render, html } = await view(panel, {
        file,
        template: entry,
        projects,
        project,
    });
    assert.match(html, /确认使用目标项目已有的 Git 凭证/);
    assert.equal(calls.length, 0);
    await state.compare();
    assert.deepEqual(calls.at(-1).body.bindings, {});
    state.bind("git", "TARGET");
    await state.compare();
    assert.deepEqual(calls.at(-1).body.bindings, { git: "TARGET" });
    assert.match(await render(), /未绑定/);
    assert.equal(state.ready.value, false);
    await state.save();
    state.bind("run", "test");
    assert.equal(state.preview.value, undefined);
    await state.compare();
    assert.deepEqual(calls.at(-1).body.bindings, {
        git: "TARGET",
        run: "test",
    });
    assert.ok(state.ready.value);
    assert.match(await render(), /目标未缓存构建镜像/);
    state.bind("run", "revised");
    assert.equal(state.ready.value, false);
    state.bind("unused", "must not be sent");
    await state.compare();
    await Promise.all([state.save(), state.save()]);
    assert.equal(state.error.value, "");
    assert.match(await render(), /草稿已保存/);
    assert.equal(calls.filter((c) => c.url === root + "/drafts").length, 1);
    assert.deepEqual(calls.at(-1).body, {
        projectId: project.id,
        templateId: entry.id,
        format: file.format,
        content: file.content,
        bindings: { git: "TARGET", run: "revised" },
        expectedRevision: preview.revision,
    });
    assert.equal(canSaveDraft({ ...preview, issues: ["错误"] }), false);
    assert.deepEqual(
        importPlan(project.id, file, { git: "", other: "token" }).bindings,
        {},
    );
});

test("Git 导入只传指定提交，不转发对比记录；关联失败单独重试，草稿不会重复写", async (t) => {
    let attempts = 0;
    const document = {
        ...file,
        format: "YAML",
        content: comparison.content,
        slots: [],
    };
    const calls = api(t, (url, body) => {
        if (url === git + "/compare") return comparison;
        if (url === root + "/inspect") return document;
        if (url === root + "/preview") return { ...preview, revision: null };
        if (url === root + "/drafts") return { ...saved, revision: null };
        if (url === git + "/link") {
            if (++attempts === 1)
                return Response.json({ msg: "关联失败" }, { status: 409 });
            return { ...body, projectId: project.id };
        }
        throw new Error(url);
    });
    const { state: market } = await view(page, {
        initialProjectId: project.id,
    });
    market.projects.value = projects;
    market.selectTab("git");
    market.sourceId.value = repo.id;
    market.commit.value = source.commit;
    market.path.value = source.path;
    await market.compareGit();
    assert.equal(market.error.value, "");
    assert.deepEqual(calls[0].body, source);
    assert.deepEqual(calls[1].body, {
        content: comparison.content,
        format: "YAML",
    });
    const { state, html, render } = await view(panel, {
        project,
        projects,
        file: market.file.value,
        git: market.gitFile.value,
    });
    assert.match(html, /整份工作流/);
    await state.retryLink();
    assert.equal(calls.length, 2);
    await state.compare();
    await state.save();
    assert.match(await render(), /草稿已保留/);
    assert.equal(calls[3].body.expectedRevision, "");
    await state.save();
    await state.retryLink();
    assert.match(await render(), /已关联 Git 提交/);
    assert.equal(calls.filter((c) => c.url === root + "/drafts").length, 1);
    assert.deepEqual(calls.at(-1).body, {
        ...source,
        draftId: saved.id,
        digest: file.digest,
    });
});

test("关联相同内容的项目修订需要提交当前修订 ID，不创建草稿", async (t) => {
    const calls = api(t, (_, body) => ({ ...body, draftId: null }));
    const { state } = await view(panel, {
        project,
        projects,
        file,
        git: { ...comparison, previousDigest: file.digest },
    });
    await state.retryLink();
    assert.equal(state.linked.value, true);
    assert.equal(calls.length, 1);
    assert.deepEqual(calls[0].body, {
        ...source,
        digest: file.digest,
        expectedRevision: comparison.projectRevision,
    });
});

test("导入草稿只在内存展示，过期修订和自动触发配置被拒绝", async (t) => {
    const draft = {
        revision: "id",
        steps: [{ kind: "SCRIPT", id: "step", after: [] }],
        scheduled: false,
        entries: [],
    };
    const current = { revision: "id", steps: [], scheduled: true };
    assert.throws(() => safeDraft(current, { ...draft, revision: "stale" }));
    assert.throws(() => safeDraft(current, { ...draft, scheduled: true }));
    assert.throws(() =>
        safeDraft(current, {
            ...draft,
            entries: [{ enabled: true, mode: "WEBHOOK" }],
        }),
    );
    const calls = api(t, () => draft);
    const { state } = await view("/src/pages/AdminWorkflowPage.vue");
    state.projectId.value = project.id;
    state.useConfiguration(current);
    await state.showLibraryDraft("draft+id");
    assert.equal(state.editingDraftId.value, "draft+id");
    assert.equal(state.selectedId.value, "step");
    assert.equal(state.dirty.value, true);
    assert.equal(current.scheduled, true);
    assert.deepEqual(calls, [
        { url: root + "/drafts/draft%2Bid", method: "GET", body: undefined },
    ]);
});

test("分支同步仅在确认后提交固定快照，冲突只能读取为草稿", async (t) => {
    const target = { branch: "main", path: ".sspks/pipeline.yaml" };
    const preview = {
        ...target,
        projectId: repo.id,
        repository: repo.repository,
        digest: file.digest,
        content: file.content,
        parent: "c".repeat(40),
        revision: "r1",
        changeCount: 1,
        changes: [{ path: "", kind: "ADDED" }],
        ticket: "test-ticket",
        state: "CREATE",
    };
    const sync = "/api/admin/workflow-git/repo";
    const calls = api(t, (url) => {
        if (url === sync + "/preview") return preview;
        if (url === sync + "/push")
            return {
                ...target,
                projectId: repo.id,
                sourceProjectId: repo.id,
                commit: "d".repeat(40),
                projectRevision: "r1",
                digest: file.digest,
            };
        assert.fail(url);
    });
    let pulled;
    const { state, render } = await view(
        "/src/components/WorkflowGitSync.vue",
        {
            project: repo,
            onRead: (value) => (pulled = value),
        },
    );
    state.branch.value = "main";
    await state.preview();
    assert.deepEqual(calls[0].body, target);
    assert.match(await render(), /授权本次/);
    await state.push();
    assert.equal(calls.length, 1);
    state.confirmed.value = true;
    await state.push();
    assert.deepEqual(calls[1].body, {
        ...target,
        expectedRevision: "r1",
        parent: preview.parent,
        digest: file.digest,
        ticket: preview.ticket,
        confirmWrite: true,
    });
    assert.match(await render(), /已写入 main/);
    assert.equal(state.confirmed.value, false);
    preview.state = "CONFLICT";
    preview.remoteDigest = first.digest;
    preview.ticket = null;
    await state.preview();
    assert.match(await render(), /已阻止推送/);
    assert.doesNotMatch(await render(), /提交并推送/);
    state.confirmed.value = true;
    await state.push();
    assert.equal(calls.length, 3);
    state.pull();
    assert.deepEqual(pulled, {
        sourceProjectId: repo.id,
        commit: preview.parent,
        path: preview.path,
    });
});
