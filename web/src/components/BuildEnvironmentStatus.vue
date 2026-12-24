<script setup lang="ts">
import { request } from "../api/request";
import PlatformDateTime from "./PlatformDateTime.vue";
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import {
    listWorkers,
    type WorkerStatus,
    getBuildEnvironment,
    type BuildEnvironment,
    type BuildEnvironmentState,
} from "../api/buildEnvironment";

interface Warning {
    kind: string;
    project: string;
    count: number;
}
const warnings = ref<Warning[]>([]);
function warningText(item: Warning) {
    const messages: Record<string, string> = {
        QUEUE: item.count + " 个构建排队时间过长，请核对节点能力和资源",
        UPSTREAM_FAILED:
            item.count +
            " 个入口的最近一次调度检查失败，请在「上游检查」查看原因",
        UPSTREAM_RETRY:
            item.count + " 个入口等待自动补查，请在「上游检查」查看下次时间",
        SCHEDULE: item.count + " 项定时检查延迟，请查看调度记录",
        TIMEOUT: "最近一次构建超时，请查看阶段日志",
        DELIVERY: item.count + " 条通知投递失败，可在运行详情重投",
        FAILURES: "最近 " + item.count + " 次构建连续失败",
        CACHE_LOW: "存储卷可用空间不足 " + item.count + " GiB",
        CACHE_UNAVAILABLE: "无法读取存储目录",
    };
    return messages[item.kind] ?? item.kind;
}

const props = withDefaults(defineProps<{ active?: boolean }>(), {
    active: true,
});
const workers = ref<WorkerStatus[]>([]);
function stale(worker: WorkerStatus) {
    return worker.name !== "local" && now.value - worker.lastSeen > 90000;
}
const online = computed(() => workers.value.filter((worker) => !stale(worker)));
const working = computed(
    () => online.value.filter((worker) => worker.taskId).length,
);
watch(
    () => props.active,
    (visible) => {
        if (visible) void refresh();
    },
);
const now = ref(Date.now());
const environment = ref<BuildEnvironment>();
const failed = ref(false);
let pending = false;
let timer: number | undefined;

const states: Record<BuildEnvironmentState, string> = {
    READY: "预检通过",
    DISK_LOW: "工作目录剩余磁盘空间不足",
    MEMORY_LOW: "构建节点可用内存不足",
    MEMORY_UNAVAILABLE: "无法读取构建节点可用内存",
    DOCKER_UNAVAILABLE: "Docker 不可用",
    BUILD_TOOLS_UNAVAILABLE: "构建工具缺失或不可执行",
    DEPENDENCY_CACHE_UNAVAILABLE: "构建依赖缓存目录不可用",
    WORKSPACE_UNAVAILABLE: "构建工作目录或锁不可用",
    INVALID_CONFIGURATION: "资源预检配置无效",
    ROOT_ACCOUNT: "构建工具须由非 root 服务账号运行",
    NO_RESPONSE: "未收到构建工具预检结果",
};
const number = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });

function formatSpace(bytes: number) {
    return `${number.format(bytes / 1073741824)} GiB`;
}

async function refresh() {
    if (pending || !props.active) return;
    pending = true;
    try {
        environment.value = (await getBuildEnvironment()) ?? undefined;
        workers.value = (await listWorkers()) ?? [];
        warnings.value =
            (await request<Warning[]>(
                "/api/admin/platform/settings/warnings",
            )) ?? [];
        now.value = Date.now();
        failed.value = false;
    } catch {
        failed.value = true;
    } finally {
        pending = false;
    }
}

onMounted(() => {
    void refresh();
    timer = window.setInterval(refresh, 15000);
});
onUnmounted(() => window.clearInterval(timer));
</script>

<template>
    <p v-if="failed" class="muted">暂时无法读取构建环境预检。</p>
    <p v-else-if="environment" class="environment-status">
        <span>
            {{
                environment.executor === "JAVA_LOCAL"
                    ? "Java 本地调度"
                    : "HTTP Worker"
            }}
        </span>
        <template v-if="environment.state">
            <strong>{{ states[environment.state] }}</strong>
            <span
                v-if="
                    environment.freeBytes != null &&
                    environment.minimumFreeBytes != null
                "
                class="muted"
            >
                磁盘可用 {{ formatSpace(environment.freeBytes) }}，要求
                {{ formatSpace(environment.minimumFreeBytes) }}
            </span>
            <span
                v-if="
                    environment.availableMemoryBytes != null &&
                    environment.minimumAvailableMemoryBytes != null
                "
                class="muted"
            >
                内存可用
                {{ formatSpace(environment.availableMemoryBytes) }}，要求
                {{ formatSpace(environment.minimumAvailableMemoryBytes) }}
            </span>
            <span v-if="environment.checkedAt" class="muted">
                {{ environment.stale ? "上次预检" : "最近预检" }}
                <PlatformDateTime :value="environment.checkedAt" />
            </span>
        </template>
        <span v-else class="muted">平台启动后尚未收到预检报告</span>
    </p>
    <section
        v-if="workers.length && !failed"
        class="workers"
        aria-label="Worker 资源"
    >
        <strong
            >Worker 在线 {{ online.length }} / {{ workers.length }} · 执行中
            {{ working }}</strong
        >
        <div v-for="worker in workers" :key="worker.name" class="worker">
            <div class="environment-status">
                <strong>{{ worker.name }}</strong>
                <span :class="{ late: stale(worker) }">{{
                    stale(worker) ? "超过 90 秒未上报" : worker.activity
                }}</span>
                <span v-if="worker.taskId" :title="worker.taskId"
                    >{{ stale(worker) ? "上次任务" : "任务" }}
                    {{ worker.taskId.slice(0, 8) }}</span
                >
                <span
                    >最后通信 <PlatformDateTime :value="worker.lastSeen"
                /></span>
            </div>
            <div class="environment-status">
                <span
                    >宿主 {{ worker.hostArchitecture ?? "未上报" }} · 目标
                    {{ worker.targetPlatform ?? "linux/amd64" }}</span
                >
                <span v-if="stale(worker)">上次上报</span>
                <span v-if="worker.check?.state"
                    >{{ states[worker.check.state] }}
                    <template v-if="worker.check.freeBytes != null">
                        · 可用磁盘
                        {{ formatSpace(worker.check.freeBytes) }}</template
                    >
                    <template v-if="worker.check.availableMemoryBytes != null">
                        · 可用内存
                        {{
                            formatSpace(worker.check.availableMemoryBytes)
                        }}</template
                    >
                    <template v-if="worker.checkedAt">
                        · 预检时间 <PlatformDateTime :value="worker.checkedAt"
                    /></template>
                </span>
                <details>
                    <summary>构建配置</summary>
                    <div class="environment-status">
                        <span
                            >流水线 v{{ worker.schema }} · 执行协议 v{{
                                worker.executionVersion
                            }}</span
                        >
                        <span v-if="worker.executionVersion"
                            >上限 {{ worker.buildSeconds }} 秒 · BuildKit 客户端
                            {{ worker.clientGiB }} GiB / 后端
                            {{ worker.builderGiB }} GiB</span
                        >
                        <span v-if="worker.snapshotter"
                            >BuildKit · {{ worker.snapshotter }} ·
                            {{
                                worker.controlledNetwork ? "受控网络" : "断网"
                            }}</span
                        >
                    </div>
                </details>
            </div>
        </div>
    </section>
    <ul
        v-if="warnings.length && !failed"
        class="notices"
        aria-label="运行告警"
        aria-live="polite"
    >
        <li v-for="(warning, index) in warnings" :key="index">
            <strong>{{ warning.project }}</strong> · {{ warningText(warning) }}
        </li>
    </ul>
</template>

<style scoped>
.workers {
    display: grid;
    gap: 8px;
    margin: 12px 0 18px;
    font-size: 0.88rem;
}
.worker {
    border: 1px solid #d6e4ea;
    background: #f8fbfc;
    border-radius: 9px;
    padding: 11px 14px;
    color: #355262;
    line-height: 1.7;
    overflow-wrap: anywhere;
}
.worker summary {
    cursor: pointer;
    color: #006b64;
    font-weight: 600;
}
.late {
    color: #9c3b19;
    font-weight: 600;
}
.notices {
    background: #fff6e6;
    border-radius: 8px;
    color: #774511;
    padding: 12px 16px 12px 32px;
    line-height: 1.8;
    overflow-wrap: anywhere;
}
.environment-status {
    display: flex;
    flex-wrap: wrap;
    gap: 0.35rem 0.9rem;
}
</style>
