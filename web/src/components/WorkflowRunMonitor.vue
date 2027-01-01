<script setup lang="ts">
import WorkflowTimeline from "./WorkflowTimeline.vue";
import WorkflowRunFlow from "./WorkflowRunFlow.vue";
import WorkflowRunBadge from "./WorkflowRunBadge.vue";
import WorkflowConclusion from "./WorkflowConclusion.vue";
import WorkflowEvents from "./WorkflowEvents.vue";
import { computed, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import { elapsedBetween, formatElapsedTime } from "../utils/dateTime";
import type { WorkflowRun } from "../api/upstreamWorkflow";
import { rejectedNode, verificationSummaries } from "../utils/workflowTrace";

const props = defineProps<{
    run: WorkflowRun;
    verificationRecipes: ReadonlySet<string>;
    status: (index: number) => string;
    active: string;
    title: (nodeId: string) => string;
    labels: Record<WorkflowRun["state"], string>;
    graph: boolean;
    follow: boolean;
}>();
const emit = defineEmits<{
    select: [nodeId: string];
    view: [graph: boolean];
    follow: [];
}>();
const events = ref<HTMLDetailsElement>();
const viewedEvents = ref(false);
function openEvents() {
    viewedEvents.value = true;
}
const wallTime = computed(() =>
    elapsedBetween(props.run.timing?.startedAt, props.run.timing?.completedAt),
);
const outcome = computed(() => {
    const result = props.run.outcome;
    if (!result) return;
    return { ...result, node: props.title(result.node) };
});
const rejected = computed(() =>
    props.run.nodes.some((node) => rejectedNode(props.run, node)),
);
const verification = computed(() =>
    verificationSummaries(props.run, props.verificationRecipes),
);
const counts = computed(() => {
    const count = (state: string) =>
        props.run.nodes.filter((n) => n.state === state).length;
    return {
        done: count("SUCCEEDED"),
        failed: count("FAILED"),
        waiting: count("WAITING"),
        skipped: count("SKIPPED"),
        events: props.run.nodes.reduce((n, node) => n + node.log.length, 0),
    };
});
function locate(id: string) {
    if (events.value) events.value.open = false;
    emit("select", id);
}
</script>

<template>
    <section class="run-monitor" aria-label="本次运行概览">
        <div class="summary">
            <div class="result">
                <WorkflowRunBadge
                    :run="run"
                    :label="labels[run.state]"
                    :rejected="rejected"
                />
                <WorkflowConclusion v-if="outcome" :outcome="outcome" />
                <span v-else-if="run.message">{{ run.message }}</span>
            </div>
            <div class="actions">
                <button
                    v-if="['RUNNING', 'WAITING', 'QUEUED'].includes(run.state)"
                    type="button"
                    class="secondary follow"
                    :aria-pressed="follow"
                    @click="emit('follow')"
                >
                    {{ follow ? "正在跟随节点" : "跟随当前节点" }}
                </button>
                <div role="group" aria-label="跟踪视图">
                    <button
                        type="button"
                        :aria-pressed="!graph"
                        @click="emit('view', false)"
                    >
                        跟踪概览
                    </button>
                    <button
                        type="button"
                        :aria-pressed="graph"
                        @click="emit('view', true)"
                    >
                        完整流程图
                    </button>
                </div>
            </div>
        </div>
        <div class="stats">
            <strong
                >{{ run.entryName || "默认入口" }} ·
                {{ run.ref || "—" }}</strong
            >
            <code :title="run.id">#{{ run.id.slice(0, 8) }}</code>
            <span>完成 {{ counts.done }} / {{ run.nodes.length }}</span
            ><b v-if="counts.failed" class="failed">失败 {{ counts.failed }}</b
            ><span v-if="counts.waiting">等待 {{ counts.waiting }}</span
            ><span v-if="counts.skipped">跳过 {{ counts.skipped }}</span>
            <span
                >累计执行 {{ formatElapsedTime(run.timing?.executionMs) }}</span
            >
            <span>北京时间 · UTC+8</span>
            <details>
                <summary>时间明细</summary>
                <div class="stats times">
                    <span
                        >入队 <PlatformDateTime :value="run.createdAt"
                    /></span>
                    <span
                        >开始 <PlatformDateTime :value="run.timing?.startedAt"
                    /></span>
                    <span
                        >完成
                        <PlatformDateTime :value="run.timing?.completedAt"
                    /></span>
                    <span
                        >排队 {{ formatElapsedTime(run.timing?.queueMs) }}</span
                    >
                    <span
                        >等待审批
                        {{ formatElapsedTime(run.timing?.approvalMs) }}</span
                    >
                    <span v-if="wallTime != null"
                        >首尾跨度 {{ formatElapsedTime(wallTime) }}</span
                    >
                    <code>运行 ID {{ run.id }}</code>
                </div>
            </details>
            <WorkflowTimeline
                :run="run"
                :active="active"
                :status="status"
                :title="title"
                @select="locate"
            />
            <details ref="events" @toggle="openEvents">
                <summary>运行事件 · {{ counts.events }} 条</summary>
                <WorkflowEvents
                    v-if="viewedEvents"
                    :nodes="run.nodes"
                    :title="title"
                    @select="locate"
                />
            </details>
        </div>
        <section
            v-if="verification.length"
            class="verification"
            aria-label="应用验收范围"
        >
            <strong>应用验收范围</strong>
            <div v-for="item in verification" :key="item.id">
                <button
                    type="button"
                    class="secondary"
                    @click="locate(item.id)"
                >
                    {{ title(item.id) }}
                </button>
                <span>{{ item.message }}</span>
            </div>
        </section>
        <WorkflowRunFlow
            v-if="!graph"
            :run="run"
            :active="active"
            :title="title"
            :status="status"
            @select="locate"
        />
    </section>
</template>
<style scoped>
.run-monitor {
    padding: 12px 16px;
    margin: 0 0 12px;
    background: white;
    border: 1px solid #d4e3e7;
    border-radius: 10px;
}
.summary,
.result,
.stats,
.actions {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px 14px;
    overflow-wrap: anywhere;
}
.summary {
    justify-content: space-between;
}
.result {
    flex: 1 1 20rem;
}
.result :deep(.conclusion) {
    flex: 1;
    min-width: 10rem;
}
.result :deep(small) {
    max-width: none;
    color: #73424a;
}
.actions [role="group"] {
    display: flex;
    background: #edf3f5;
    border-radius: 7px;
    padding: 3px;
}
.actions button {
    padding: 6px 12px;
    background: transparent;
    color: #405868;
    font-weight: 600;
    border-radius: 5px;
    min-height: 30px;
}
.actions button[aria-pressed="true"] {
    color: white;
    background: #086d65;
}
.stats {
    color: #506879;
    margin-top: 8px;
    font-size: 0.82rem;
}
.stats strong {
    color: #193c4b;
}
.verification {
    margin-top: 12px;
    padding-top: 10px;
    border-top: 1px solid #d4e3e7;
    font-size: 0.88rem;
    color: #193c4b;
    overflow-wrap: anywhere;
}
.verification div {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px 12px;
    margin-top: 6px;
}
.verification button {
    padding: 4px 8px;
    max-width: 100%;
    white-space: normal;
    min-height: 30px;
}
.verification span {
    flex: 1 1 20rem;
}
.failed {
    color: #a32435;
}
summary {
    cursor: pointer;
    color: #06675d;
    font-weight: 600;
}
details[open] {
    flex-basis: 100%;
    min-width: 0;
}
.times {
    padding: 10px;
    background: #f5f8fa;
}
</style>
