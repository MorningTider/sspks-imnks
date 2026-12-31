<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { readPlatformMonitor } from "../api/platformMonitor";
import type { NetworkCheck } from "../api/automation";
import DeliveryHealthPanel from "../components/DeliveryHealthPanel.vue";
import MonitorSummary from "../components/MonitorSummary.vue";
import RefreshInterval from "../components/RefreshInterval.vue";
import ResourceTrends from "../components/ResourceTrends.vue";
import { formatDateTime, formatUptime } from "../utils/dateTime";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import { capacity, percent, pressure } from "../utils/workerResources";
import type { MetricLine } from "../utils/workerMetrics";

const interval = useRefreshInterval("platform-monitor", 60);
const monitor = ref<Awaited<ReturnType<typeof readPlatformMonitor>>>();
const pending = ref(false);
const error = ref("");
const now = ref(Date.now());
const proxyNames = {
    git: "Git 源码",
    github: "GitHub API",
    toolchain: "工具版本目录",
    dependency: "编译依赖",
    external: "外部套件源",
    docker: "Docker 镜像",
};
function proxyFailed(check: NetworkCheck) {
    return check.status == null || check.status < 200 || check.status >= 400;
}
const proxyChecks = computed(() =>
    [...(monitor.value?.proxyChecks ?? [])].sort(
        (a, b) => Number(proxyFailed(b)) - Number(proxyFailed(a)),
    ),
);
const proxyFailures = computed(
    () => proxyChecks.value.filter(proxyFailed).length,
);
const memoryPage = ref(false);
const source = computed(() => monitor.value?.samples.at(-1)?.memory?.source);
const pressureLabel = (value: number) =>
    ["正常", "警告", "严重"][value] ?? "未采样";
const samples = computed(() =>
    (monitor.value?.samples ?? []).map(({ sampledAt, memory, ...values }) => {
        const available = memory?.availableBytes ?? null;
        const total = values.memoryTotalBytes;
        const reserve = memory?.workerReserveBytes ?? null;
        const level = memory?.pressureLevel;
        return {
            at: Date.parse(sampledAt),
            ...values,
            availableBytes: available,
            estimatedUsedPercent:
                total == null || available == null
                    ? null
                    : (pressure(total - available, total) ?? null),
            fileCacheBytes: memory?.fileCacheBytes ?? null,
            compressedBytes: memory?.compressedBytes ?? null,
            pressureCount: level == null ? null : [1, 2, 4].indexOf(level),
            stallPercent: memory?.stallPercent ?? null,
            swapUsedBytes: memory?.swapUsedBytes ?? null,
            swapTotalBytes: memory?.swapTotalBytes ?? null,
            workerReserveBytes: reserve,
            afterReserveBytes:
                available == null || reserve == null
                    ? null
                    : Math.max(0, available - reserve),
        };
    }),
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
    ["availableBytes", "估算可用内存", capacity, "#087b74"],
    ["diskAvailableBytes", "制品卷可用空间", capacity, "#227494"],
    ["processCpuPercent", "JVM 进程 CPU", percent, "#6751a8"],
    ["heapUsedBytes", "JVM 已用堆内存", capacity, "#087b74"],
    ["threadCount", "JVM 活跃线程", (n: number) => n + " 个", "#3168ba"],
] as const;
const memoryLines = computed<MetricLine[]>(() => {
    const result: MetricLine[] = [
        ["availableBytes", "估算可用内存", capacity, "#087b74"],
        ["estimatedUsedPercent", "估算内存使用率", percent, "#3168ba"],
        ["memoryUsedBytes", "已用内存（含缓存）", capacity, "#227494"],
    ];
    if (source.value === "CGROUP") return result;
    result.push(["swapUsedBytes", "已用交换区", capacity, "#6751a8"]);
    if (source.value === "MACOS") {
        result.push(
            ["compressedBytes", "压缩器占用", capacity, "#3168ba"],
            ["pressureCount", "内存压力", pressureLabel, "#a0470b"],
        );
    }
    if (source.value === "LINUX")
        result.push(["stallPercent", "内存阻塞时间占比", percent, "#a0470b"]);
    result.push([
        "fileCacheBytes",
        source.value === "MACOS" ? "文件映射页" : "文件缓存",
        capacity,
        "#227494",
    ]);
    if (samples.value.some((s) => s.workerReserveBytes != null))
        result.push([
            "afterReserveBytes",
            "同机扣除预留后",
            capacity,
            "#087b74",
        ]);
    return result;
});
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
            label:
                source.value === "CGROUP" ? "容器估算可用内存" : "估算可用内存",
            value:
                s.availableBytes == null
                    ? "未采样"
                    : capacity(s.availableBytes),
            detail:
                "总容量 " +
                capacity(s.memoryTotalBytes) +
                " · 估算使用率 " +
                percent(s.estimatedUsedPercent),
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
        {
            label: "已用内存（含缓存）",
            value: capacity(s.memoryUsedBytes),
            detail:
                source.value === "CGROUP"
                    ? "按容器额度计算"
                    : (source.value === "MACOS" ? "文件映射页 " : "文件缓存 ") +
                      capacity(s.fileCacheBytes),
        },
        ...(source.value === "CGROUP"
            ? []
            : [
                  source.value === "LINUX"
                      ? {
                            label: "内存阻塞时间占比",
                            value:
                                s.stallPercent == null
                                    ? "未采样"
                                    : percent(s.stallPercent),
                            detail: "PSI · 最近 10 秒",
                        }
                      : {
                            label: "内存压力",
                            value:
                                s.pressureCount == null
                                    ? "未采样"
                                    : pressureLabel(s.pressureCount),
                            detail: "压缩器占用 " + capacity(s.compressedBytes),
                        },
                  {
                      label: "已用交换区",
                      value:
                          s.swapUsedBytes == null
                              ? "未采样"
                              : capacity(s.swapUsedBytes),
                      detail: "总容量 " + capacity(s.swapTotalBytes),
                  },
                  {
                      label: "同机扣除预留后",
                      value:
                          s.afterReserveBytes == null
                              ? "未估算"
                              : capacity(s.afterReserveBytes),
                      detail:
                          s.workerReserveBytes == null
                              ? "未启用资源调度或策略不可用"
                              : "主机预留 " + capacity(s.workerReserveBytes),
                  },
              ]),
    ];
});
const delivery = ref<InstanceType<typeof DeliveryHealthPanel>>();
async function refresh() {
    void delivery.value?.refresh();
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
    <DeliveryHealthPanel ref="delivery" />
    <details v-if="proxyChecks.length" class="card" :open="proxyFailures > 0">
        <summary>
            <strong>平台代理巡检</strong> · {{ proxyChecks.length }} 个目标
            <span v-if="proxyFailures" class="late" role="status">
                · {{ proxyFailures }} 个需检查</span
            >
        </summary>
        <p class="muted">
            仅检测已授权的代理出口。请在「网络与下载」核对失败的出口，Worker
            下载结果见「依赖源」。
        </p>
        <div
            class="proxy-check"
            v-for="item in proxyChecks"
            :key="[item.kind, item.selection, item.target].join('/')"
        >
            <span
                >{{ proxyNames[item.kind] }} ·
                {{ item.selection || "部署代理" }}</span
            >
            <code>{{ item.target }}</code>
            <strong :class="{ late: proxyFailed(item) }"
                >{{ item.result
                }}{{ item.status ? " · HTTP " + item.status : "" }}</strong
            >
            <span class="muted"
                >{{ formatDateTime(item.at) }} ·
                {{ item.elapsedMillis }} ms</span
            >
        </div>
    </details>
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
                <span v-if="source === 'MACOS'"
                    >可用内存按 macOS
                    空闲页、非活跃页和推测页估算。已用内存包含可回收缓存，判断是否紧张请结合内存压力和交换区趋势。</span
                >
                <span v-else-if="source === 'LINUX'"
                    >可用内存取自 Linux MemAvailable。阻塞时间占比表示最近 10
                    秒内至少有一个任务因内存不足而等待的时间比例。</span
                >
                <span v-else-if="source === 'CGROUP'"
                    >可用内存取容器剩余额度和主机可用内存中的较小值。宿主机的缓存、交换区和
                    Worker 额度单独统计。</span
                >
                <span v-else
                    >系统指标以 JVM 可见范围为准。估算缺失时保留原始读数。</span
                >
                <span v-if="last.workerReserveBytes != null"
                    >同机余量仅按平台主机估算。实际扩容还会检查各 Worker
                    主机、Docker 和构建配额。</span
                >
            </p>
            <div class="row-actions" role="group" aria-label="监控指标">
                <button
                    type="button"
                    :class="{ secondary: memoryPage }"
                    :aria-pressed="!memoryPage"
                    @click="memoryPage = false"
                >
                    主机与 JVM
                </button>
                <button
                    type="button"
                    :class="{ secondary: !memoryPage }"
                    :aria-pressed="memoryPage"
                    @click="memoryPage = true"
                >
                    内存与交换区
                </button>
            </div>
            <ResourceTrends
                :samples="samples"
                :lines="memoryPage ? memoryLines : lines"
                :stale="stale"
            />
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
.proxy-check {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 200px), 1fr));
    gap: 8px 16px;
    padding: 10px 0;
    overflow-wrap: anywhere;
    border-top: 1px solid var(--line);
}
</style>
