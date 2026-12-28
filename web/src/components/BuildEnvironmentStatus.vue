<script setup lang="ts">
import { request } from "../api/request";
import WorkerFleet from "./WorkerFleet.vue";
import WorkerPoolPanel from "./WorkerPoolPanel.vue";
import {
    availableMemory,
    capacity,
    states,
    isStale,
    poolOffline,
    shortWorkerName,
} from "../utils/workerResources";
import PlatformDateTime from "./PlatformDateTime.vue";
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import {
    listWorkers,
    listWorkerPools,
    type WorkerPool,
    type WorkerStatus,
    getBuildEnvironment,
    type BuildEnvironment,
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

const props = withDefaults(
    defineProps<{ active?: boolean; management?: boolean }>(),
    {
        active: true,
    },
);
const workers = ref<WorkerStatus[]>([]);
const pools = ref<WorkerPool[]>([]);
const poolFailed = ref(false);
function stale(worker: WorkerStatus) {
    return isStale(worker, now.value);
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
const errors = ref<string[]>([]);
const workerFailed = ref(false);
const pending = ref(false);
const loaded = ref(false);
let timer: number | undefined;

const number = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });

function formatSpace(bytes: number) {
    return `${number.format(bytes / 1073741824)} GiB`;
}

async function refresh() {
    if (pending.value || !props.active) return;
    pending.value = true;
    try {
        const workersRequest = listWorkers();
        const [env, nodes, notices, poolStatus] = await Promise.allSettled([
            getBuildEnvironment(),
            workersRequest,
            request<Warning[]>("/api/admin/platform/settings/warnings"),
            props.management
                ? listWorkerPools()
                : workersRequest.then(
                      (items) =>
                          items && !items.length ? listWorkerPools() : [],
                      () => [],
                  ),
        ]);
        const failures: string[] = [];
        environment.value =
            env.status === "fulfilled" ? (env.value ?? undefined) : undefined;
        if (!environment.value) failures.push("环境预检");
        workers.value = nodes.status === "fulfilled" ? (nodes.value ?? []) : [];
        workerFailed.value = nodes.status === "rejected" || !nodes.value;
        if (workerFailed.value) failures.push("Worker 节点");
        warnings.value =
            notices.status === "fulfilled" ? (notices.value ?? []) : [];
        if (notices.status === "rejected") failures.push("运行告警");
        // 暂时无法刷新时保留已有表单，避免丢失正在编辑的扩缩容设置。
        if (poolStatus.status === "fulfilled" && poolStatus.value) {
            pools.value = poolStatus.value;
            poolFailed.value = false;
        } else {
            poolFailed.value = true;
            failures.push("Worker 实例池");
        }
        errors.value = failures;
        now.value = Date.now();
    } finally {
        loaded.value = true;
        pending.value = false;
    }
}

defineExpose({ refresh });
onMounted(() => {
    void refresh();
    timer = window.setInterval(refresh, 15000);
});
onUnmounted(() => window.clearInterval(timer));
</script>

<template>
    <div v-if="management" class="fleet-heading">
        <h2>Worker 节点</h2>
        <span class="muted" v-if="loaded && !workerFailed"
            >最近刷新 <PlatformDateTime :value="now"
        /></span>
        <button
            type="button"
            class="secondary"
            :disabled="pending"
            @click="refresh"
        >
            {{ pending ? "正在刷新…" : "刷新节点" }}
        </button>
        <slot />
    </div>
    <p v-if="!loaded" role="status">正在读取 Worker 与环境预检…</p>
    <p v-if="errors.length" role="alert" class="late">
        暂时无法读取{{ errors.join("、") }}。<button
            v-if="!management"
            class="secondary"
            type="button"
            :disabled="pending"
            @click="refresh"
        >
            重新读取
        </button>
    </p>
    <template v-if="management">
        <WorkerPoolPanel
            v-for="pool in pools"
            :key="pool.pool"
            :pool="pool"
            :now="now"
            :unavailable="poolFailed"
            @saved="refresh"
        />
    </template>
    <template v-else-if="!workers.length && !poolFailed">
        <p v-for="pool in pools" :key="pool.pool" class="muted">
            实例池 {{ pool.pool }} ·
            <template v-if="poolOffline(pool, now)">管理进程离线</template>
            <template v-else-if="pool.enabled.length"
                >等待执行实例上报</template
            >
            <template v-else-if="pool.members.length">正在排空</template>
            <template v-else>{{
                pool.policy.mode === "AUTO"
                    ? "空闲待命，按需启动"
                    : "已暂停执行"
            }}</template>
        </p>
    </template>
    <p
        v-if="environment && !pools.length && (!management || !workers.length)"
        class="environment-status"
    >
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
                预检内存可用
                {{ formatSpace(environment.availableMemoryBytes) }}，要求
                {{ formatSpace(environment.minimumAvailableMemoryBytes) }}
            </span>
            <span v-if="environment.checkedAt" class="muted">
                {{ environment.stale ? "上次上报" : "最近上报" }}
                <PlatformDateTime :value="environment.checkedAt" />
            </span>
        </template>
        <span v-else class="muted">平台启动后尚未收到预检报告</span>
    </p>
    <WorkerFleet
        v-if="management && workers.length"
        :workers="workers"
        :now="now"
        :executor="environment?.executor"
    />
    <section
        v-else-if="workers.length"
        class="workers"
        aria-label="Worker 资源"
    >
        <strong
            >Worker 在线 {{ online.length }} / {{ workers.length }} · 执行中
            {{ working }}</strong
        >
        <div v-for="worker in workers" :key="worker.name" class="worker">
            <div class="environment-status">
                <strong :title="worker.name">{{
                    shortWorkerName(worker.name)
                }}</strong>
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
                    {{ worker.targetPlatform ?? "未上报" }}</span
                >
                <span v-if="stale(worker)">上次上报</span>
                <span v-if="worker.check?.state"
                    >{{ states[worker.check.state] }}
                    <template v-if="worker.check.freeBytes != null">
                        · 可用磁盘
                        {{ formatSpace(worker.check.freeBytes) }}</template
                    >
                    <template v-if="availableMemory(worker) != null">
                        ·
                        {{
                            worker.check.resources ? "可用内存" : "预检可用内存"
                        }}
                        {{ capacity(availableMemory(worker)) }}
                    </template>
                    <template v-if="worker.checkedAt">
                        · 最近上报 <PlatformDateTime :value="worker.checkedAt"
                    /></template>
                </span>
                <details>
                    <summary>构建配置</summary>
                    <div v-if="shortWorkerName(worker.name) !== worker.name">
                        实例 ID <code>{{ worker.name }}</code>
                    </div>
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
    <p
        v-else-if="
            loaded &&
            !workerFailed &&
            !pools.length &&
            environment?.executor !== 'JAVA_LOCAL'
        "
        class="muted"
    >
        暂无 Worker 上报。请检查实例是否已启动并注册。
    </p>
    <ul
        v-if="warnings.length"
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
.fleet-heading {
    display: flex;
    align-items: center;
    gap: 10px 14px;
    flex-wrap: wrap;
    font-size: 13px;
    margin-bottom: 14px;
}
.fleet-heading h2 {
    margin: 0 auto 0 0;
}
.fleet-heading span {
    overflow-wrap: anywhere;
}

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
