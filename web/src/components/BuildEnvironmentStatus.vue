<script setup lang="ts">
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import { request } from "../api/request";
import WorkerProcessMonitor from "./WorkerProcessMonitor.vue";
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
    defineProps<{
        active?: boolean;
        management?: boolean;
        settings?: boolean;
        refreshSeconds?: number;
    }>(),
    {
        active: true,
    },
);
const loaded = ref(false);
const workers = ref<WorkerStatus[]>([]);
const pools = ref<WorkerPool[]>([]);
const poolFailed = ref(false);
const views = [
    {
        id: "nodes",
        label: "节点与实例",
        path: "M3 3h18v7H3z M3 14h18v7H3z M7 6.5h1 M7 17.5h1",
    },
    { id: "monitor", label: "运行监控", path: "M3 3v18h18 M6 15l4-5 4 3 6-8" },
    {
        id: "settings",
        label: "调度配置",
        path: "M3 7h4m4 0h10M3 17h10m4 0h4M7 4h4v6H7zM13 14h4v6h-4z",
    },
] as const;
type View = (typeof views)[number]["id"];
const emit = defineEmits<{ settings: [editing: boolean] }>();
const view = ref<View>(props.settings ? "settings" : "nodes");
watch(
    () => props.settings,
    (settings) => {
        if (settings) view.value = "settings";
        else if (view.value === "settings") view.value = "nodes";
    },
);
const processView = ref(false);
const showProcesses = computed(
    () =>
        view.value === "monitor" && (processView.value || !pools.value.length),
);
const queue = ref(false);
const queueVisited = ref(false);
const selectedPool = ref("");
const activePool = computed(
    () =>
        pools.value.find((pool) => pool.pool === selectedPool.value) ??
        pools.value[0],
);
const showQueue = computed(
    () =>
        view.value === "settings" &&
        (queue.value || (loaded.value && !pools.value.length)),
);
watch(showQueue, (visible) => {
    if (visible) queueVisited.value = true;
});
function selectView(next: View) {
    if ((next === "settings") !== (view.value === "settings"))
        emit("settings", next === "settings");
    view.value = next;
}
function openOverview() {
    processView.value = false;
    selectView("monitor");
}
function openPolicy() {
    queue.value = false;
    selectView("settings");
}
const poolWorkers = computed(() => {
    const lookup = new Map<string, WorkerStatus>();
    for (const worker of workers.value) lookup.set(worker.name, worker);
    return lookup;
});
const independent = computed(() => {
    const owned = new Set(
        pools.value.flatMap((pool) => [
            ...pool.enabled,
            ...pool.members.map((m) => m.name),
        ]),
    );
    return workers.value.filter((worker) => !owned.has(worker.name));
});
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
const interval = useRefreshInterval("workers");
const lastRefresh = ref<number>();
let clock: number;
let refreshQueued = false;

const number = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });

function formatSpace(bytes: number) {
    return `${number.format(bytes / 1073741824)} GiB`;
}

function refreshAfterSave() {
    // 保存期间开始的轮询可能返回旧修订，待它结束后再读取一次。
    if (pending.value) refreshQueued = true;
    else void refresh();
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
            if (!pools.value.some((pool) => pool.pool === selectedPool.value)) {
                selectedPool.value = pools.value[0]?.pool ?? "";
            }
            poolFailed.value = false;
        } else {
            poolFailed.value = true;
            failures.push("Worker 实例池");
        }
        errors.value = failures;
        if (!failures.length) lastRefresh.value = Date.now();
        now.value = Date.now();
    } finally {
        loaded.value = true;
        pending.value = false;
        if (refreshQueued) {
            refreshQueued = false;
            await refresh();
        }
    }
}

defineExpose({ refresh });
onMounted(() => {
    void refresh();
    clock = window.setInterval(() => (now.value = Date.now()), 10000);
});
onUnmounted(() => {
    refreshQueued = false;
    window.clearInterval(clock);
});
usePolling(
    computed(() => props.refreshSeconds ?? interval.value),
    refresh,
);
</script>

<template>
    <div v-if="management" class="console-head">
        <div role="group" class="views" aria-label="Worker 与队列视图">
            <button
                v-for="item in views"
                :key="item.id"
                type="button"
                class="secondary"
                :aria-pressed="view === item.id"
                @click="selectView(item.id)"
            >
                <svg
                    aria-hidden="true"
                    viewBox="0 0 24 24"
                    width="17"
                    height="17"
                    stroke="currentColor"
                    stroke-width="1.8"
                    fill="none"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                >
                    <path :d="item.path" /></svg
                >{{ item.label }}
            </button>
        </div>
        <div class="refresh">
            <span v-if="lastRefresh">
                上次更新 <PlatformDateTime :value="lastRefresh" />
            </span>
            <RefreshInterval v-model="interval" />
            <button
                type="button"
                class="secondary"
                :disabled="pending"
                @click="refresh"
            >
                <svg
                    aria-hidden="true"
                    width="15"
                    height="15"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                >
                    <path d="M20 11a8 8 0 1 0-1 5M20 4v7h-7" />
                </svg>
                {{ pending ? "刷新中" : "刷新状态" }}
            </button>
        </div>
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
        <div
            v-if="view === 'settings' && pools.length"
            class="scope"
            role="group"
            aria-label="配置范围"
        >
            <button
                type="button"
                class="secondary"
                :aria-pressed="!queue"
                @click="queue = false"
            >
                实例池策略
            </button>
            <button
                type="button"
                class="secondary"
                :aria-pressed="queue"
                @click="queue = true"
            >
                全局队列与额度
            </button>
        </div>
        <div v-if="queueVisited || showQueue" v-show="showQueue" class="queue">
            <slot name="queue" :refresh="refresh" />
        </div>
        <div
            v-if="view === 'monitor' && pools.length"
            class="scope"
            role="group"
            aria-label="监控范围"
        >
            <button
                class="secondary"
                type="button"
                :aria-pressed="!showProcesses"
                @click="processView = false"
            >
                实例池与主机
            </button>
            <button
                class="secondary"
                type="button"
                :aria-pressed="showProcesses"
                @click="processView = true"
            >
                单个 Worker
            </button>
        </div>
        <WorkerProcessMonitor
            v-if="showProcesses && loaded && !workerFailed"
            :workers="workers"
            :pools="pools"
            :now="now"
        />
        <div
            v-if="!showQueue && !showProcesses && pools.length > 1"
            class="pool-picker"
        >
            <label
                >实例池
                <select
                    :value="activePool?.pool"
                    @change="
                        selectedPool = ($event.target as HTMLSelectElement)
                            .value
                    "
                >
                    <option
                        v-for="pool in pools"
                        :key="pool.pool"
                        :value="pool.pool"
                    >
                        {{ pool.pool }} ·
                        {{ poolOffline(pool, now) ? "离线" : "在线" }}
                    </option>
                </select>
            </label>
            <span>共 {{ pools.length }} 个实例池</span>
        </div>
        <WorkerPoolPanel
            v-for="pool in pools"
            :key="pool.pool"
            :pool="pool"
            :now="now"
            :view="
                !showProcesses && !showQueue && activePool === pool
                    ? view
                    : 'hidden'
            "
            :workers="poolWorkers"
            :unavailable="poolFailed"
            @saved="refreshAfterSave"
            @monitor="openOverview"
            @settings="openPolicy"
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
        v-if="
            view === 'nodes' &&
            environment &&
            !pools.length &&
            (!management || !workers.length)
        "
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
    <h3
        v-if="
            management && view === 'nodes' && pools.length && independent.length
        "
        class="separate"
    >
        独立节点
    </h3>
    <WorkerFleet
        v-if="management && view === 'nodes' && independent.length"
        :workers="independent"
        :now="now"
        :executor="environment?.executor"
    />
    <section
        v-else-if="!management && workers.length"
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
            view === 'nodes' &&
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
        v-if="warnings.length && view === 'nodes'"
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
.console-head,
.views,
.refresh,
.pool-picker,
.pool-picker label,
.scope {
    display: flex;
    align-items: center;
    gap: 12px;
    flex-wrap: wrap;
}
.console-head {
    justify-content: space-between;
    border-bottom: 1px solid #d9e6e8;
    margin-bottom: 22px;
    row-gap: 8px;
}
.views {
    gap: 22px;
}
.views button.secondary {
    border: none;
    border-radius: 0;
    background: transparent;
    min-height: 44px;
    padding: 0 2px 13px;
    position: relative;
    color: #506974;
    font-size: 15px;
}
.views button.secondary[aria-pressed="true"],
.views button.secondary:hover {
    color: var(--admin-accent);
    background: transparent;
}
.views button[aria-pressed="true"]::after {
    content: "";
    position: absolute;
    inset: auto 0 -1px;
    height: 3px;
    border-radius: 4px;
    background: currentColor;
}
.refresh {
    margin: 0 0 10px auto;
    color: #58707b;
    font-size: 12px;
}
.refresh button.secondary {
    min-height: 32px;
    padding: 5px 10px;
    font-size: 13px;
}
.scope {
    width: fit-content;
    gap: 3px;
    background: #eef4f5;
    border-radius: 9px;
    padding: 4px;
    margin-bottom: 20px;
}
.scope button.secondary {
    background: transparent;
    border: 1px solid transparent;
    min-height: 34px;
    padding: 6px 12px;
    color: #435f69;
    font-size: 14px;
}
.scope button[aria-pressed="true"] {
    background: white;
    color: var(--admin-accent);
    border-color: #d9e7e6;
    box-shadow: 0 1px 4px #25495314;
}
.pool-picker {
    font-size: 13px;
    margin-bottom: 16px;
    color: #526b75;
}
.pool-picker label {
    font-weight: 600;
    color: var(--admin-ink);
}
.pool-picker select {
    width: min(300px, 100%);
    flex: 1;
    min-width: 120px;
}
.queue :deep(.card.policy) {
    margin: 0;
    border: none;
    box-shadow: none;
    padding: 0;
}
.separate {
    margin-top: 24px;
}
@media (max-width: 950px) {
    .console-head {
        border-bottom: 0;
    }
    .views {
        width: 100%;
        border-bottom: 1px solid #d9e6e8;
        gap: 12px;
    }
    .refresh {
        margin-bottom: 0;
    }
}
@media (max-width: 560px) {
    .views {
        gap: 0;
        justify-content: space-between;
    }
    .views button.secondary {
        font-size: 14px;
        padding-inline: 0;
    }
    .views svg {
        display: none;
    }
    .refresh {
        justify-content: space-between;
        gap: 6px;
    }
    .scope button.secondary {
        font-size: 13px;
        padding: 6px;
    }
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
