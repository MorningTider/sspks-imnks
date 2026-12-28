<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { readPlatformMonitor } from "../api/platformMonitor";
import MonitorSummary from "../components/MonitorSummary.vue";
import RefreshInterval from "../components/RefreshInterval.vue";
import ResourceTrends from "../components/ResourceTrends.vue";
import { formatDateTime, formatUptime } from "../utils/dateTime";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import { capacity, percent } from "../utils/workerResources";

const interval = useRefreshInterval("platform-monitor", 60);
const monitor = ref<Awaited<ReturnType<typeof readPlatformMonitor>>>();
const pending = ref(false);
const error = ref("");
const now = ref(Date.now());
const samples = computed(() =>
    (monitor.value?.samples ?? []).map(({ sampledAt, ...values }) => ({
        at: Date.parse(sampledAt),
        ...values,
    })),
);
const last = computed(() => samples.value.at(-1));
const stale = computed(
    () =>
        !!error.value ||
        (!!last.value &&
            now.value - last.value.at >
                (monitor.value?.intervalSeconds ?? 60) * 2000),
);
const lines = [
    ["cpuPercent", "系统 CPU", percent, "#3168ba"],
    ["memoryUsedBytes", "系统已用内存", capacity, "#087b74"],
    ["diskAvailableBytes", "制品卷可用空间", capacity, "#227494"],
    ["processCpuPercent", "JVM 进程 CPU", percent, "#6751a8"],
    ["heapUsedBytes", "JVM 已用堆内存", capacity, "#087b74"],
    ["threadCount", "JVM 活跃线程", (n: number) => n + " 个", "#3168ba"],
] as const;
const summary = computed(() => {
    const s = last.value;
    if (!s) return [];
    return [
        {
            label: "系统 CPU",
            value: percent(s.cpuPercent),
            detail: s.cpuCores == null ? "核数未知" : s.cpuCores + " 个逻辑核",
        },
        {
            label: "系统已用内存",
            value: capacity(s.memoryUsedBytes),
            detail: "总容量 " + capacity(s.memoryTotalBytes),
        },
        {
            label: "制品卷可用空间",
            value: capacity(s.diskAvailableBytes),
            detail: "总容量 " + capacity(s.diskTotalBytes),
        },
        {
            label: "平台连续运行",
            value: formatUptime(s?.uptimeSeconds),
            detail: "JVM 堆上限 " + capacity(s.heapMaxBytes),
        },
    ];
});
async function refresh() {
    if (pending.value) return;
    pending.value = true;
    try {
        const result = await readPlatformMonitor();
        if (!result) throw new Error("平台未返回监控数据。");
        monitor.value = result;
        error.value = "";
        now.value = Date.now();
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "暂时无法读取平台指标。";
    } finally {
        pending.value = false;
    }
}
let clock: number;
onMounted(() => {
    void refresh();
    clock = window.setInterval(() => (now.value = Date.now()), 10000);
});
onUnmounted(() => window.clearInterval(clock));
usePolling(interval, refresh);
</script>
<template>
    <section class="card" aria-label="平台服务器监控" :aria-busy="pending">
        <div class="section-head">
            <h2>主机与平台进程</h2>
            <div class="row-actions">
                <RefreshInterval v-model="interval" />
                <button
                    type="button"
                    class="secondary"
                    :disabled="pending"
                    @click="refresh"
                >
                    {{ pending ? "读取中…" : "刷新状态" }}
                </button>
            </div>
        </div>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="last" class="hint">
            <strong :class="{ late: stale }"
                >{{ stale ? "历史数据" : "最近采样" }} ·
                {{ formatDateTime(last.at) }}</strong
            >
            <span
                >每
                {{ monitor?.intervalSeconds }}
                秒采样，保留最近一小时。平台重启后重新累计。</span
            >
        </p>
        <p v-else-if="monitor" role="status">等待平台首次采样。</p>
        <template v-if="last">
            <MonitorSummary :items="summary" />
            <p class="hint">
                系统指标以 JVM
                可见的主机或容器额度为准。已用内存包含系统缓存，磁盘统计制品所在卷。
            </p>
            <ResourceTrends :samples="samples" :lines="lines" :stale="stale" />
        </template>
    </section>
</template>
<style scoped>
.hint {
    display: flex;
    gap: 5px 16px;
    flex-wrap: wrap;
    font-size: 13px;
}
.section-head,
.row-actions {
    flex-wrap: wrap;
    row-gap: 10px;
}
.late {
    color: #a0470b;
}
</style>
