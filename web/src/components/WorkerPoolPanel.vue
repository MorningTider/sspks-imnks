<script setup lang="ts">
import { computed, toRef } from "vue";
import { useWorkerPoolPolicy } from "../utils/useWorkerPoolPolicy";
import {
    type WorkerPool,
    type PoolMember,
    type WorkerStatus,
} from "../api/buildEnvironment";
import {
    capacity,
    outdatedCheck,
    percent,
    poolOffline,
    shortWorkerName,
} from "../utils/workerResources";
import WorkerHostResources from "./WorkerHostResources.vue";
import WorkerNode from "./WorkerNode.vue";
import WorkerPoolMetrics from "./WorkerPoolMetrics.vue";
import PlatformDateTime from "./PlatformDateTime.vue";

const props = defineProps<{
    pool: WorkerPool;
    view?: "nodes" | "monitor" | "settings" | "hidden";
    workers?: Map<string, WorkerStatus>;
    now: number;
    unavailable?: boolean;
}>();
const emit = defineEmits<{ saved: []; monitor: []; settings: [] }>();

const offline = computed(() => poolOffline(props.pool, props.now));
const stale = computed(() => props.unavailable || offline.value);
const actual = computed(
    () => props.pool.members.filter((m) => m.pid != null).length,
);
const busy = computed(
    () => props.pool.members.filter((m) => m.pid != null && m.busy).length,
);
const draining = computed(
    () =>
        props.pool.members.filter((m) => !props.pool.enabled.includes(m.name))
            .length,
);
const limit = computed(() =>
    saved.value.mode === "AUTO"
        ? saved.value.maximum
        : saved.value.mode === "DRAIN"
          ? 0
          : saved.value.fixed,
);
const warningActions = new Set([
    "启动失败",
    "自动替换",
    "排空超时",
    "清理异常",
    "预热失效",
]);
const warningCount = computed(
    () => props.pool.events.filter((e) => warningActions.has(e.action)).length,
);
const members = computed(() => {
    const rows = new Map(
        props.pool.members.map((member) => [member.name, member]),
    );
    for (const name of props.pool.enabled) {
        if (!rows.has(name)) rows.set(name, { name, pid: null, busy: false });
    }
    return [...rows.values()];
});
const sample = computed(
    () =>
        members.value
            .map((m) => props.workers?.get(m.name))
            .filter(
                (worker): worker is WorkerStatus =>
                    !!worker &&
                    worker.check?.resources?.hostId === props.pool.hostId,
            )
            .sort((a, b) => (b.checkedAt ?? 0) - (a.checkedAt ?? 0))[0],
);
function memberState(member: PoolMember) {
    if (stale.value) return "状态未知";
    if (member.pid == null && member.busy) return "等待原任务租约结束";
    if (!props.pool.enabled.includes(member.name))
        return member.pid != null ? "正在排空" : "销毁中";
    if (member.pid == null && member.retryAt && member.retryAt > props.now)
        return "等待重试";
    if (member.pid == null) return "启动中";
    return member.busy ? "执行中" : "运行中 · 空闲";
}

function statusOf(member: PoolMember) {
    if (stale.value) return "unknown";
    if (
        !props.pool.enabled.includes(member.name) ||
        (member.pid == null && member.failures)
    )
        return "waiting";
    if (member.pid == null || member.busy) return "busy";
    return "ready";
}
const modeNames = { FIXED: "固定数量", AUTO: "自动扩缩容", DRAIN: "维护排空" };
const {
    saved,
    draft,
    groups,
    saving,
    message,
    error,
    conflict,
    dirty,
    invalid,
    clearFeedback,
    reset,
    save,
} = useWorkerPoolPolicy(toRef(props, "pool"), stale, () => emit("saved"));
</script>

<template>
    <section
        v-if="view !== 'hidden'"
        class="pool"
        :aria-label="'实例池 ' + pool.pool"
    >
        <header>
            <div class="heading">
                <h3>{{ pool.pool }}</h3>
                <span class="badge" :class="{ offline: stale }">{{
                    unavailable
                        ? "刷新失败"
                        : offline
                          ? "管理进程离线"
                          : "管理进程在线"
                }}</span>
                <span>{{ modeNames[saved.mode] }}</span>
            </div>
            <div class="info">
                <span
                    >主机
                    <code :title="pool.hostId">{{
                        pool.hostId.slice(0, 12)
                    }}</code></span
                >
                <span v-if="pool.targetPlatform"
                    >目标 {{ pool.targetPlatform }}</span
                >
                <span
                    >最后同步 <PlatformDateTime :value="pool.lastSeen"
                /></span>
            </div>
            <div v-if="!view || view === 'nodes'" class="actions">
                <button
                    type="button"
                    class="secondary"
                    @click="emit('monitor')"
                >
                    查看监控
                </button>
                <button
                    type="button"
                    class="secondary"
                    @click="emit('settings')"
                >
                    配置策略
                </button>
            </div>
        </header>
        <p v-if="stale" class="warn" role="status">
            无法确认当前进程状态。下方为上次同步的记录，恢复通信后可调整实例。
        </p>
        <template v-if="!view || view === 'nodes'">
            <div class="stats">
                <span
                    >实际进程 <strong>{{ stale ? "—" : actual }}</strong></span
                >
                <span
                    >目标实例
                    <strong>{{
                        stale ? "—" : pool.enabled.length
                    }}</strong></span
                >
                <span
                    >繁忙实例 <strong>{{ stale ? "—" : busy }}</strong></span
                >
                <span
                    >{{ saved.mode === "AUTO" ? "策略上限" : "配置数量" }}
                    <strong>{{ limit }}</strong></span
                >
            </div>
            <div class="reason">
                <span v-if="!stale && pool.reason"
                    >调度判断 · {{ pool.reason }}</span
                >
                <span
                    >主机上限 <strong>{{ pool.capacity }}</strong></span
                >
            </div>
            <div class="list-title">
                <h4>
                    执行实例 <span>{{ members.length }}</span>
                </h4>
                <span v-if="members.length"
                    >展开查看心跳、实测资源和调度详情</span
                >
            </div>
            <div class="members" v-if="members.length">
                <div class="columns labels" aria-hidden="true">
                    <span>实例 ID</span><span>进程状态</span><span>进程号</span
                    ><span>任务</span><span>最后通信</span>
                </div>
                <details v-for="member in members" :key="member.name">
                    <summary>
                        <span class="columns">
                            <code :title="member.name">{{
                                shortWorkerName(member.name)
                            }}</code>
                            <span
                                class="state"
                                :data-state="statusOf(member)"
                                >{{ memberState(member) }}</span
                            >
                            <span class="pid"
                                >{{ stale ? "上次 PID" : "PID" }}
                                {{ member.pid ?? "—" }}</span
                            >
                            <span
                                :title="
                                    workers?.get(member.name)?.taskId ||
                                    undefined
                                "
                                >{{ stale ? "上次任务 " : ""
                                }}{{
                                    workers
                                        ?.get(member.name)
                                        ?.taskId?.slice(0, 8) || "—"
                                }}</span
                            >
                            <span
                                ><PlatformDateTime
                                    v-if="workers?.get(member.name)?.lastSeen"
                                    :value="workers.get(member.name)!.lastSeen"
                                /><template v-else>未上报</template></span
                            >
                        </span>
                        <span
                            v-if="
                                !stale && member.pid == null && member.failures
                            "
                            class="warn"
                        >
                            已失败 {{ member.failures }} 次
                            <template
                                v-if="member.retryAt && member.retryAt > now"
                            >
                                · 下次重试
                                <PlatformDateTime :value="member.retryAt"
                            /></template>
                        </span>
                    </summary>
                    <WorkerNode
                        v-if="workers?.has(member.name)"
                        :worker="workers.get(member.name)!"
                        :now="now"
                    />
                    <div v-else class="missing">
                        实例 ID <code>{{ member.name }}</code> · 暂无节点心跳
                    </div>
                </details>
            </div>
            <p v-else-if="!stale" class="empty">
                当前没有 Worker 执行进程，管理进程仍在运行。
            </p>
            <p v-else class="empty">上次同步没有执行进程。</p>
            <div
                v-if="sample && !stale && !outdatedCheck(sample, now)"
                class="host-resources"
            >
                <div class="list-title">
                    <h4>主机资源</h4>
                    <span
                        >同机最近采样
                        <PlatformDateTime :value="sample.checkedAt!"
                    /></span>
                </div>
                <WorkerHostResources :sample="sample" />
            </div>
            <div v-else-if="pool.resources && !stale" class="resources">
                <span>主机 CPU {{ percent(pool.resources.cpuPercent) }}</span>
                <span
                    >内存可用 {{ capacity(pool.resources.availableBytes) }} /
                    {{ capacity(pool.resources.memoryBytes) }}</span
                >
                <span
                    >Docker CPU
                    {{ percent(pool.resources.dockerCpuPercent) }}</span
                >
                <span
                    >Docker 内存占用
                    {{ capacity(pool.resources.dockerUsedBytes) }} /
                    {{ capacity(pool.resources.dockerMemoryBytes) }}</span
                >
            </div>
            <details class="events">
                <summary>
                    最近变更 · {{ pool.events.length }}
                    <span v-if="warningCount" class="warn">
                        · {{ warningCount }} 条需关注</span
                    >
                </summary>
                <p v-if="!pool.events.length">暂无实例变更记录。</p>
                <div v-for="(event, index) in pool.events" :key="index">
                    <PlatformDateTime :value="event.at" />
                    <strong
                        :class="{ warn: warningActions.has(event.action) }"
                        >{{ event.action }}</strong
                    >
                    <span>{{ event.detail }}</span>
                </div>
            </details>
        </template>
        <template v-else-if="view === 'monitor'">
            <WorkerPoolMetrics
                v-if="pool.stats"
                :stats="pool.stats"
                :samples="pool.trend ?? []"
                :stale="stale"
            />
            <p v-else class="empty">该实例池尚未上报运行统计与资源趋势。</p>
        </template>
        <form
            v-else-if="view === 'settings'"
            @submit.prevent="save"
            @input="clearFeedback"
        >
            <fieldset :disabled="saving || stale">
                <legend>
                    实例策略
                    <span
                        >修订 {{ saved.revision }} · 主机上限
                        {{ pool.capacity }}</span
                    >
                </legend>
                <div
                    v-for="(group, index) in groups"
                    :key="group.label"
                    class="inputs"
                    :class="{ policy: index === 0 }"
                    role="group"
                    :aria-label="group.label"
                >
                    <h4>{{ group.label }}</h4>
                    <label v-if="index === 0"
                        >实例模式
                        <select v-model="draft.mode">
                            <option
                                v-for="(label, mode) in modeNames"
                                :key="mode"
                                :value="mode"
                            >
                                {{ label }}
                            </option>
                        </select>
                    </label>
                    <label
                        v-for="[key, label, min, max] in group.fields"
                        :key="key"
                    >
                        {{ label }}
                        <input
                            v-model.number="draft[key]"
                            type="number"
                            required
                            :min="min"
                            :max="max"
                        />
                    </label>
                </div>
                <div class="actions">
                    <button
                        type="submit"
                        :disabled="!dirty || !!invalid || conflict"
                    >
                        {{ saving ? "保存中…" : "保存实例策略" }}
                    </button>
                    <button
                        type="button"
                        v-if="dirty || conflict"
                        class="secondary"
                        @click="reset"
                    >
                        {{ conflict ? "载入新修订" : "撤销修改" }}
                    </button>
                    <span
                        v-if="!stale && pool.policy.revision === saved.revision"
                    >
                        目标实例 {{ pool.enabled.length }} · 实际进程
                        {{ actual }}
                        <template v-if="draining">
                            · 等待退出 {{ draining }}</template
                        >
                    </span>
                </div>
            </fieldset>
            <p class="hint">
                <template v-if="draft.mode === 'AUTO'"
                    >常驻为 0
                    时，有可执行任务即可启动首个实例。继续扩容需要启用资源调度、现有实例都忙、队列持续有任务，且资源与并发名额充足。
                    手动下调常驻数时，若无匹配任务排队，可直接排空多出的空闲实例。自动缩容仍按空闲回收时间和冷却时间执行。</template
                >
                <template
                    v-else-if="draft.mode === 'DRAIN' || draft.fixed === 0"
                    >将停止本池所有 Worker，保留管理进程，可随时恢复。</template
                >
                <template v-else
                    >按目标数量启动或销毁 Worker
                    进程，无需重启平台。并发额度单独设置。</template
                >
                缩容时停止接单，等待任务结束后注销凭证、回收实例目录。
                <template v-if="saved.startupTimeoutSeconds != null"
                    >排空后仍未退出的进程会按启动超时时间告警。</template
                >
            </p>
            <p
                v-if="saved.cacheLimitMiB != null && draft.mode !== 'DRAIN'"
                class="hint"
            >
                缓存预算适用于本池的 Git
                仓库、下载文件、依赖和项目构建层。按最后访问时间清理，跳过使用中的文件。Docker
                镜像和手动上传的归档单独管理。
            </p>
            <p role="alert" class="warn" v-if="conflict">
                策略已更新。当前编辑内容已保留，载入新修订将丢弃本地更改。
            </p>
            <p role="alert" class="warn" v-else-if="invalid || error">
                {{ invalid || error }}
            </p>
            <p role="status" v-else-if="dirty || message">
                {{ dirty ? "有未保存的更改" : message }}
            </p>
        </form>
    </section>
</template>
<style scoped>
.pool {
    container-type: inline-size;
    min-width: 0;
    overflow-wrap: anywhere;
    color: #405c68;
    font-size: 13px;
    line-height: 1.6;
    font-variant-numeric: tabular-nums;
}
header {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 5px 14px;
    margin: 0 0 20px;
}
.heading,
.info,
.actions,
.reason,
.list-title,
.resources,
.events div {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px 18px;
}
.heading {
    gap: 8px 12px;
}
.info {
    font-size: 12px;
    color: #576e79;
}
.actions {
    gap: 8px;
}
header .actions {
    grid-column: 2;
    grid-row: 1/3;
}
header .actions button {
    min-height: 34px;
    font-size: 13px;
}
h3,
h4,
legend {
    color: var(--admin-ink);
    margin: 0;
}
h3 {
    font-size: 19px;
}
h4 {
    font-size: 15px;
}
h4 span {
    font-size: 12px;
    background: #edf3f4;
    color: #415961;
    border-radius: 12px;
    padding: 2px 8px;
    margin-left: 4px;
}
.badge,
.state {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    font-weight: 600;
    font-size: 12px;
    color: #086855;
}
.badge {
    padding: 2px 9px;
    border-radius: 20px;
    background: #e5f6ee;
}
.badge::before,
.state::before {
    content: "";
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: currentColor;
    flex-shrink: 0;
}
.badge.offline,
.state[data-state="waiting"] {
    color: #97480c;
}
.badge.offline {
    background: #fff1df;
}
.state[data-state="busy"] {
    color: #2260a3;
}
.state[data-state="unknown"] {
    color: #657580;
}
.stats {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    background: #f6f9fa;
    border-radius: 10px;
    padding: 17px 0;
    row-gap: 15px;
}
.stats span {
    padding: 0 20px;
    border-inline-start: 1px solid #dae5e8;
}
.stats span:first-child {
    border: none;
}
.stats strong {
    display: block;
    font-size: 26px;
    line-height: 1.2;
    color: var(--admin-ink);
    margin-top: 5px;
}
.stats span:first-child strong {
    color: var(--admin-accent);
}
.reason,
.list-title {
    justify-content: space-between;
    color: #58707a;
    font-size: 12px;
}
.reason {
    margin-top: 10px;
}
.list-title {
    margin: 24px 0 10px;
}
.members {
    border: 1px solid #d9e6e8;
    border-radius: 9px;
}
.columns {
    display: grid;
    grid-template-columns: 1.05fr 1fr 0.85fr 0.8fr minmax(165px, 1.3fr);
    align-items: center;
    gap: 10px;
}
.labels,
.members summary {
    padding: 13px 16px 13px 33px;
}
.labels {
    background: #f3f7f8;
    border-radius: 9px 9px 0 0;
    font-weight: 600;
    color: #4d6670;
    padding-block: 10px;
}
.members summary {
    cursor: pointer;
    list-style: none;
    position: relative;
    color: #344f5b;
}
.members summary::-webkit-details-marker {
    display: none;
}
.members summary::before {
    content: "";
    position: absolute;
    top: 19px;
    left: 14px;
    width: 6px;
    height: 6px;
    transform: rotate(-45deg);
    border: solid #52757c;
    border-width: 0 1.5px 1.5px 0;
}
.members details[open] summary::before {
    transform: rotate(45deg);
}
.members code,
.events summary {
    color: var(--admin-accent);
    font-weight: 650;
    cursor: pointer;
}
.members details {
    border-top: 1px solid #e2ebee;
}
.members summary:hover,
.members details[open],
.empty {
    background: #f7fafa;
}
.missing,
.empty {
    padding: 16px;
}
.empty {
    border: 1px dashed #ccdfe1;
    border-radius: 8px;
    text-align: center;
}
.host-resources {
    margin: 0 0 20px;
}
.resources {
    font-size: 12px;
    color: #4c6770;
    margin: 14px 0 20px;
}
.warn {
    color: #9a4512;
}
p.warn {
    background: #fff6e9;
    border-radius: 6px;
    padding: 8px 12px;
}
.members .warn {
    display: block;
    margin-top: 5px;
}
legend {
    font-size: 16px;
}
legend span {
    font-weight: 400;
    color: #586f77;
    font-size: 12px;
    margin-left: 8px;
}
.inputs h4 {
    grid-column: 1/-1;
    font-size: 14px;
}
.inputs + .inputs {
    border-top: 1px solid #e3edef;
    padding-top: 14px;
    margin-top: 18px;
}
form .actions {
    margin-block: 18px;
}
.inputs.policy {
    grid-template-columns: repeat(3, minmax(0, 1fr));
}
@container (max-width:760px) {
    .inputs.policy {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width:300px) {
    .inputs.policy {
        grid-template-columns: minmax(0, 1fr);
    }
}
.hint {
    margin: 6px 0;
    color: #546d78;
}
@container (max-width:735px) {
    header {
        grid-template-columns: 1fr;
        gap: 8px;
    }
    header .actions {
        grid-column: auto;
        grid-row: auto;
    }
    .columns {
        grid-template-columns: repeat(2, minmax(0, 1fr));
        gap: 6px;
    }
    .columns span:last-child {
        grid-column: 1/-1;
    }
    .columns span:nth-child(4)::before {
        content: "任务 ";
    }
    .labels {
        display: none;
    }
    .members details:first-of-type {
        border: none;
    }
    .stats {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .stats span {
        padding-inline: 14px;
    }
    .stats span:nth-child(odd) {
        border: none;
    }
}
fieldset {
    min-width: 0;
    padding: 0;
    margin: 0;
    border: 0;
}
legend {
    font-weight: 600;
    color: var(--admin-ink);
    margin: 0;
    padding: 0;
}
.inputs {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    align-items: end;
    gap: 10px 14px;
    margin-top: 10px;
}
label {
    display: grid;
    gap: 4px;
    min-width: 0;
    font-size: 14px;
}
label :is(input, select) {
    line-height: 1.35;
    height: 40px;
}
.actions {
    margin-top: 14px;
    gap: 8px;
}
.events {
    border-top: 1px solid var(--admin-border);
    padding-top: 10px;
    margin-top: 12px;
}
.events div {
    border-top: 1px solid #edf2f3;
    padding: 7px 0;
    gap: 4px 12px;
}
.events summary {
    padding-bottom: 3px;
}
@container (max-width:760px) {
    .inputs {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .policy label:first-of-type {
        grid-column: 1/-1;
    }
}
@container (max-width:300px) {
    .inputs {
        grid-template-columns: minmax(0, 1fr);
    }
}
@container (max-width:300px) {
    .columns {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
