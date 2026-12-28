<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { WorkerPool, WorkerStatus } from "../api/buildEnvironment";
import {
    capacity,
    cpu,
    isStale,
    outdatedCheck,
    percent,
} from "../utils/workerResources";
import { formatDateTime } from "../utils/dateTime";
import ResourceTrends from "./ResourceTrends.vue";
import MonitorSummary from "./MonitorSummary.vue";

const props = defineProps<{
    workers: WorkerStatus[];
    pools: WorkerPool[];
    now: number;
}>();
const choice = ref("");
// 实例排序变化或被回收时保留原选择，防止图表悄然换成另一个进程。
watch(
    () => props.workers,
    (workers) => {
        if (!choice.value)
            choice.value =
                (workers.find((w) => !isStale(w, props.now)) ?? workers[0])
                    ?.name ?? "";
    },
    { immediate: true },
);
const worker = computed(() =>
    props.workers.find((w) => w.name === choice.value),
);
const latest = computed(() => worker.value?.processTrend?.at(-1));
const stale = computed(
    () =>
        !worker.value ||
        isStale(worker.value, props.now) ||
        !latest.value ||
        props.now - latest.value.at > 90000,
);
const pool = computed(() =>
    props.pools.find(
        (p) =>
            p.members.some((m) => m.name === worker.value?.name) ||
            p.enabled.includes(worker.value?.name ?? ""),
    ),
);
const pid = computed(
    () => pool.value?.members.find((m) => m.name === worker.value?.name)?.pid,
);
const lines = [
    ["cpuPercent", "进程 CPU", percent, "#3168ba"],
    ["rssBytes", "常驻内存 RSS", capacity, "#087b74"],
] as const;
const summary = computed(() => {
    const w = worker.value;
    if (!w) return [];
    const task = w.check?.resources;
    const delayed = outdatedCheck(w, props.now);
    return [
        {
            label: "最近通信",
            value: isStale(w, props.now) ? "离线" : w.activity || "已连接",
            detail: formatDateTime(w.lastSeen),
        },
        {
            label: "运行位置",
            value: pool.value?.pool ?? "独立节点",
            detail:
                (pid.value ? "PID " + pid.value + " · " : "") +
                w.targetPlatform,
        },
        {
            label: stale.value ? "上次进程 CPU" : "进程 CPU",
            value: percent(latest.value?.cpuPercent),
            detail: "常驻内存 " + capacity(latest.value?.rssBytes),
        },
        {
            label: delayed ? "上次任务容器" : "任务容器",
            value: w.taskId ? cpu(task?.taskCpuMillis) : "—",
            detail: w.taskId
                ? "内存 " + capacity(task?.taskMemoryBytes)
                : "无关联构建",
        },
    ];
});
function selectWorker(event: Event) {
    choice.value = (event.target as HTMLSelectElement).value;
}
</script>
<template>
    <section aria-label="单个 Worker 监控">
        <label class="which"
            >执行实例
            <select
                :value="worker?.name ?? ''"
                @change="selectWorker"
                :disabled="!workers.length"
            >
                <option v-if="!worker" value="" disabled>
                    {{ workers.length ? "请重新选择实例" : "暂无实例" }}
                </option>
                <option
                    v-for="item in workers"
                    :key="item.name"
                    :value="item.name"
                >
                    {{ item.name }} ·
                    {{
                        isStale(item, now)
                            ? "离线"
                            : item.taskId
                              ? "执行中"
                              : "在线"
                    }}
                </option>
            </select>
        </label>
        <p v-if="!worker" class="hint">
            {{
                choice
                    ? "所选实例已不在上报列表中，请选择其他实例。"
                    : "等待 Worker 首次上报。"
            }}
        </p>
        <template v-else>
            <MonitorSummary :items="summary" />
            <p v-if="worker.taskId" class="hint">
                任务 {{ worker.taskId.slice(0, 8) }} · 容器采样
                {{ formatDateTime(worker.checkedAt) }}
            </p>
            <p class="hint">
                进程 CPU 按单个逻辑核计，可能超过 100%。曲线只统计 Worker
                主进程，构建子进程和容器另计。每分钟保留最后一次采样，最多 60
                个点。
            </p>
            <p v-if="!latest" class="hint">
                尚未收到进程采样。请确认 Worker 已升级，旧版心跳仅提供节点状态。
            </p>
            <template v-else>
                <p v-if="stale" class="late">采样已过期，以下为历史记录。</p>
                <ResourceTrends
                    :key="worker.name"
                    :samples="worker.processTrend ?? []"
                    :lines="lines"
                    :stale="stale"
                />
            </template>
        </template>
    </section>
</template>
<style scoped>
.which {
    display: flex;
    align-items: center;
    gap: 12px;
    flex-wrap: wrap;
    font-size: 14px;
}
.which select {
    width: min(100%, 360px);
    min-width: 0;
}
.hint {
    font-size: 13px;
}
.late {
    color: #a0470b;
}
</style>
