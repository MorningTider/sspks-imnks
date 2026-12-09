<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import BuildTraceDetails from "./BuildTraceDetails.vue";
import { buildStates, phaseLabel } from "../utils/buildDisplay";
import { formatElapsedTime } from "../utils/dateTime";
import {
    buildLogArchiveUrl,
    getBuildProgress,
    listBuildLogs,
    listBuildPhases,
    listRecipeRepairs,
    type BuildProgress,
    type BuildTask,
    type RecipeRepairRecord,
    type BuildAttemptLog,
    type BuildAttemptPhase,
} from "../api/buildTasks";

const props = defineProps<{
    buildId: string;
    initialTask?: BuildTask;
    detailed?: boolean;
}>();
const emit = defineEmits<{ settled: [] }>();
const detailsOpen = ref(false);
const repairHistory = ref<RecipeRepairRecord[]>([]);
const progress = ref<BuildProgress>();
const phases = ref<BuildAttemptPhase[]>([]);
const logs = ref<BuildAttemptLog[]>([]);
const attempt = ref("");
const phase = ref("");
const query = ref("");
const error = ref("");
const busy = ref(false);
const task = computed(() => progress.value?.task ?? props.initialTask);
const active = computed(
    () =>
        !task.value ||
        ["QUEUED", "RUNNING", "CANCELLING"].includes(task.value.state),
);
const currentPhase = computed(
    () =>
        progress.value?.phaseName ??
        (progress.value?.phase ? phaseLabel(progress.value.phase) : ""),
);
const attemptIds = computed(() => [
    ...new Set([
        ...phases.value.map((item) => item.attemptId),
        ...logs.value.map((item) => item.attemptId),
    ]),
]);
const selectedLog = computed(() =>
    logs.value.find((item) => item.attemptId === attempt.value),
);
const attemptPhases = computed(() =>
    phases.value.filter((item) => item.attemptId === attempt.value),
);
const durationPhases = computed(() => {
    const chosen = attempt.value || (!active.value ? attemptIds.value[0] : "");
    return phases.value.filter(
        (item) => item.attemptId === chosen && item.durationMillis != null,
    );
});
const queueTime = computed(() => {
    if (attempt.value && attemptPhases.value[0]?.queueMillis != null)
        return attemptPhases.value[0].queueMillis;
    if (attempt.value && attempt.value !== attemptIds.value[0]) return null;
    if (task.value?.state === "QUEUED") {
        const queued = Date.parse(task.value.queuedAt);
        return Number.isNaN(queued) ? null : Math.max(0, Date.now() - queued);
    }
    return !attempt.value ? progress.value?.claim?.queueMillis : null;
});
const text = computed(() =>
    phase.value
        ? (selectedLog.value?.phaseOutputs?.[phase.value] ?? "")
        : !attempt.value && active.value
          ? (progress.value?.logTail ?? "")
          : selectedLog.value?.output ||
            Object.values(selectedLog.value?.phaseOutputs ?? {}).join("\n"),
);
const output = computed(() =>
    query.value
        ? text.value
              .split("\n")
              .filter((line) =>
                  line.toLowerCase().includes(query.value.toLowerCase()),
              )
              .join("\n")
        : text.value,
);
let timer: ReturnType<typeof setInterval>;
let disposed = false;

async function refresh(includeHistory = false) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    const previous = task.value?.state;
    const wasActive = active.value;
    try {
        const current = await getBuildProgress(props.buildId);
        if (!disposed && current) progress.value = current;
    } catch (failure) {
        if (!disposed) {
            error.value =
                failure instanceof Error
                    ? failure.message
                    : "无法读取构建进度。";
        }
    }
    try {
        if (!disposed && (includeHistory || previous !== task.value?.state)) {
            const [stages, records, repairs] = await Promise.allSettled([
                listBuildPhases(props.buildId),
                listBuildLogs(props.buildId),
                task.value?.pipelineRevisionId
                    ? listRecipeRepairs(task.value.projectId, props.buildId)
                    : Promise.resolve([]),
            ]);
            if (disposed) return;
            if (stages.status === "fulfilled")
                phases.value = stages.value ?? [];
            if (records.status === "fulfilled")
                logs.value = records.value ?? [];
            if (repairs.status === "fulfilled")
                repairHistory.value = repairs.value ?? [];
            const unavailable = [
                stages.status === "rejected" && "阶段时间线",
                records.status === "rejected" && "构建日志",
                repairs.status === "rejected" && "AI 修复历史",
            ].filter(Boolean);
            if (unavailable.length)
                error.value = "无法读取" + unavailable.join("、") + "。";
            if (
                (!active.value && !attempt.value) ||
                (attempt.value && !attemptIds.value.includes(attempt.value))
            ) {
                attempt.value = active.value ? "" : (attemptIds.value[0] ?? "");
                phase.value = "";
            }
        }
    } finally {
        busy.value = false;
        if (!disposed && previous && wasActive && !active.value)
            emit("settled");
    }
}

function refreshLogs() {
    void refresh(true);
}

function openDetails() {
    detailsOpen.value = true;
}

onMounted(() => {
    refreshLogs();
    timer = setInterval(() => {
        if (active.value && document.visibilityState === "visible")
            void refresh();
    }, 5000);
});
onUnmounted(() => {
    disposed = true;
    clearInterval(timer);
});
</script>

<template>
    <section class="build-monitor" aria-label="构建日志监控">
        <div v-if="!detailed" class="monitor-heading">
            <h4>构建日志监控</h4>
            <button type="button" class="secondary" @click="openDetails">
                查看构建详情
            </button>
        </div>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="!task && busy" role="status">正在读取构建进度…</p>
        <dl v-if="task" class="monitor-fields">
            <dt>任务</dt>
            <dd>
                <code>{{ buildId }}</code>
            </dd>
            <dt>状态</dt>
            <dd>
                {{ buildStates[task.state]
                }}<span v-if="currentPhase"> · {{ currentPhase }}</span>
            </dd>
            <dt>入队时间</dt>
            <dd><PlatformDateTime :value="task.queuedAt" /></dd>
            <template v-if="progress?.claim">
                <dt>Worker 领取</dt>
                <dd><PlatformDateTime :value="progress.claim.claimedAt" /></dd>
            </template>
            <dt>Worker 排队耗时</dt>
            <dd>{{ formatElapsedTime(queueTime) }}</dd>
            <template v-if="task.heartbeatAt">
                <dt>最近心跳</dt>
                <dd><PlatformDateTime :value="task.heartbeatAt" /></dd>
            </template>
            <template v-if="task.failureStage">
                <dt>失败阶段</dt>
                <dd>{{ phaseLabel(task.failureStage) }}</dd>
            </template>
        </dl>
        <section
            v-if="durationPhases.length"
            class="build-duration-panel"
            aria-label="构建阶段耗时"
        >
            <h5>构建阶段耗时</h5>
            <dl class="monitor-fields">
                <template
                    v-for="item in durationPhases"
                    :key="item.attemptId + '/' + item.position"
                >
                    <dt>{{ item.name || phaseLabel(item.stage) }}</dt>
                    <dd>
                        {{ formatElapsedTime(item.durationMillis)
                        }}<span v-if="item.state === 'FAILED'"> · 失败</span>
                    </dd>
                </template>
            </dl>
        </section>
        <div class="monitor-actions">
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="refreshLogs"
            >
                刷新日志
            </button>
            <a
                v-if="!detailed && selectedLog?.archiveAvailable"
                class="button-link secondary"
                :href="buildLogArchiveUrl(buildId, attempt)"
                >下载完整日志</a
            >
        </div>
        <BuildTraceDetails
            v-if="detailed && task"
            :task="task"
            :phases="phases"
            :logs="logs"
            :repair-history="repairHistory"
            :loading="busy && !attemptIds.length"
            :active="active"
        />
        <template v-if="!detailed || active">
            <label v-if="!detailed && attemptIds.length"
                >构建尝试
                <select v-model="attempt" @change="phase = ''">
                    <option v-if="active" value="">当前尝试 · 实时日志</option>
                    <option
                        v-for="(attemptId, index) in attemptIds"
                        :key="attemptId"
                        :value="attemptId"
                    >
                        尝试 {{ attemptIds.length - index }} ·
                        {{ attemptId.slice(0, 8) }}
                    </option>
                </select>
            </label>
            <label v-if="!detailed && attemptPhases.length"
                >构建阶段
                <select v-model="phase">
                    <option value="">全部阶段</option>
                    <option
                        v-for="item in attemptPhases"
                        :key="item.stage"
                        :value="item.stage"
                    >
                        {{ item.name ?? phaseLabel(item.stage)
                        }}{{
                            item.durationMillis == null
                                ? ""
                                : " · " +
                                  (item.durationMillis / 1000).toFixed(1) +
                                  " 秒"
                        }}{{ item.state === "FAILED" ? " · 失败" : "" }}
                    </option>
                </select>
            </label>
            <label v-if="text"
                >过滤日志行 <input v-model.trim="query" type="search"
            /></label>
            <pre v-if="output" class="monitor-output" tabindex="0">{{
                output
            }}</pre>
            <p v-else-if="query && text">没有匹配的日志行。</p>
            <p v-else-if="progress">
                {{ active ? "等待 Worker 上报日志…" : "当前阶段没有日志。" }}
            </p>
        </template>
        <AdminFormDialog
            v-if="!detailed"
            v-model="detailsOpen"
            title="构建阶段时间线"
            wide
        >
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <p v-if="!task && busy" role="status">正在读取构建详情…</p>
            <template v-if="task">
                <p>
                    {{ buildStates[task.state]
                    }}<span v-if="currentPhase"> · {{ currentPhase }}</span>
                </p>
                <pre
                    v-if="active && progress?.logTail"
                    class="monitor-output"
                    aria-label="实时日志"
                    tabindex="0"
                    >{{ progress.logTail }}</pre>
                <BuildTraceDetails
                    :task="task"
                    :phases="phases"
                    :logs="logs"
                    :repair-history="repairHistory"
                    :loading="busy && !attemptIds.length"
                    :active="active"
                />
            </template>
        </AdminFormDialog>
    </section>
</template>

<style scoped>
.build-duration-panel {
    margin: 10px 0;
    padding: 10px 12px;
    background: #f3f8f8;
    border: 1px solid #d4e3e7;
    border-radius: 8px;
}
.build-duration-panel h5 {
    margin: 0 0 6px;
}
.build-monitor {
    display: grid;
    gap: 10px;
    border-top: 1px solid #d4deea;
    padding-top: 12px;
}
.build-monitor h4,
.build-monitor p,
.monitor-fields {
    margin: 0;
}
.monitor-fields {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    gap: 5px 12px;
}
.monitor-fields dd {
    margin: 0;
    overflow-wrap: anywhere;
}
.monitor-heading,
.monitor-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    align-items: center;
}
.monitor-heading {
    justify-content: space-between;
}
.monitor-output {
    margin: 0;
    max-height: 28rem;
    overflow: auto;
    background: #1c2935;
    color: #edf5fa;
    padding: 10px;
    border-radius: 7px;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
