<script setup lang="ts">
import { computed, toRef } from "vue";
import { useWorkerPoolPolicy } from "../utils/useWorkerPoolPolicy";
import { type WorkerPool, type PoolMember } from "../api/buildEnvironment";
import {
    capacity,
    percent,
    poolOffline,
    shortWorkerName,
} from "../utils/workerResources";
import WorkerPoolMetrics from "./WorkerPoolMetrics.vue";
import PlatformDateTime from "./PlatformDateTime.vue";

const props = defineProps<{
    pool: WorkerPool;
    now: number;
    unavailable?: boolean;
}>();
const emit = defineEmits<{ saved: [] }>();

const offline = computed(() => poolOffline(props.pool, props.now));
const stale = computed(() => props.unavailable || offline.value);
const actual = computed(
    () => props.pool.members.filter((m) => m.pid != null).length,
);
const busy = computed(
    () => props.pool.members.filter((m) => m.pid != null && m.busy).length,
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
    <section class="pool" :aria-label="'实例池 ' + pool.pool">
        <header>
            <h3>实例池 · {{ pool.pool }}</h3>
            <code :title="pool.hostId"
                >主机 {{ pool.hostId.slice(0, 12) }}</code
            >
            <span v-if="pool.targetPlatform"
                >目标 {{ pool.targetPlatform }}</span
            >
            <span :class="{ warn: stale }">{{
                unavailable
                    ? "刷新失败"
                    : offline
                      ? "管理进程离线"
                      : "管理进程在线"
            }}</span>
            <span class="timestamp"
                >最后同步 <PlatformDateTime :value="pool.lastSeen"
            /></span>
        </header>
        <div class="body">
            <div class="stats">
                <span>{{ modeNames[saved.mode] }}</span>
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
                    >主机上限 <strong>{{ pool.capacity }}</strong></span
                >
                <span class="reason" v-if="!stale">{{ pool.reason }}</span>
            </div>
            <div v-if="pool.resources && !stale && !actual" class="stats">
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
            <p v-if="stale" class="warn">
                无法确认当前进程状态。下方为上次同步的记录，恢复通信后可调整实例。
            </p>
            <ul v-if="members.length" class="members">
                <li v-for="member in members" :key="member.name">
                    <details>
                        <summary>
                            <code :title="member.name">{{
                                shortWorkerName(member.name)
                            }}</code>
                            <span
                                :class="{
                                    warn:
                                        !pool.enabled.includes(member.name) ||
                                        (member.pid == null &&
                                            member.failures) ||
                                        stale,
                                }"
                                >{{ memberState(member) }}</span
                            >
                            <span
                                v-if="
                                    !stale &&
                                    member.pid == null &&
                                    member.failures
                                "
                                class="warn"
                            >
                                已失败 {{ member.failures }} 次
                                <template
                                    v-if="
                                        member.retryAt && member.retryAt > now
                                    "
                                >
                                    · 下次重试
                                    <PlatformDateTime :value="member.retryAt" />
                                </template>
                            </span>
                            <span v-if="member.pid != null" class="pid"
                                >{{ stale ? "上次 PID" : "PID" }}
                                {{ member.pid }}</span
                            >
                        </summary>
                        <code>{{ member.name }}</code>
                    </details>
                </li>
            </ul>
            <p v-else-if="!stale">
                当前没有 Worker 执行进程，管理进程仍在运行。
            </p>
            <WorkerPoolMetrics
                v-if="pool.stats"
                :stats="pool.stats"
                :samples="pool.trend ?? []"
                :stale="stale"
            />
            <form @submit.prevent="save" @input="clearFeedback">
                <fieldset :disabled="saving || stale">
                    <legend>实例策略 · 修订 {{ saved.revision }}</legend>
                    <div
                        v-for="(group, index) in groups"
                        :key="group.label"
                        class="inputs"
                        :class="{ policy: index === 0 }"
                        role="group"
                        :aria-label="group.label"
                    >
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
                    </div>
                </fieldset>
                <p class="hint">
                    <template v-if="draft.mode === 'AUTO'"
                        >常驻为 0
                        时，有可执行任务即可启动首个实例。继续扩容需要启用资源调度、现有实例都忙、队列持续有任务，且资源与并发名额充足。</template
                    >
                    <template
                        v-else-if="draft.mode === 'DRAIN' || draft.fixed === 0"
                        >将停止本池所有
                        Worker，保留管理进程，可随时恢复。</template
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
        </div>
    </section>
</template>

<style scoped>
.pool {
    container-type: inline-size;
    border: 1px solid #cfdfdf;
    border-radius: 10px;
    margin-bottom: 16px;
    color: #405c68;
    font-size: 13px;
    line-height: 1.6;
    overflow-wrap: anywhere;
}
header,
.stats,
.actions,
.events div {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px 16px;
}
header {
    margin: 0;
    justify-content: flex-start;
    padding: 12px 16px;
    border-radius: 10px 10px 0 0;
    background: #ebf5f4;
}
h3 {
    margin: 0;
    font-size: 15px;
    color: #123b43;
}
.timestamp {
    margin-left: auto;
    font-size: 12px;
}
.body {
    padding: 14px 16px;
}
.stats strong {
    color: var(--admin-ink);
    font-size: 17px;
    margin-left: 3px;
}
.reason,
.hint {
    color: #506971;
}
.warn {
    color: #923914;
}
p {
    margin: 8px 0 0;
}
.members {
    list-style: none;
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 19rem), 1fr));
    gap: 8px;
    padding: 0;
    margin: 10px 0 0;
}
.members li {
    background: #f5f9fa;
    padding: 7px 12px;
    border-radius: 6px;
}
.members summary > * {
    display: inline-block;
    margin-right: 10px;
}
.pid {
    color: #405c68;
    font-weight: 400;
}
summary {
    cursor: pointer;
    color: var(--admin-accent);
    font-weight: 600;
}
form {
    border-top: 1px solid var(--admin-border);
    margin-top: 12px;
    padding-top: 10px;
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
    .policy label:first-child {
        grid-column: 1/-1;
    }
    .timestamp {
        margin-left: 0;
    }
}
@container (max-width:300px) {
    .inputs {
        grid-template-columns: minmax(0, 1fr);
    }
}
@container (max-width:390px) {
    .body,
    header {
        padding: 10px 12px;
    }
}
</style>
