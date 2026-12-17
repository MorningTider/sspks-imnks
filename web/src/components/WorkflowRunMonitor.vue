<script setup lang="ts">
import WorkflowConclusion from "../components/WorkflowConclusion.vue";
import { computed, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    elapsedBetween,
    formatElapsedTime,
    splitTimedLog,
} from "../utils/dateTime";
import type { WorkflowRun } from "../api/upstreamWorkflow";

const props = defineProps<{
    run: WorkflowRun;
    title: (nodeId: string) => string;
}>();
const emit = defineEmits<{ select: [nodeId: string] }>();
const keyword = ref("");
const nodeFilter = ref("");
const sort = ref("newest");
const wallTime = computed(() =>
    elapsedBetween(props.run.timing?.startedAt, props.run.timing?.completedAt),
);
const states = {
    QUEUED: "排队中",
    RUNNING: "运行中",
    WAITING: "等待中",
    FAILED: "失败",
    CANCELLING: "取消中",
    CANCELLED: "已取消",
    SUCCEEDED: "完成",
};
const logs = computed(() =>
    props.run.nodes
        .flatMap((node) =>
            node.log.map((line, index) => ({
                ...splitTimedLog(line),
                node: node.id,
                key: node.id + "/" + index,
            })),
        )
        .sort(
            (left, right) =>
                (Date.parse(right.at ?? "") || 0) -
                (Date.parse(left.at ?? "") || 0),
        ),
);
const filtered = computed(() => {
    const matching = logs.value.filter(
        (line) =>
            (!nodeFilter.value || line.node === nodeFilter.value) &&
            (line.message + " " + props.title(line.node))
                .toLowerCase()
                .includes(keyword.value.toLowerCase()),
    );
    return sort.value === "oldest" ? matching.reverse() : matching;
});
const counts = computed(() => {
    const count = (state: string) =>
        props.run.nodes.filter((node) => node.state === state).length;
    return {
        completed: count("SUCCEEDED"),
        failed: count("FAILED"),
        waiting: count("WAITING"),
        skipped: count("SKIPPED"),
    };
});
</script>

<template>
    <section class="run-monitor" aria-label="本次运行概览">
        <div class="run-summary">
            <span
                >本次运行 <strong>{{ states[run.state] }}</strong></span
            >
            <WorkflowConclusion :outcome="run.outcome" />
            <span>入队 <PlatformDateTime :value="run.createdAt" /></span>
            <span
                >开始 <PlatformDateTime :value="run.timing?.startedAt"
            /></span>
            <span
                >完成 <PlatformDateTime :value="run.timing?.completedAt"
            /></span>
            <span>排队 {{ formatElapsedTime(run.timing?.queueMs) }}</span>
            <span title="各次执行时间累计，含重试，扣除等待审批">
                累计执行 {{ formatElapsedTime(run.timing?.executionMs) }}
            </span>
            <span
                v-if="wallTime != null"
                title="首次开始至最终完成的时间，包含中间间隔"
            >
                首尾跨度 {{ formatElapsedTime(wallTime) }}
            </span>
            <span
                >等待审批 {{ formatElapsedTime(run.timing?.approvalMs) }}</span
            >
            <span
                >{{ run.entryName || "默认入口" }} · {{ run.ref || "—" }}</span
            >
            <span
                >完成 {{ counts.completed }} · 失败 {{ counts.failed }} · 等待
                {{ counts.waiting }} · 跳过 {{ counts.skipped }}</span
            >
            <span
                >运行 ID
                <code :title="run.id">{{ run.id.slice(0, 8) }}</code></span
            >
        </div>
        <details>
            <summary>运行事件 · {{ logs.length }} 条</summary>
            <div class="run-filter">
                <label
                    >节点
                    <select v-model="nodeFilter">
                        <option value="">全部节点</option>
                        <option
                            v-for="node in run.nodes"
                            :key="node.id"
                            :value="node.id"
                        >
                            {{ title(node.id) }}
                        </option>
                    </select>
                </label>
                <label
                    >搜索日志 <input v-model.trim="keyword" type="search"
                /></label>
                <label
                    >时间顺序
                    <select v-model="sort">
                        <option value="newest">最新在前</option>
                        <option value="oldest">最早在前</option>
                    </select>
                </label>
            </div>
            <p class="event-hint">
                点击事件的节点名称可查看节点详情和构建日志。
            </p>
            <p v-if="!filtered.length">暂无匹配的节点日志。</p>
            <ul v-else class="run-timeline">
                <li v-for="line in filtered" :key="line.key">
                    <PlatformDateTime v-if="line.at" :value="line.at" />
                    <button
                        type="button"
                        class="secondary"
                        @click="emit('select', line.node)"
                    >
                        {{ title(line.node) }}
                    </button>
                    <span>{{ line.message }}</span>
                </li>
            </ul>
        </details>
    </section>
</template>
<style scoped>
.run-monitor {
    display: grid;
    gap: 8px;
    padding: 12px;
    margin: 0 0 12px;
    background: #f3f8f8;
    border: 1px solid #d4e3e7;
    border-radius: 8px;
}
.run-summary,
.run-filter {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px 20px;
}
.run-filter {
    margin: 8px 0;
}
.run-timeline {
    margin: 8px 0 0;
    padding-left: 18px;
    max-height: 16rem;
    overflow: auto;
}
.run-timeline li {
    margin: 6px 0;
    overflow-wrap: anywhere;
}
.event-hint {
    color: #526675;
    margin: 6px 0;
    font-size: 0.875rem;
}
.run-timeline button {
    margin-inline: 8px;
    padding: 3px 6px;
}
.run-monitor summary {
    cursor: pointer;
}
</style>
