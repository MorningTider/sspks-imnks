<script setup lang="ts">
import { computed, ref, watch } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import {
    readWorkflowRun,
    type WorkflowRun,
    type WorkflowRunSummary,
} from "../api/upstreamWorkflow";
import {
    listBuildLogs,
    getBuildProgress,
    listPipelines,
    type PipelineRevision,
    type BuildAttemptLog,
} from "../api/buildTasks";
import { compareSteps, changedLog } from "../utils/traceMetrics";
import { toolchainLabel, versionLockLabel } from "../utils/toolVersions";
import { formatDateTime, formatElapsedTime } from "../utils/dateTime";
const props = defineProps<{
    selected: { project: string; run: WorkflowRunSummary }[];
}>();
const open = defineModel<boolean>({ required: true });
const states: Record<string, string> = {
    SUCCEEDED: "完成",
    FAILED: "失败",
    SKIPPED: "跳过",
    STALE: "已失效",
    WAITING: "等待",
    PENDING: "未执行",
    RUNNING: "执行中",
};
const ordered = computed(() =>
    [...props.selected].sort((a, b) => a.run.createdAt - b.run.createdAt),
);
const runs = ref<WorkflowRun[]>([]);
const busy = ref(false);
const error = ref("");
const rows = computed(() =>
    runs.value.length === 2 ? compareSteps(runs.value[0], runs.value[1]) : [],
);
let request = 0;
const chosen = ref("");
const preview = ref<{ line: number; left: string[]; right: string[] }>();
const recipes = ref<string[]>([]);
function output(log?: BuildAttemptLog) {
    return log?.output || Object.values(log?.phaseOutputs ?? {}).join("\n");
}
function dependencies(revision: PipelineRevision) {
    return revision.stages.map((step) => [
        step.stepKey,
        step.executor,
        step.image,
        step.dependencyArchiveSha256,
        step.dependencyInput,
        step.inputSteps,
    ]);
}
function toolchainChanges(
    previous: PipelineRevision,
    current: PipelineRevision,
) {
    const labels = (revision: PipelineRevision) =>
        new Map(
            revision.stages.map((step, index) => [
                step.stepKey || String(index + 1),
                step.autoToolchain
                    ? toolchainLabel(step.autoToolchain) +
                      " · " +
                      versionLockLabel(step.toolchainLock)
                    : "固定镜像",
            ]),
        );
    const before = labels(previous);
    const after = labels(current);
    const output: string[] = [];
    for (const key of new Set([...before.keys(), ...after.keys()])) {
        const left = before.get(key),
            right = after.get(key);
        if ((!left || left === "固定镜像") && (!right || right === "固定镜像"))
            continue;
        output.push(
            "工具链 " +
                key +
                " · " +
                (left === right
                    ? left + "（未变）"
                    : (left ?? "无") + " → " + (right ?? "无")),
        );
    }
    return output;
}
async function showDiff(id: string) {
    const row = rows.value.find((item) => item.id === id);
    const a = row?.before?.buildId,
        b = row?.after?.buildId;
    if (!a || !b) return;
    const seq = ++request;
    chosen.value = id;
    preview.value = undefined;
    recipes.value = [];
    error.value = "";
    busy.value = true;
    try {
        const [first, last, left, right, pipelines] = await Promise.all([
            getBuildProgress(a),
            getBuildProgress(b),
            listBuildLogs(a),
            listBuildLogs(b),
            listPipelines(ordered.value[0].project),
        ]);
        if (seq !== request) return;
        const one = first?.task.pipelineRevisionId,
            two = last?.task.pipelineRevisionId;
        const previous = pipelines?.find((item) => item.id === one),
            current = pipelines?.find((item) => item.id === two);
        if (one || two)
            recipes.value.push(
                "配方 " +
                    (one?.slice(0, 8) ?? "—") +
                    " → " +
                    (two?.slice(0, 8) ?? "—"),
            );
        if (previous && current) {
            recipes.value.push(...toolchainChanges(previous, current));
            recipes.value.push(
                JSON.stringify(dependencies(previous)) ===
                    JSON.stringify(dependencies(current))
                    ? "执行器、镜像及依赖绑定相同"
                    : "执行器、镜像或依赖绑定有变化",
            );
            if (
                JSON.stringify(previous.stages.map((s) => s.command)) !==
                JSON.stringify(current.stages.map((s) => s.command))
            )
                recipes.value.push("构建命令有变化");
        }
        if (!output(left?.[0]) || !output(right?.[0]))
            error.value = "至少一次构建缺少可比较的日志预览。";
        else preview.value = changedLog(output(left?.[0]), output(right?.[0]));
    } catch {
        if (seq === request) error.value = "无法读取构建日志或配方，请重试。";
    } finally {
        if (seq === request) busy.value = false;
    }
}
watch(open, async (visible) => {
    const seq = ++request;
    runs.value = [];
    preview.value = undefined;
    chosen.value = "";
    recipes.value = [];
    error.value = "";
    if (!visible) return;
    busy.value = true;
    try {
        const [a, b] = await Promise.all(
            ordered.value.map((item) =>
                readWorkflowRun(item.project, item.run.id),
            ),
        );
        if (seq !== request) return;
        if (!a || !b) throw new Error();
        runs.value = [a, b];
    } catch {
        if (seq === request)
            error.value = "无法获取两次运行快照，记录可能已清理。";
    } finally {
        if (seq === request) busy.value = false;
    }
});
</script>
<template>
    <AdminFormDialog v-model="open" title="运行对比" wide>
        <div class="comparison">
            <article v-for="({ run }, i) in ordered" :key="run.id">
                <small
                    >{{ i ? "较新" : "较早" }} ·
                    {{ formatDateTime(run.createdAt) }}</small
                >
                <h3>{{ run.ref }} · {{ run.id.slice(0, 8) }}</h3>
                <code :title="run.commitSha ?? ''"
                    >源码 {{ run.commitSha?.slice(0, 12) ?? "未记录" }}</code
                >
                <span
                    >流水线 {{ run.revision?.slice(0, 8) ?? "—" }} · SPK
                    {{ run.spkVersion || "—" }}</span
                >
                <strong
                    >{{
                        run.outcome?.label || states[run.state] || run.state
                    }}
                    · {{ formatElapsedTime(run.timing?.executionMs) }}</strong
                >
            </article>
        </div>
        <div class="diff-rows">
            <div
                v-for="row in rows"
                :key="row.id"
                :class="{ chosen: chosen === row.id }"
            >
                <strong>{{ row.name }}</strong>
                <span
                    >{{ states[row.before?.state ?? ""] ?? "—" }} →
                    {{ states[row.after?.state ?? ""] ?? "—" }}</span
                >
                <span :class="{ changed: row.fields.length }">{{
                    row.fields.join("、") || "节点配置相同"
                }}</span>
                <button
                    v-if="row.before?.buildId && row.after?.buildId"
                    class="secondary"
                    :disabled="busy"
                    @click="showDiff(row.id)"
                >
                    配方与日志
                </button>
            </div>
        </div>
        <p v-if="busy" role="status">正在读取…</p>
        <p v-if="recipes.length">{{ recipes.join(" · ") }}</p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <template v-if="preview">
            <template v-if="preview.left.length || preview.right.length">
                <p>
                    最近一次尝试的日志预览从第
                    {{ preview.line }} 行出现差异，以下每侧最多显示 12 行。
                </p>
                <div class="comparison">
                    <pre>{{ preview.left.join("\n") || "无新增内容" }}</pre>
                    <pre>{{ preview.right.join("\n") || "无新增内容" }}</pre>
                </div>
            </template>
            <p v-else>两次构建的日志预览相同。</p>
        </template>
    </AdminFormDialog>
</template>
<style scoped>
.comparison {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
}
article {
    display: grid;
    gap: 6px;
    padding: 15px;
    background: #f1f6f9;
    border-radius: 8px;
    overflow-wrap: anywhere;
}
article + article {
    background: #ecf8f5;
}
article h3 {
    margin: 0;
}
.diff-rows > div {
    display: grid;
    align-items: center;
    grid-template-columns: 1.3fr 1fr 1.5fr 100px;
    gap: 10px;
    padding: 10px;
    border-bottom: 1px solid #d9e6ea;
    font-size: 0.88rem;
    overflow-wrap: anywhere;
}
.diff-rows .changed {
    color: #a1550e;
}
.diff-rows .chosen {
    background: #ecf8f5;
}
.comparison pre {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    max-height: 260px;
    overflow: auto;
    margin: 0;
    background: #35232d;
    color: #ffd1c9;
    padding: 12px;
    border-radius: 6px;
}
.comparison pre + pre {
    background: #102e33;
    color: #acedd4;
}
@media (max-width: 650px) {
    .comparison,
    .diff-rows > div {
        grid-template-columns: 1fr;
    }
}
</style>
