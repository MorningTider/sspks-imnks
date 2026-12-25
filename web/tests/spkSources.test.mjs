import assert from "node:assert/strict";
import { after, test } from "node:test";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
import { h } from "vue";
import { renderToString } from "vue/server-renderer";

const server = await createServer({
    root: fileURLToPath(new URL("../", import.meta.url)),
    server: { middlewareMode: true, hmr: false, watch: null, ws: false },
    optimizeDeps: { noDiscovery: true },
});
after(() => server.close());

const { sourceLabel } = await server.ssrLoadModule("/src/api/spkSources.ts");
const { default: History } = await server.ssrLoadModule(
    "/src/components/SpkOriginHistory.vue",
);

function history(data) {
    return renderToString(
        h(
            {
                ...History,
                setup(props, context) {
                    const state = History.setup(props, context);
                    state.data.value = data;
                    return state;
                },
            },
            { artifactId: "artifact" },
        ),
    );
}

const task = { manualUpload: false, taskId: "task-12", commitSha: "c0ffee" };
const manual = { ...task, manualUpload: true };

test("版本列表优先展示首次来源，缺少凭据时区分手动上传、成功任务和无记录", () => {
    assert.equal(sourceLabel("BUILD", manual), "平台构建");
    assert.equal(sourceLabel("MANUAL", task), "手动上传");
    assert.equal(sourceLabel("UNKNOWN", manual), "历史手动上传记录");
    assert.equal(sourceLabel("UNKNOWN", task), "历史构建关联");
    assert.equal(sourceLabel("UNKNOWN"), "未记录来源");
    assert.equal(sourceLabel(), "未记录来源");
});

test("历史任务显示提交和缺失凭据提示，手动上传记录与任务可以同时追溯", async () => {
    for (const evidence of [task, manual]) {
        const html = await history({
            known: false,
            events: [],
            legacyEvidence: evidence,
        });
        assert.match(
            html,
            evidence.manualUpload ? /历史手动上传记录/ : /历史构建关联/,
        );
        assert.match(html, /成功构建任务 task-12/);
        assert.match(html, /提交 c0ffee/);
        assert.match(html, /缺少首次入库凭据/);
        assert.doesNotMatch(html, /平台构建|未记录来源/);
    }
});

test("无记录不推测来源，已有首次记录不显示历史推断", async () => {
    const missing = await history({ known: false, events: [] });
    assert.match(missing, /未记录来源/);
    assert.doesNotMatch(missing, /历史构建|手动上传|缺少首次入库凭据/);
    const known = await history({
        known: true,
        events: [
            { initial: true, kind: "BUILD", trigger: "CRON", recordedAt: 1 },
        ],
        legacyEvidence: manual,
    });
    assert.match(known, /首次入库 · 平台构建 · 定时/);
    assert.doesNotMatch(known, /历史手动上传记录|task-12|未记录来源/);
});
