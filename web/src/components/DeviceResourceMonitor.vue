<script setup lang="ts">
import { computed, ref } from "vue";
import type { Device } from "../api/devices";
import { capacity, percent } from "../utils/workerResources";
import { followsAgent } from "../utils/deviceInventory";
import { formatDateTime, formatUptime } from "../utils/dateTime";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import ResourceTrends from "./ResourceTrends.vue";
import MonitorSummary from "./MonitorSummary.vue";

const props = defineProps<{
    device: Device;
    stale: boolean;
    pending: boolean;
    failed: boolean;
}>();
const emit = defineEmits<{ refresh: [id: string] }>();
const expanded = ref(false);
const interval = useRefreshInterval("nas-agent");
const last = computed(() => props.device.snapshot?.resources);
const source = computed(() =>
    props.device.snapshot?.source === "AGENT" ? "Agent" : "SSH",
);
const lines = [
    ["cpuPercent", "CPU 使用率", percent, "#3168ba"],
    ["memoryAvailableBytes", "可用内存", capacity, "#087b74"],
    ["load1", "1 分钟平均负载", (n: number) => n.toFixed(2), "#6751a8"],
    ["freeBytes", "卷可用空间", capacity, "#227494"],
] as const;
const summary = computed(() => {
    const s = last.value;
    const packages = props.device.snapshot?.packages ?? [];
    const running = packages.filter((item) => item.status === "RUNNING").length;
    return [
        {
            label: "CPU 使用率",
            value: percent(s?.cpuPercent),
            detail: "1 分钟平均负载 " + (s?.load1?.toFixed(2) ?? "未上报"),
        },
        {
            label: "可用内存",
            value: capacity(s?.memoryAvailableBytes),
            detail: "物理内存 " + capacity(s?.memoryTotalBytes),
        },
        {
            label: "卷可用空间",
            value: capacity(props.device.snapshot?.freeBytes),
            detail: "所有可用卷的最小值",
        },
        {
            label: "系统运行时间",
            value: formatUptime(s?.uptimeSeconds),
            detail: "运行中套件 " + running + " / " + packages.length,
        },
    ];
});
const samples = computed(() => {
    const { resourceTrend, snapshot, lastSyncAt } = props.device;
    if (!snapshot || !lastSyncAt) return [];
    const points = resourceTrend?.length
        ? resourceTrend
        : [
              {
                  sampledAt: lastSyncAt,
                  freeBytes: snapshot.freeBytes,
                  resources: snapshot.resources,
              },
          ];
    return points.map((p) => ({
        at: p.sampledAt,
        freeBytes: p.freeBytes,
        cpuPercent: p.resources?.cpuPercent ?? null,
        memoryAvailableBytes: p.resources?.memoryAvailableBytes ?? null,
        load1: p.resources?.load1 ?? null,
    }));
});
function refresh() {
    if (!props.pending) emit("refresh", props.device.id);
}
function toggle(event: Event) {
    expanded.value = (event.currentTarget as HTMLDetailsElement).open;
    if (expanded.value) refresh();
}
// Agent 面板已经在收到新采样时读取设备详情，SSH 只查工作台保存的结果。
usePolling(
    computed(() =>
        expanded.value && props.device.enabled && !followsAgent(props.device)
            ? interval.value
            : 0,
    ),
    refresh,
);
</script>
<template>
    <details class="device-monitor" @toggle="toggle">
        <summary>
            服务器监控
            <span v-if="device.snapshot">
                {{ source }} · {{ formatDateTime(device.lastSyncAt) }}
                <strong v-if="stale || failed" class="late">历史数据</strong>
            </span>
        </summary>
        <template v-if="expanded">
            <div class="monitor-head">
                <span
                    >沿用上方的自动刷新间隔。仅查看平台已采用的清单，不发起 SSH
                    连接。</span
                >
                <button
                    type="button"
                    class="secondary"
                    :disabled="pending"
                    @click="refresh"
                >
                    {{ pending ? "读取中…" : "刷新监控" }}
                </button>
            </div>
            <p v-if="!device.snapshot" class="hint">还没有成功同步的清单。</p>
            <template v-else>
                <MonitorSummary :items="summary" />
                <p v-if="!last" class="hint">
                    当前清单没有系统指标。SSH
                    在下次采集时使用新脚本。通过平台配置的 Agent
                    在线后，可在上方「NAS Agent」中检查版本，一键升级采集脚本
                    inventory.sh。未上报的指标不会按零显示。
                </p>
                <p v-else class="hint">
                    保留当前来源最近 60
                    份采样。负载表示等待或正在执行的任务数量，与 CPU
                    百分比单位不同。
                </p>
                <ResourceTrends
                    :key="source"
                    :lines="lines"
                    :samples="samples"
                    :stale="stale || failed"
                />
            </template>
        </template>
    </details>
</template>
<style scoped>
.device-monitor {
    border: 1px solid var(--admin-border);
    border-radius: 10px;
    padding: 14px 16px;
    min-width: 0;
}
.device-monitor summary {
    font-weight: 650;
    color: var(--admin-ink);
    cursor: pointer;
}
.device-monitor summary span {
    display: inline-block;
    margin-left: 8px;
    font-size: 12px;
    font-weight: 500;
    color: #506974;
}
.monitor-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px 16px;
    flex-wrap: wrap;
    font-size: 13px;
    color: #506974;
    margin-top: 12px;
}
.late {
    color: #a0470b;
    margin-left: 6px;
}
</style>
