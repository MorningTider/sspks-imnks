<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
    saveWorkerPool,
    type WorkerPool,
    type WorkerPoolPolicy,
    type PoolMember,
} from "../api/buildEnvironment";
import {
    capacity,
    percent,
    poolOffline,
    shortWorkerName,
} from "../utils/workerResources";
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
    if (!props.pool.enabled.includes(member.name))
        return member.pid != null || member.busy ? "正在排空" : "销毁中";
    if (member.pid == null) return "启动中";
    return member.busy ? "执行中" : "运行中 · 空闲";
}

const modeNames = { FIXED: "固定数量", AUTO: "自动扩缩容", DRAIN: "维护排空" };
const saved = ref(props.pool.policy);
const draft = ref({ ...saved.value });
const saving = ref(false);
const message = ref("");
const error = ref("");
const conflict = computed(
    () => props.pool.policy.revision > saved.value.revision,
);
const fields = computed(() => {
    const capacity = props.pool.capacity;
    if (draft.value.mode === "DRAIN") return [];
    if (draft.value.mode === "FIXED")
        return [["fixed", "目标实例数", 0, capacity]] as const;
    return [
        ["minimum", "常驻实例数", 0, capacity],
        ["maximum", "最大实例数", 1, capacity],
        ["scaleUpSeconds", "扩容等待（秒）", 5, 3600],
        ["idleSeconds", "空闲回收（秒）", 30, 86400],
        ["cooldownSeconds", "调整冷却（秒）", 5, 3600],
    ] as const;
});
const dirty = computed(
    () =>
        draft.value.mode !== saved.value.mode ||
        fields.value.some(([key]) => draft.value[key] !== saved.value[key]),
);
const invalid = computed(() => {
    for (const [key, label, min, max] of fields.value) {
        const value = draft.value[key];
        if (!Number.isInteger(value) || value < min || value > max)
            return label + "须为 " + min + " 到 " + max + " 的整数。";
    }
    if (
        draft.value.mode === "AUTO" &&
        draft.value.minimum > draft.value.maximum
    )
        return "常驻实例数不能超过最大实例数。";
    return "";
});
function clearFeedback() {
    message.value = "";
    error.value = "";
}
function reset() {
    if (conflict.value) saved.value = props.pool.policy;
    draft.value = { ...saved.value };
    clearFeedback();
}
// 刷新进程快照不改动本地草稿。修订冲突时由操作人决定何时重新载入。
watch([conflict, dirty, saving], () => {
    if (conflict.value && !dirty.value && !saving.value) reset();
});

async function save() {
    if (
        saving.value ||
        stale.value ||
        conflict.value ||
        !dirty.value ||
        invalid.value
    )
        return;
    saving.value = true;
    clearFeedback();
    try {
        const policy = { ...saved.value, mode: draft.value.mode };
        for (const [key] of fields.value) policy[key] = draft.value[key];
        const result = await saveWorkerPool(props.pool.pool, policy);
        if (!result)
            throw new Error("未收到已保存的实例策略。请刷新节点核对。");
        saved.value = result;
        reset();
        message.value =
            "已保存修订 " + result.revision + "，主机将在下次同步时应用。";
        emit("saved");
    } catch (e) {
        error.value = e instanceof Error ? e.message : "无法保存实例策略。";
    } finally {
        saving.value = false;
    }
}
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
                                        stale,
                                }"
                                >{{ memberState(member) }}</span
                            >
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
            <form @submit.prevent="save" @input="clearFeedback">
                <fieldset
                    :disabled="saving || stale"
                    :class="{ auto: draft.mode === 'AUTO' }"
                >
                    <label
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
                    <label v-for="[key, label, min, max] in fields" :key="key"
                        >{{ label }}
                        <input
                            v-model.number="draft[key]"
                            type="number"
                            required
                            :min="min"
                            :max="max"
                        />
                    </label>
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
                        >按排队任务和主机资源增减实例，无需预注册。常驻实例数设为
                        0
                        时，空闲后可回收全部执行进程。并发额度单独设置。</template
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
                    缩容时先停止接单，等待任务结束后注销凭证、回收实例目录，保留共享缓存和产物。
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
                <summary>最近变更 · {{ pool.events.length }}</summary>
                <p v-if="!pool.events.length">暂无实例变更记录。</p>
                <div v-for="(event, index) in pool.events" :key="index">
                    <PlatformDateTime :value="event.at" />
                    <strong>{{ event.action }}</strong>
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
fieldset,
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
fieldset {
    min-width: 0;
    margin: 14px 0 0;
    padding: 0;
    border: 0;
    gap: 10px 12px;
    align-items: end;
}
fieldset.auto {
    display: grid;
    grid-template-columns: repeat(6, minmax(0, 1fr));
}
.auto .actions {
    grid-column: 1 / -1;
}
label {
    display: grid;
    flex: 0 1 9rem;
    gap: 4px;
    min-width: 0;
    font-size: 14px;
}
label:first-child {
    flex-basis: 11rem;
}
label :is(input, select) {
    line-height: 1.35;
    height: 40px;
}
.actions {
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
@container (max-width:930px) {
    fieldset.auto {
        grid-template-columns: repeat(3, minmax(0, 1fr));
    }
}
@container (max-width:620px) {
    fieldset.auto {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .timestamp {
        margin-left: 0;
    }
    label,
    label:first-child {
        flex: 1 1 45%;
    }
    .actions {
        flex-basis: 100%;
    }
}
@container (max-width:390px) {
    fieldset.auto {
        grid-template-columns: minmax(0, 1fr);
    }
    .body,
    header {
        padding: 10px 12px;
    }
    label,
    label:first-child {
        flex-basis: 100%;
    }
}
</style>
