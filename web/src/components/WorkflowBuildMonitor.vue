<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import { indexBuildLog, nextLogError } from "../utils/buildLog";
import PlatformDateTime from "./PlatformDateTime.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import BuildTraceDetails from "./BuildTraceDetails.vue";
import TraceCode from "./TraceCode.vue";
import { buildStates, phaseLabel } from "../utils/buildDisplay";
import { formatElapsedTime } from "../utils/dateTime";
import {
    buildLogArchiveUrl,
    getBuildProgress,
    listBuildLogs,
    listBuildPhases,
    listRecipeRepairs,
    readBuildLogArchive,
    type BuildProgress,
    type BuildTask,
    type BuildState,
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
const showContext = ref(false);
const wrapLogs = ref(true);
const reader = ref<HTMLDialogElement>();
const expanded = ref(false);
const code = ref<InstanceType<typeof TraceCode>>();
const searchInput = ref<HTMLInputElement>();
const focusedError = ref<number>();
const pausedText = ref<string>();
const live = computed(() => active.value && !attempt.value);
const following = computed(
    () => live.value && pausedText.value === undefined && !query.value,
);

const archive = ref<string>();
const archiveError = ref("");
const loadingArchive = ref(false);
let archiveRequest: AbortController | undefined;
const logPage = ref<number>();
const linesPerPage = 200;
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
const showingCurrentAttempt = computed(
    () =>
        !attempt.value ||
        (!active.value && attempt.value === attemptIds.value[0]),
);
function statusForAttempt(id: string): BuildState | undefined {
    const attemptStages = phases.value.filter((item) => item.attemptId === id);
    if (attemptStages.some((item) => item.state === "FAILED")) return "FAILED";
    if (!active.value && id === attemptIds.value[0]) return task.value?.state;
    return attemptStages.at(-1)?.state ?? undefined;
}
const selectedStatus = computed(() =>
    attempt.value ? statusForAttempt(attempt.value) : task.value?.state,
);
const selectedFailure = computed(
    () =>
        attemptPhases.value.find((item) => item.state === "FAILED") ??
        (showingCurrentAttempt.value
            ? attemptPhases.value.find(
                  (item) => item.stage === task.value?.failureStage,
              )
            : undefined),
);
const queueTime = computed(() => {
    if (attempt.value && attemptPhases.value[0]?.queueMillis != null)
        return attemptPhases.value[0].queueMillis;
    if (!showingCurrentAttempt.value) return null;
    if (task.value?.state === "QUEUED") {
        const queued = Date.parse(task.value.queuedAt);
        return Number.isNaN(queued) ? null : Math.max(0, Date.now() - queued);
    }
    return progress.value?.claim?.queueMillis;
});
const preview = computed(() =>
    phase.value
        ? (selectedLog.value?.phaseOutputs?.[phase.value] ?? "")
        : !attempt.value && active.value
          ? (pausedText.value ?? progress.value?.logTail ?? "")
          : selectedLog.value?.output ||
            Object.values(selectedLog.value?.phaseOutputs ?? {}).join("\n"),
);
const readingArchive = computed(() => archive.value !== undefined);
const text = computed(() => {
    if (archive.value === undefined) return preview.value;
    if (!phase.value) return archive.value;
    const lines: string[] = [];
    let inPhase = false;
    for (const line of archive.value.split("\n")) {
        const header = /^--- ([a-z0-9-]+) \(\d+ ms\) ---\s*$/.exec(line);
        if (header) inPhase = header[1] === phase.value;
        if (inPhase) lines.push(line);
    }
    return lines.join("\n");
});
const logIndex = computed(() =>
    indexBuildLog(text.value, query.value, showContext.value),
);
const logLines = computed(() => logIndex.value.matches);
const errors = computed(() => logIndex.value.errors);
const errorPosition = computed(() =>
    focusedError.value == null
        ? 0
        : errors.value.indexOf(focusedError.value) + 1,
);
const currentErrorLine = computed(() =>
    focusedError.value == null
        ? undefined
        : logLines.value[focusedError.value] + 1,
);
const pageCount = computed(() =>
    Math.ceil(logLines.value.length / linesPerPage),
);
const pageIndex = computed(() =>
    Math.max(
        0,
        Math.min(
            logPage.value ??
                (readingArchive.value || query.value ? 0 : pageCount.value - 1),
            pageCount.value - 1,
        ),
    ),
);
const pageLines = computed(() => {
    const offset = pageIndex.value * linesPerPage;
    return logLines.value.slice(offset, offset + linesPerPage);
});
const lineNumbers = computed(() => pageLines.value.map((i) => i + 1));
const output = computed(() =>
    pageLines.value.map((i) => logIndex.value.lines[i]).join("\n"),
);

async function toggleReader() {
    if (expanded.value) {
        reader.value?.close();
        expanded.value = false;
    } else {
        expanded.value = true;
        await nextTick();
        reader.value?.showModal();
    }
    await nextTick();
    if (following.value) code.value?.moveTo("bottom");
    else if (currentErrorLine.value != null)
        code.value?.moveTo(currentErrorLine.value);
}

function pause() {
    if (live.value && pausedText.value === undefined)
        pausedText.value = preview.value;
}

function onScroll(event: Event) {
    if (!following.value) return;
    const el = event.target as HTMLElement;
    if (el.scrollTop + el.clientHeight < el.scrollHeight - 16) pause();
}

function changePage(page: number) {
    pause();
    focusedError.value = undefined;
    logPage.value = page;
    void nextTick(() => code.value?.moveTo("top"));
}

function jumpToEnd() {
    focusedError.value = undefined;
    logPage.value = pageCount.value - 1;
    void nextTick(() => code.value?.moveTo("bottom"));
}

function resume() {
    query.value = "";
    logPage.value = undefined;
    focusedError.value = undefined;
    pausedText.value = undefined;
    void nextTick(() => code.value?.moveTo("bottom"));
}

function jumpError(direction: -1 | 1) {
    const index = nextLogError(errors.value, focusedError.value, direction);
    if (index === undefined) return;
    pause();
    focusedError.value = index;
    logPage.value = Math.floor(index / linesPerPage);
    void nextTick(() => {
        if (currentErrorLine.value != null)
            code.value?.moveTo(currentErrorLine.value);
    });
}

function readerKey(event: KeyboardEvent) {
    if (event.key === "Escape") {
        event.preventDefault();
        void toggleReader();
        return;
    }
    if (
        (event.metaKey || event.ctrlKey) &&
        event.key.toLowerCase() === "f" &&
        searchInput.value
    ) {
        event.preventDefault();
        searchInput.value.focus();
        searchInput.value.select();
    }
}

watch(
    output,
    () => {
        if (following.value) code.value?.moveTo("bottom");
    },
    { flush: "post" },
);
const previewTruncated = computed(
    () =>
        !readingArchive.value &&
        preview.value?.includes("[Earlier build output omitted]"),
);
const archiveTruncated = computed(() =>
    archive.value?.includes("[Log archive reached"),
);
const logMode = computed(() =>
    readingArchive.value
        ? "归档日志"
        : !attempt.value && active.value
          ? following.value
              ? "实时日志"
              : "已暂停滚动"
          : previewTruncated.value
            ? "日志尾部"
            : "日志预览",
);
watch([phase, query, archive, showContext], () => {
    focusedError.value = undefined;
    if (query.value) pause();
    logPage.value = undefined;
    void nextTick(() => code.value?.moveTo(following.value ? "bottom" : "top"));
});
watch(attempt, () => {
    pausedText.value = undefined;
    focusedError.value = undefined;
    archiveRequest?.abort();
    archiveRequest = undefined;
    archive.value = undefined;
    archiveError.value = "";
    loadingArchive.value = false;
    logPage.value = undefined;
    if (
        !query.value &&
        selectedStatus.value === "FAILED" &&
        errors.value.length
    ) {
        jumpError(1);
    }
});

async function openArchive() {
    const request = new AbortController();
    archiveRequest = request;
    archiveError.value = "";
    loadingArchive.value = true;
    try {
        const contents = await readBuildLogArchive(
            props.buildId,
            attempt.value,
            request.signal,
        );
        if (!request.signal.aborted) archive.value = contents;
    } catch (failure) {
        if (!request.signal.aborted)
            archiveError.value =
                failure instanceof Error
                    ? failure.message
                    : "无法读取日志归档。";
    } finally {
        if (archiveRequest === request) loadingArchive.value = false;
    }
}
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
    archiveRequest?.abort();
    clearInterval(timer);
});
</script>

<template>
    <section class="build-monitor" aria-label="构建日志监控">
        <dialog
            ref="reader"
            class="log-reader"
            aria-label="全屏构建日志"
            @cancel.prevent="toggleReader"
            @keydown="readerKey"
        ></dialog>
        <Teleport :to="reader ?? 'body'" :disabled="!expanded">
            <div class="log-panel" :class="{ expanded }">
                <header class="monitor-heading">
                    <div class="log-title">
                        <h4 v-if="!detailed || expanded">构建日志</h4>
                        <code v-if="expanded" :title="buildId">{{
                            buildId.slice(0, 8)
                        }}</code>
                        <span
                            v-if="selectedStatus"
                            class="attempt-status"
                            :data-state="selectedStatus"
                            >{{ buildStates[selectedStatus] }}</span
                        >
                        <span
                            v-if="!attempt && active && currentPhase"
                            class="log-caption"
                        >
                            {{ currentPhase }}
                        </span>
                    </div>
                    <div class="log-title">
                        <button
                            v-if="!detailed || active || expanded"
                            type="button"
                            class="secondary quiet-action"
                            @click="toggleReader"
                        >
                            {{ expanded ? "退出全屏" : "全屏日志" }}
                        </button>
                        <button
                            v-if="!detailed && !expanded"
                            type="button"
                            class="secondary quiet-action"
                            @click="openDetails"
                        >
                            构建详情
                        </button>
                        <button
                            v-else-if="detailed"
                            type="button"
                            class="secondary quiet-action"
                            :disabled="busy"
                            @click="refreshLogs"
                        >
                            刷新日志
                        </button>
                    </div>
                </header>
                <p v-if="error" class="error" role="alert">{{ error }}</p>
                <p v-if="!task && busy" role="status">正在读取构建进度…</p>
                <div class="reader-tools">
                    <div
                        v-if="(!detailed || expanded) && attemptIds.length"
                        class="log-filters"
                    >
                        <label>
                            构建尝试
                            <select v-model="attempt" @change="phase = ''">
                                <option v-if="active" value="">
                                    当前尝试 · 实时日志
                                </option>
                                <option
                                    v-for="(id, index) in attemptIds"
                                    :key="id"
                                    :value="id"
                                >
                                    尝试 {{ attemptIds.length - index }} ·
                                    {{ id.slice(0, 8) }}
                                </option>
                            </select>
                        </label>
                        <label v-if="attemptPhases.length">
                            构建阶段
                            <select v-model="phase">
                                <option value="">全部阶段</option>
                                <option
                                    v-for="item in attemptPhases"
                                    :key="item.stage"
                                    :value="item.stage"
                                >
                                    {{ item.name ?? phaseLabel(item.stage)
                                    }}{{
                                        item.state === "FAILED" ? " · 失败" : ""
                                    }}
                                </option>
                            </select>
                        </label>
                    </div>
                    <div
                        v-if="text && (!detailed || active || expanded)"
                        class="log-search"
                    >
                        <label>
                            搜索日志
                            <input
                                ref="searchInput"
                                v-model.trim="query"
                                :placeholder="
                                    readingArchive
                                        ? '搜索归档内容'
                                        : live
                                          ? '搜索实时输出'
                                          : '搜索预览内容'
                                "
                                type="search"
                                aria-label="搜索构建日志"
                            />
                        </label>
                        <label class="log-wrap">
                            <input v-model="wrapLogs" type="checkbox" />
                            自动换行
                        </label>
                        <label v-if="query" class="log-wrap">
                            <input v-model="showContext" type="checkbox" />
                            显示前后 3 行
                        </label>
                    </div>
                </div>
                <div v-if="!detailed || active || expanded" class="log-viewer">
                    <p v-if="archiveError" class="error" role="alert">
                        {{ archiveError }}
                    </p>
                    <div class="log-console">
                        <div
                            v-if="
                                errors.length ||
                                (selectedFailure &&
                                    (!phase || selectedFailure.stage === phase))
                            "
                            class="error-nav"
                        >
                            <strong
                                v-if="
                                    selectedFailure &&
                                    (!phase || selectedFailure.stage === phase)
                                "
                                >{{
                                    selectedFailure.name ??
                                    phaseLabel(selectedFailure.stage)
                                }}失败</strong
                            >
                            <span v-if="errors.length"
                                >疑似报错
                                {{ errorPosition ? errorPosition + " / " : ""
                                }}{{ errors.length }} 行</span
                            >
                            <button
                                v-if="errors.length > 1 && errorPosition"
                                type="button"
                                @click="jumpError(-1)"
                            >
                                上一处
                            </button>
                            <button
                                v-if="errors.length"
                                type="button"
                                @click="jumpError(1)"
                            >
                                {{
                                    errorPosition && errors.length > 1
                                        ? "下一处"
                                        : "定位报错"
                                }}
                            </button>
                        </div>
                        <div class="console-bar">
                            <div class="console-status" aria-live="polite">
                                <strong>{{ logMode }}</strong>
                                <span v-if="text"
                                    >{{ query ? "匹配 " : ""
                                    }}{{ logIndex.count }} 行</span
                                >
                            </div>
                            <div class="console-actions">
                                <button
                                    v-if="live && text"
                                    type="button"
                                    @click="following ? pause() : resume()"
                                >
                                    {{ following ? "暂停滚动" : "跟随最新" }}
                                </button>
                                <button
                                    v-if="logLines.length"
                                    type="button"
                                    @click="changePage(0)"
                                >
                                    首行
                                </button>
                                <button
                                    v-if="logLines.length && !following"
                                    type="button"
                                    @click="jumpToEnd"
                                >
                                    末行
                                </button>
                                <button
                                    v-if="
                                        (!detailed || expanded) &&
                                        selectedLog?.archiveAvailable
                                    "
                                    type="button"
                                    :disabled="loadingArchive"
                                    @click="
                                        readingArchive
                                            ? (archive = undefined)
                                            : openArchive()
                                    "
                                >
                                    {{
                                        loadingArchive
                                            ? "读取日志中…"
                                            : readingArchive
                                              ? "返回预览"
                                              : "查看完整日志"
                                    }}
                                </button>
                                <a
                                    v-if="
                                        (!detailed || expanded) &&
                                        selectedLog?.archiveAvailable
                                    "
                                    :href="buildLogArchiveUrl(buildId, attempt)"
                                    aria-label="下载完整日志"
                                    >下载 .gz</a
                                >
                                <button
                                    v-if="
                                        active || error || (progress && !text)
                                    "
                                    type="button"
                                    :disabled="busy"
                                    @click="refreshLogs"
                                >
                                    刷新日志
                                </button>
                            </div>
                        </div>
                        <TraceCode
                            v-if="logLines.length"
                            ref="code"
                            :key="attempt + '/' + phase + '/' + pageIndex"
                            :text="output"
                            :line-numbers="lineNumbers"
                            :highlighted="currentErrorLine"
                            :search="query"
                            @scroll="onScroll"
                            :wrap="wrapLogs"
                            label="构建日志"
                        />
                        <p v-else class="log-empty">
                            {{
                                query && text
                                    ? "没有匹配的日志行。"
                                    : active
                                      ? "等待 Worker 上报日志…"
                                      : "当前阶段没有日志。"
                            }}
                        </p>
                    </div>
                    <div
                        v-if="pageCount > 1"
                        class="log-pagination"
                        aria-label="日志分页"
                    >
                        <span>第 {{ pageIndex + 1 }} / {{ pageCount }} 页</span>
                        <button
                            type="button"
                            class="secondary quiet-action"
                            :disabled="pageIndex === 0"
                            @click="changePage(pageIndex - 1)"
                        >
                            上一页
                        </button>
                        <button
                            type="button"
                            class="secondary quiet-action"
                            :disabled="pageIndex + 1 >= pageCount"
                            @click="changePage(pageIndex + 1)"
                        >
                            下一页
                        </button>
                    </div>
                    <p
                        v-if="
                            previewTruncated && !selectedLog?.archiveAvailable
                        "
                        class="log-caption"
                    >
                        此尝试仅保留日志尾部。
                    </p>
                    <p v-if="archiveTruncated" class="log-caption">
                        归档已达 8 MiB 上限，后续输出请查看 Worker 日志。
                    </p>
                </div>
            </div>
        </Teleport>
        <details
            v-if="!detailed && attemptPhases.length"
            class="monitor-disclosure"
        >
            <summary>构建阶段耗时</summary>
            <dl class="duration-list">
                <div
                    v-for="item in attemptPhases"
                    :key="item.attemptId + '/' + item.position"
                >
                    <dt>{{ item.name ?? phaseLabel(item.stage) }}</dt>
                    <dd>
                        {{
                            item.durationMillis == null
                                ? "未记录"
                                : formatElapsedTime(item.durationMillis)
                        }}
                        <span
                            v-if="item.state === 'FAILED'"
                            class="duration-failed"
                            >失败</span
                        >
                    </dd>
                </div>
            </dl>
        </details>
        <details v-if="task" class="monitor-disclosure" :open="detailed">
            <summary>任务信息</summary>
            <dl class="monitor-fields">
                <dt>任务 ID</dt>
                <dd>
                    <code>{{ buildId }}</code>
                </dd>
                <template v-if="attempt">
                    <dt>尝试 ID</dt>
                    <dd>
                        <code>{{ attempt }}</code>
                    </dd>
                </template>
                <template v-if="showingCurrentAttempt">
                    <dt>入队时间</dt>
                    <dd><PlatformDateTime :value="task.queuedAt" /></dd>
                    <template v-if="progress?.claim">
                        <template v-if="progress.claim.workerName">
                            <dt>执行节点</dt>
                            <dd>{{ progress.claim.workerName }}</dd>
                            <dt>自动化策略</dt>
                            <dd>
                                {{
                                    progress.claim.policyRevision
                                        ? "修订 " +
                                          progress.claim.policyRevision
                                        : "部署初始值"
                                }}
                            </dd>
                            <dt>构建时限</dt>
                            <dd>{{ progress.claim.buildSeconds }} 秒</dd>
                            <dt>最晚交付</dt>
                            <dd>
                                <PlatformDateTime
                                    :value="progress.claim.hardUntil"
                                />
                            </dd>
                            <dt v-if="progress.claim.gitPolicy">取源配置</dt>
                            <dd v-if="progress.claim.gitPolicy">
                                <details>
                                    <summary>领取时快照</summary>
                                    <code>{{ progress.claim.gitPolicy }}</code>
                                </details>
                            </dd>
                        </template>
                        <dt>Worker 领取</dt>
                        <dd>
                            <PlatformDateTime
                                :value="progress.claim.claimedAt"
                            />
                        </dd>
                    </template>
                </template>
                <template v-if="queueTime != null">
                    <dt>Worker 排队耗时</dt>
                    <dd>{{ formatElapsedTime(queueTime) }}</dd>
                </template>
                <template v-if="showingCurrentAttempt && task.heartbeatAt">
                    <dt>最近心跳</dt>
                    <dd><PlatformDateTime :value="task.heartbeatAt" /></dd>
                </template>
                <template
                    v-if="
                        selectedFailure ||
                        (showingCurrentAttempt && task.failureStage)
                    "
                >
                    <dt>失败阶段</dt>
                    <dd>
                        {{
                            selectedFailure?.name ??
                            phaseLabel(
                                selectedFailure?.stage ??
                                    task.failureStage ??
                                    "",
                            )
                        }}
                    </dd>
                </template>
            </dl>
        </details>
        <BuildTraceDetails
            v-if="detailed && task"
            :task="task"
            :phases="phases"
            :logs="logs"
            :repair-history="repairHistory"
            :loading="busy && !attemptIds.length"
            :active="active"
        />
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
                <TraceCode
                    v-if="active && progress?.logTail"
                    :text="progress.logTail"
                    label="实时日志"
                />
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
.log-reader {
    width: calc(100vw - 32px);
    height: calc(100dvh - 32px);
    max-width: none;
    max-height: none;
    box-sizing: border-box;
    border: 0;
    border-radius: 12px;
    padding: clamp(12px, 2vw, 22px);
    color: #173642;
}
.log-reader::backdrop {
    background: rgb(6 31 45 / 65%);
}
.log-panel {
    display: flex;
    flex-direction: column;
    gap: 10px;
    min-width: 0;
    container-type: inline-size;
}
.log-panel.expanded {
    height: 100%;
}
.expanded .log-viewer,
.expanded .log-console {
    flex: 1;
    min-height: 12rem;
    display: flex;
    flex-direction: column;
}
.expanded .log-console :deep(.trace-code) {
    flex: 1;
    max-height: none;
}
.reader-tools {
    display: grid;
    gap: 8px;
}
.reader-tools:empty {
    display: none;
}
@container (min-width: 670px) {
    .reader-tools:has(.log-filters):has(.log-search) {
        grid-template-columns: minmax(0, 1.25fr) minmax(0, 1fr);
        align-items: end;
    }
}
.error-nav {
    display: flex;
    flex-wrap: wrap;
    gap: 6px 10px;
    align-items: center;
    background: #482e38;
    color: #ffd6d7;
    padding: 6px 10px;
    font-size: 0.82rem;
}
.error-nav button {
    min-height: 26px;
    padding: 2px 6px;
    color: #fff;
    background: transparent;
    border: 1px solid #bd858d;
    font: inherit;
    border-radius: 4px;
}
.error-nav strong {
    overflow-wrap: anywhere;
}
.build-monitor,
.log-viewer {
    display: grid;
    min-width: 0;
    gap: 10px;
}
.build-monitor h4,
.build-monitor p,
.monitor-fields,
.duration-list {
    margin: 0;
}
.monitor-heading,
.log-title,
.console-bar,
.console-status,
.console-actions,
.log-pagination {
    display: flex;
    flex-wrap: wrap;
    gap: 6px 10px;
    align-items: center;
}
.monitor-heading,
.console-bar {
    margin: 0;
    justify-content: space-between;
}
.log-title h4 {
    font-size: 1rem;
}
.quiet-action {
    min-height: 32px;
    padding: 4px 9px;
    font-size: 0.82rem;
}
.attempt-status {
    border-radius: 999px;
    padding: 2px 8px;
    background: #eaf0f4;
    color: #355971;
    font-size: 0.8rem;
    font-weight: 600;
}
.attempt-status[data-state="SUCCEEDED"] {
    background: #e7f3ed;
    color: #21563a;
}
.attempt-status:is([data-state="FAILED"], [data-state="TIMED_OUT"]) {
    background: #f8e8e7;
    color: #952d2d;
}
.log-filters {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 9rem), 1fr));
    gap: 8px;
}
.log-search {
    display: flex;
    align-items: end;
    gap: 8px 12px;
    flex-wrap: wrap;
}
.log-filters label,
.log-search label {
    display: grid;
    min-width: 0;
    gap: 4px;
    font-size: 0.84rem;
    color: #435f69;
}
.log-filters select,
.log-search input[type="search"] {
    min-width: 0;
    width: 100%;
    min-height: 34px;
    box-sizing: border-box;
    border: 1px solid #bfd3d9;
    border-radius: 6px;
    padding: 5px 8px;
    font: inherit;
    color: #173642;
}
.log-search label:first-child {
    flex: 1 1 11rem;
}
.log-search .log-wrap {
    display: flex;
    align-items: center;
    margin-block-end: 6px;
    white-space: nowrap;
}
.log-console {
    min-width: 0;
    overflow: hidden;
    border: 1px solid #385266;
    border-radius: 8px;
    background: #16303e;
    color: #edf5fa;
}
.console-bar {
    background: #233e4c;
    padding: 6px 9px;
    border-bottom: 1px solid #3f5968;
    font-size: 0.79rem;
}
.console-status span {
    color: #bed3dc;
    font-variant-numeric: tabular-nums;
}
.console-actions :is(button, a) {
    min-height: 0;
    background: transparent;
    border: 0;
    padding: 3px 0;
    color: #b2e9e4;
    font: inherit;
    font-weight: 600;
}
.console-actions :is(button, a):is(:hover, :focus-visible) {
    color: #fff;
    text-decoration: underline;
}
.console-actions button:disabled {
    opacity: 0.7;
}
.log-console :deep(.trace-code) {
    border: 0;
    border-radius: 0;
    min-height: 6rem;
}
.log-empty {
    min-height: 4rem;
    padding: 10px;
    color: #bed3dc;
    font-size: 0.84rem;
}
.log-pagination {
    justify-content: end;
}
.log-caption,
.log-pagination span {
    color: #526675;
    font-size: 0.82rem;
}
.monitor-disclosure {
    padding: 8px 10px;
    border: 1px solid #d4e3e7;
    border-radius: 7px;
    background: #f7fafb;
    font-size: 0.85rem;
}
.monitor-disclosure summary {
    cursor: pointer;
    font-weight: 600;
}
.monitor-disclosure[open] summary {
    margin-bottom: 8px;
}
.duration-list > div {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: baseline;
    gap: 8px 12px;
    padding: 6px 0;
}
.duration-list > div + div {
    border-top: 1px solid #dbe7ea;
}
.duration-list dt {
    overflow-wrap: anywhere;
}
.duration-list dd {
    margin: 0;
    text-align: end;
    white-space: nowrap;
    font-variant-numeric: tabular-nums;
}
.duration-failed {
    color: var(--danger, #9c2727);
    margin-inline-start: 4px;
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
</style>
