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
const { default: Panel } = await vite.ssrLoadModule("/src/components/RecipeReplay.vue");
function view(data) {
    return renderToString(h(Panel, {
        project: "project", taskId: "t1", history: [{
            id: "change", originalRevisionId: "original", startedAt: 100000,
            status: "SUGGESTED", changes: { artifactPath: { before: "dist", after: "<custom>" } },
            ...data,
        }],
    }));
}
test("历史成功建议只复用差异，新任务不继承输出与审批", async () => {
    const html = await renderToString(h({
        ...Panel,
        setup(props, context) {
            const state = Panel.setup(props, context);
            state.matches.value = [{
                id: "source", failedTask: "old", replayId: "prior",
                approvedBy: "reviewer", platform: "linux/amd64",
                stage: "custom-stage-1", image: "sha256:" + "a".repeat(64),
                commitSha: "b".repeat(40), digest: "d".repeat(64),
                changes: { artifactPath: {before: "dist", after: "<custom>"} },
            }];
            return state;
        },
    }, { project:"project", taskId:"current",
        failedTask:{id:"current", state:"FAILED", pipelineRevisionId:"fixed"} }));
    assert.match(html, /查找相同故障的已批准修复/);
    assert.match(html, /复用差异并重新试构建/);
    assert.match(html, /&lt;custom&gt;/);
    assert.doesNotMatch(html, /批准这份修复修订/);
    const queued = await view({reusedFrom:"prior",replayId:"trial",replayState:"QUEUED"});
    assert.match(queued, /复用自修复记录/);
    assert.doesNotMatch(queued,/批准这份修复修订/);
});
test("建议只可提交试构建，保留修改前后的原文", async () => {
    const html=await view({});
    assert.match(html,/保存修复草稿并试构建/);
    assert.match(html,/dist/);
    assert.match(html,/&lt;custom&gt;/);
    assert.doesNotMatch(html,/批准这份修复修订/);
});
test("原任务失败、缺摘要或记录删除时不可审批", async () => {
    for(const state of ["FAILED","QUEUED","SUCCEEDED","DELETED"]) {
        const html=await view({replayId:"attempt",revisionId:"revision",replayState:state,failureStage:"custom-stage-2"});
        assert.doesNotMatch(html,/批准这份修复修订|保存修复草稿/);
        assert.match(html,/构建步骤 2/);
    }
});
test("校验通过后显示人工审批，已批准的记录展示批准人", async () => {
    const verified={replayId:"attempt",replayState:"SUCCEEDED",revisionId:"revision",digest:"f".repeat(64)};
    assert.match(await view(verified),/批准这份修复修订/);
    const html=await view({...verified,approvedBy:"auditor"});
    assert.match(html,/auditor 已批准修订/);
    assert.doesNotMatch(html,/批准这份修复修订/);
});
test("有 Git 凭据时说明取用范围，拒绝超出范围的改动", async () => {
    const html = await view({ gitBinding: "ACTIVE" });
    assert.match(html, /原项目绑定的 Git 凭据/);
    assert.match(html, /保存修复草稿并试构建/);
    const blocked = await view({
        gitBinding: "ACTIVE",
        changes: { workDirectory: { before: ".", after: "another" } },
    });
    assert.match(blocked, /超出了 Git 凭据允许的试构建范围/);
    assert.doesNotMatch(blocked, /保存修复草稿并试构建/);
});
test("Git 绑定失效时隐藏试构建和审批操作", async () => {
    for (const state of [{}, { replayId: "r", revisionId: "d", replayState: "SUCCEEDED", digest: "a".repeat(64) }]) {
        const html = await view({ gitBinding: "STALE", ...state });
        assert.match(html, /Git 凭据绑定已失效/);
        assert.doesNotMatch(html, /保存修复草稿并试构建|批准这份修复修订/);
    }
});
test("独立脚本明确显示目录变更及独立审批，不显示套件修订审批", async () => {
    const result = {
        originalRevisionId: "script:failed",
        changes: { workDirectory: { before: ".", after: "app" } },
        replayId: "trial",
        revisionId: "script:trial",
        digest: "a".repeat(64),
        replayState: "SUCCEEDED",
    };
    const html = await view(result);
    assert.match(html, /保留原命令和固定镜像/);
    assert.match(html, /批准脚本目录调整/);
    assert.doesNotMatch(html, /批准这份修复修订/);
    assert.match(await view({ ...result, approvedBy: "admin" }), /已批准目录调整/);
});
test("跟踪页可直接申请失败任务的首次建议，试构建和不符合条件的脚本无入口", async () => {
    const trace = await vite.ssrLoadModule("/src/components/BuildTraceDetails.vue");
    const render = (task) => renderToString(h(trace.default, {
        task: { projectId: "p", id: "t", state: "FAILED", ...task },
        selectedAttempt: "", phases: [], logs: [], repairHistory: [],
        active: false, loading: false,
    }));
    for (const task of [{ scriptRepairable: true }, { pipelineRevisionId: "v" }]) {
        const html = await render(task);
        assert.match(html, /为本次失败生成修复建议/);
        assert.doesNotMatch(html, /保存修复草稿并试构建/);
        assert.doesNotMatch(await render({ ...task, replay: true }), /为本次失败生成修复建议/);
        assert.doesNotMatch(await render({ ...task, state: "SUCCEEDED" }), /为本次失败生成修复建议/);
    }
    assert.doesNotMatch(await render({}), /为本次失败生成修复建议/);
});
