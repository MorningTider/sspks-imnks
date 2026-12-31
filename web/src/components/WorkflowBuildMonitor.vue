<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import {
    cacheReport,
    diagnoseLog,
    indexBuildLog,
    nextLogError,
    preferredLogError,
    stageRange,
} from "../utils/buildLog";
import PlatformDateTime from "./PlatformDateTime.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import BuildTraceDetails from "./BuildTraceDetails.vue";
import TraceCode from "./TraceCode.vue";
import { buildStates, phaseLabel } from "../utils/buildDisplay";
import { formatElapsedTime } from "../utils/dateTime";
import {
    buildLogArchiveUrl,
    getBuildProgress,
    watchBuildOutput,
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
    initialAttemptId?: string;
    initialKeyword?: string;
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
const query = ref(props.initialKeyword ?? "");
const showContext = ref(!!props.initialKeyword);
let initialAttempt = props.initialAttemptId;
const copyStatus = ref("");
const wrapLogs = ref(true);
const reader = ref<HTMLDialogElement>();
const expanded = ref(false);
const code = ref<InstanceType<typeof TraceCode>>();
const searchInput = ref<HTMLInputElement>();
const focusedIndex = ref<number>();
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
defineExpose({ task });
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
const missingCurrentTrace = computed(() => {
    const tests = progress.value?.projectTests;
    return (
        !active.value &&
        !!tests?.stages.length &&
        tests.currentAttemptId === null
    );
});
const showingCurrentAttempt = computed(
    () =>
        !attempt.value ||
        (!active.value &&
            !missingCurrentTrace.value &&
            attempt.value === attemptIds.value[0]),
);
function statusForAttempt(id: string): BuildState | undefined {
    const attemptStages = phases.value.filter((item) => item.attemptId === id);
    if (attemptStages.some((item) => item.state === "FAILED")) return "FAILED";
    if (
        !active.value &&
        !missingCurrentTrace.value &&
        id === attemptIds.value[0]
    )
        return task.value?.state;
    return attemptStages.at(-1)?.state ?? undefined;
}
function attemptLabel(id: string) {
    const status = statusForAttempt(id);
    return status ? buildStates[status] : "";
}
const selectedStatus = computed(() =>
    attempt.value ? statusForAttempt(attempt.value) : task.value?.state,
);
const projectTests = computed(() => {
    const report = progress.value?.projectTests;
    const unknown = { status: "UNCONFIRMED", label: "未确认", passed: 0 };
    if (!report) return unknown;
    if (!report.stages.length) return report.current;
    if (attempt.value) return report.attempts[attempt.value] ?? unknown;
    // 实时推送只代表阶段已开始。测试通过必须等到后端保存本次执行证据。
    if (live.value && report.stages.includes(progress.value?.phase ?? ""))
        return { status: "RUNNING", label: "执行中", passed: 0 };
    if (report.current.status === "RUNNING")
        return { status: "PENDING", label: "等待结果", passed: 0 };
    return report.current;
});
const testSummary = computed(() => {
    const result = projectTests.value;
    const total = progress.value?.projectTests?.stages.length ?? 0;
    const counts =
        total && !["RUNNING", "PENDING"].includes(result.status)
            ? "（已通过 " + result.passed + "/" + total + "）"
            : "";
    return "项目测试 · " + result.label + counts;
});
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
    !attempt.value && active.value
        ? (pausedText.value ?? progress.value?.logTail ?? "")
        : selectedLog.value?.output ||
          Object.entries(selectedLog.value?.phaseOutputs ?? {})
              .map(([key, body]) => "--- " + key + " ---\n" + body)
              .join("\n"),
);
const readingArchive = computed(() => archive.value !== undefined);
const text = computed(() => archive.value ?? preview.value);
const logIndex = computed(() =>
    indexBuildLog(text.value, query.value, showContext.value, phase.value),
);
const logLines = computed(() => logIndex.value.matches);
const errors = computed(() => logIndex.value.errors);
const hitPosition = computed(() =>
    focusedIndex.value == null
        ? 0
        : logIndex.value.hits.indexOf(focusedIndex.value) + 1,
);
const currentLine = computed(() =>
    focusedIndex.value == null || logLines.value[focusedIndex.value] == null
        ? undefined
        : logLines.value[focusedIndex.value] + 1,
);
const failureStage = computed(
    () =>
        selectedFailure.value?.stage ??
        (showingCurrentAttempt.value ? task.value?.failureStage : null),
);
const failureName = computed(
    () => selectedFailure.value?.name ?? phaseLabel(failureStage.value ?? ""),
);
// 仅把实际失败阶段内的报错作为首选。较早阶段可能已有成功的自动重试。
const failureRange = computed(() => {
    if (query.value || (phase.value && phase.value !== failureStage.value))
        return;
    const lines = logIndex.value.lines;
    if (failureStage.value) {
        const [start, end] = stageRange(lines, failureStage.value);
        if (start < end) return { start, end };
    }
    // 日志尾部可能已经截掉阶段标题。仅在完全没有阶段分隔时按整段定位。
    if (
        !phase.value &&
        lines.length &&
        !lines.some((line) => /^--- /.test(line))
    )
        return { start: 0, end: lines.length };
});
const diagnostic = computed(() => {
    if (selectedStatus.value !== "FAILED") return;
    const range = failureRange.value;
    if (range)
        return diagnoseLog(
            logIndex.value.lines,
            range.start,
            range.end,
            failureStage.value ?? undefined,
        );
});
const cache = computed(() => cacheReport(logIndex.value.lines));
function locateDiagnosis() {
    const position = logLines.value.indexOf(diagnostic.value?.line ?? -1);
    if (position >= 0) focusLine(position);
}
const firstProblem = computed(() => {
    const range = failureRange.value;
    if (range) return preferredLogError(logIndex.value, range);
});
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
    else if (currentLine.value != null) code.value?.moveTo(currentLine.value);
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
    focusedIndex.value = undefined;
    logPage.value = page;
    void nextTick(() => code.value?.moveTo("top"));
}

function jumpToEnd() {
    focusedIndex.value = undefined;
    logPage.value = pageCount.value - 1;
    void nextTick(() => code.value?.moveTo("bottom"));
}

function resume() {
    query.value = "";
    logPage.value = undefined;
    focusedIndex.value = undefined;
    pausedText.value = undefined;
    void nextTick(() => code.value?.moveTo("bottom"));
}

function returnToLine() {
    if (currentLine.value != null) code.value?.moveTo(currentLine.value);
}

function focusLine(index: number) {
    pause();
    focusedIndex.value = index;
    logPage.value = Math.floor(index / linesPerPage);
    void nextTick(returnToLine);
}
function jump(indexes: number[], direction: -1 | 1) {
    const current = focusedIndex.value;
    const index = nextLogError(
        indexes,
        current != null && indexes.includes(current) ? current : undefined,
        direction,
    );
    if (index != null) focusLine(index);
}
function selectFailure() {
    query.value = "";
    phase.value = failureStage.value ?? "";
}
function jumpHit(event: KeyboardEvent) {
    jump(logIndex.value.hits, event.shiftKey ? -1 : 1);
}
async function copyPage() {
    const content = output.value;
    try {
        await navigator.clipboard.writeText(content);
        if (content === output.value) copyStatus.value = "本页已复制";
    } catch {
        copyStatus.value = "无法写入剪贴板，请手动选择日志复制。";
    }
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
const lineScope = computed(() =>
    readingArchive.value ? "归档" : previewTruncated.value ? "尾部预览" : "",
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
watch(output, () => {
    copyStatus.value = "";
});
watch(attempt, () => {
    pausedText.value = undefined;
    phase.value = "";
    archiveRequest?.abort();
    archiveRequest = undefined;
    archive.value = undefined;
    archiveError.value = "";
    loadingArchive.value = false;
});
watch([attempt, phase, query, archive, showContext], () => {
    focusedIndex.value = undefined;
    logPage.value = undefined;
    if (query.value) {
        pause();
        if (logIndex.value.hits.length)
            return focusLine(logIndex.value.hits[0]);
    } else if (
        selectedStatus.value === "FAILED" ||
        selectedStatus.value === "TIMED_OUT"
    ) {
        if (firstProblem.value != null) return focusLine(firstProblem.value);
        if (failureRange.value)
            return focusLine(phase.value ? 0 : failureRange.value.start);
        const fallback = preferredLogError(logIndex.value);
        if (fallback != null) return focusLine(fallback);
    }
    void nextTick(() => code.value?.moveTo(following.value ? "bottom" : "top"));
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
const interval = useRefreshInterval("build-log", 5);
let disposed = false;
const connected = ref(false);
let stopStream: (() => void) | undefined;
let refreshPending = false;
let lastStream = 0;
function disconnect() {
    stopStream?.();
    connected.value = false;
    stopStream = undefined;
}
function reconcileStream() {
    if (
        disposed ||
        task.value?.state !== "RUNNING" ||
        document.visibilityState !== "visible" ||
        attempt.value
    ) {
        disconnect();
        return;
    }
    if (stopStream || typeof EventSource === "undefined") return;
    stopStream = watchBuildOutput(
        props.buildId,
        (update) => {
            if (disposed || !progress.value) return;
            if (update.done) {
                disconnect();
                if (busy.value) refreshPending = true;
                else void refresh(true);
                return;
            }
            connected.value = true;
            lastStream = Date.now();
            const current = progress.value;
            progress.value = {
                ...current,
                phase: update.phase,
                phaseName:
                    current.phase === update.phase ? current.phaseName : null,
                logTail:
                    (update.append ? (current.logTail ?? "") : "") +
                    update.text,
            };
        },
        disconnect,
    );
}
watch(attempt, reconcileStream);
function visibilityChanged() {
    if (document.visibilityState !== "visible") disconnect();
    else if (!interval.value) reconcileStream();
}

async function refresh(includeHistory = false) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    const previous = task.value?.state;
    const wasActive = active.value;
    try {
        const current = await getBuildProgress(props.buildId);
        if (!disposed && current) {
            if (
                connected.value &&
                current.task.state === "RUNNING" &&
                progress.value
            ) {
                progress.value = {
                    ...current,
                    phase: progress.value.phase,
                    phaseName:
                        current.phase === progress.value.phase
                            ? current.phaseName
                            : progress.value.phaseName,
                    logTail: progress.value.logTail,
                };
            } else progress.value = current;
            reconcileStream();
        }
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
                task.value?.pipelineRevisionId || task.value?.scriptRepairable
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
            if (initialAttempt && records.status === "fulfilled") {
                const requested = initialAttempt;
                initialAttempt = undefined;
                if (!attemptIds.value.includes(requested)) {
                    error.value = "找不到检索命中的尝试，请重新检索。";
                    return;
                }
                attempt.value = requested;
                await nextTick();
                if (
                    !disposed &&
                    attempt.value === requested &&
                    selectedLog.value?.archiveAvailable &&
                    query.value &&
                    !logIndex.value.count
                )
                    void openArchive();
            } else if (
                (!active.value && !attempt.value) ||
                (attempt.value && !attemptIds.value.includes(attempt.value))
            ) {
                attempt.value =
                    active.value || missingCurrentTrace.value
                        ? ""
                        : (attemptIds.value[0] ?? "");
                phase.value = "";
            }
        }
    } finally {
        busy.value = false;
        if (!disposed && previous && wasActive && !active.value)
            emit("settled");
        if (!disposed && refreshPending) {
            refreshPending = false;
            if (active.value) void refresh(true);
        }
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
    document.addEventListener("visibilitychange", visibilityChanged);
});
usePolling(
    computed(() => (active.value ? interval.value : 0)),
    () => {
        if (connected.value && Date.now() - lastStream > 16000) disconnect();
        if (!connected.value || Date.now() - lastStream > 12000)
            return refresh();
    },
);
onUnmounted(() => {
    disposed = true;
    document.removeEventListener("visibilitychange", visibilityChanged);
    disconnect();
    archiveRequest?.abort();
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
                        <h4>构建日志</h4>
                        <small
                            v-if="live && task?.state === 'RUNNING'"
                            class="log-caption"
                            >{{
                                connected
                                    ? "实时推送"
                                    : interval
                                      ? "定时刷新"
                                      : "手动刷新"
                            }}</small
                        >
                        <small
                            v-if="cache.total"
                            class="log-caption"
                            title="当前日志中 BuildKit 标记为 CACHED 的步骤占 CACHED 与 DONE 总数的比例"
                            >缓存命中 {{ cache.hits }}/{{ cache.total }} ·
                            {{
                                Math.round((cache.hits * 100) / cache.total)
                            }}%</small
                        >
                        <code :title="buildId">{{ buildId.slice(0, 8) }}</code>
                        <span
                            v-if="selectedStatus"
                            class="attempt-status"
                            :data-state="selectedStatus"
                            >{{ buildStates[selectedStatus] }}</span
                        >
                        <span
                            v-if="task"
                            class="attempt-status"
                            :data-state="projectTests.status"
                            title="仅统计当前修订中独立的项目测试步骤，按所选尝试核对执行记录。构建成功或 SPK 校验通过不能代替项目测试。"
                            >{{ testSummary }}</span
                        >
                        <span
                            v-if="!attempt && active && currentPhase"
                            class="log-caption"
                        >
                            {{ currentPhase }}
                        </span>
                    </div>
                    <div class="log-title">
                        <RefreshInterval
                            v-if="active"
                            v-model="interval"
                            label="日志轮询"
                        />
                        <button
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
                <div
                    v-if="attemptPhases.length"
                    class="stage-list"
                    aria-label="按阶段筛选日志"
                >
                    <button
                        type="button"
                        class="secondary"
                        :aria-pressed="!phase"
                        @click="phase = ''"
                    >
                        全部阶段
                    </button>
                    <button
                        v-for="(item, i) in attemptPhases"
                        :key="item.position"
                        type="button"
                        class="secondary"
                        :data-state="item.state"
                        :aria-pressed="phase === item.stage"
                        :title="item.stage"
                        @click="phase = item.stage"
                    >
                        <b
                            >{{ i + 1 }}.
                            {{ item.name ?? phaseLabel(item.stage) }}</b
                        >
                        <span
                            >{{ item.state ? buildStates[item.state] : "未记录"
                            }}<template v-if="item.durationMillis != null">
                                ·
                                {{
                                    formatElapsedTime(item.durationMillis)
                                }}</template
                            ></span
                        >
                    </button>
                </div>
                <div class="reader-tools">
                    <div v-if="attemptIds.length" class="log-filters">
                        <label
                            >构建尝试
                            <select v-model="attempt">
                                <option v-if="active" value="">
                                    当前尝试 · 实时日志
                                </option>
                                <option
                                    v-else-if="missingCurrentTrace"
                                    value=""
                                >
                                    当前尝试 · 暂无阶段记录
                                </option>
                                <option
                                    v-for="(id, index) in attemptIds"
                                    :key="id"
                                    :value="id"
                                >
                                    尝试 {{ attemptIds.length - index }} ·
                                    {{ id.slice(0, 8) }}
                                    {{ attemptLabel(id) }}
                                </option>
                            </select>
                        </label>
                    </div>
                    <div v-if="text || query" class="log-search">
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
                                maxlength="240"
                                @keydown.enter.prevent="jumpHit"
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
                <p
                    v-if="
                        showingCurrentAttempt &&
                        selectedStatus === 'FAILED' &&
                        progress?.failureReason
                    "
                    class="error"
                >
                    失败原因 · {{ progress.failureReason }}
                </p>
                <div
                    v-if="
                        showingCurrentAttempt &&
                        progress?.recovery &&
                        (task?.state === 'FAILED' ||
                            task?.state === 'TIMED_OUT')
                    "
                    class="recovery"
                >
                    <strong>调度补试</strong>
                    <span
                        v-if="
                            progress.recovery.used != null &&
                            progress.recovery.limit != null
                        "
                    >
                        已用 {{ progress.recovery.used }} 次 · 剩余
                        {{
                            Math.max(
                                0,
                                progress.recovery.limit -
                                    progress.recovery.used,
                            )
                        }}
                        次
                    </span>
                    <span v-if="progress.recovery.earliestAt != null">
                        最早可补试
                        <PlatformDateTime
                            :value="progress.recovery.earliestAt"
                        />
                    </span>
                    <span>{{ progress.recovery.message }}</span>
                </div>
                <button
                    v-if="diagnostic"
                    type="button"
                    class="secondary diagnosis"
                    @click="locateDiagnosis"
                >
                    <strong
                        >疑似{{ diagnostic.category }} · {{ lineScope }}第
                        {{ diagnostic.line + 1 }} 行</strong
                    >
                    <span>{{ diagnostic.suggestion }}</span>
                    <b>定位原文 ↘</b>
                </button>
                <div class="log-viewer">
                    <p v-if="archiveError" class="error" role="alert">
                        {{ archiveError }}
                    </p>
                    <div class="log-console">
                        <div v-if="failureName" class="error-nav">
                            <strong>失败阶段 · {{ failureName }}</strong>
                            <button
                                v-if="firstProblem != null"
                                type="button"
                                class="problem-line"
                                :title="logIndex.lines[logLines[firstProblem]]"
                                @click="focusLine(firstProblem)"
                            >
                                {{ lineScope }}第
                                {{ logLines[firstProblem] + 1 }} 行 ·
                                {{
                                    logIndex.lines[
                                        logLines[firstProblem]
                                    ].slice(0, 240)
                                }}
                            </button>
                            <button
                                v-if="
                                    phase !== failureStage &&
                                    attemptPhases.some(
                                        (p) => p.stage === failureStage,
                                    )
                                "
                                type="button"
                                @click="selectFailure"
                            >
                                查看失败阶段
                            </button>
                        </div>
                        <div
                            v-if="
                                query ||
                                errors.length ||
                                logIndex.warnings.length
                            "
                            class="markers"
                        >
                            <div v-if="query">
                                <b
                                    >命中 {{ hitPosition }} /
                                    {{ logIndex.count }} 行</b
                                >
                                <button
                                    type="button"
                                    v-if="logIndex.count"
                                    @click="jump(logIndex.hits, -1)"
                                >
                                    上一条
                                </button>
                                <button
                                    type="button"
                                    v-if="logIndex.count"
                                    @click="jump(logIndex.hits, 1)"
                                >
                                    下一条
                                </button>
                            </div>
                            <div v-if="errors.length" class="errors">
                                <b>疑似报错 {{ errors.length }} 行</b>
                                <button
                                    type="button"
                                    v-if="errors.length > 1"
                                    @click="jump(errors, -1)"
                                >
                                    上一处
                                </button>
                                <button type="button" @click="jump(errors, 1)">
                                    {{
                                        errors.length > 1
                                            ? "下一处报错"
                                            : "定位报错"
                                    }}
                                </button>
                            </div>
                            <div
                                v-if="logIndex.warnings.length"
                                class="warnings"
                            >
                                <button
                                    type="button"
                                    @click="jump(logIndex.warnings, 1)"
                                >
                                    定位警告 · {{ logIndex.warnings.length }} 行
                                </button>
                            </div>
                        </div>
                        <div class="console-bar">
                            <div class="console-status" aria-live="polite">
                                <strong>{{ logMode }}</strong>
                                <span v-if="text"
                                    >{{ logLines.length }} 行</span
                                >
                                <button
                                    v-if="currentLine"
                                    type="button"
                                    class="secondary line-anchor"
                                    :title="'返回第 ' + currentLine + ' 行'"
                                    @click="returnToLine"
                                >
                                    已定位第 {{ currentLine }} 行
                                </button>
                            </div>
                            <div class="console-actions">
                                <button
                                    v-if="output"
                                    type="button"
                                    @click="copyPage"
                                >
                                    复制本页
                                </button>
                                <span role="status" v-if="copyStatus">{{
                                    copyStatus
                                }}</span>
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
                                    v-if="selectedLog?.archiveAvailable"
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
                                    v-if="selectedLog?.archiveAvailable"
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
                            :highlighted="currentLine"
                            :search="query"
                            @scroll="onScroll"
                            :wrap="wrapLogs"
                            label="构建日志"
                        />
                        <p v-else class="log-empty">
                            {{
                                loadingArchive
                                    ? "正在读取归档日志…"
                                    : query && text
                                      ? selectedLog?.archiveAvailable &&
                                        !readingArchive
                                          ? "预览中没有匹配行，可查看完整日志后继续搜索。"
                                          : "没有匹配的日志行。"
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
        <details v-if="task" class="monitor-disclosure">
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
            :selected-attempt="attempt"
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
                    任务状态 · {{ buildStates[task.state]
                    }}<span v-if="live && currentPhase">
                        · {{ currentPhase }}</span
                    >
                </p>
                <p>{{ testSummary }}</p>
                <TraceCode
                    v-if="live && progress?.logTail"
                    :text="progress.logTail"
                    label="实时日志"
                />
                <BuildTraceDetails
                    :task="task"
                    :phases="phases"
                    :selected-attempt="attempt"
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
.recovery {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 14px;
    padding: 8px 12px;
    margin-block: 4px 8px;
    background: #edf6f4;
    color: #21554e;
    border-radius: 7px;
    font-size: 0.86rem;
}
.log-panel button.diagnosis {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 5px 14px;
    background: #fff5ec;
    color: #7a3914;
    text-align: left;
    border: 1px solid #f0cfb4;
    border-radius: 7px;
    font-size: 0.83rem;
    padding: 9px 12px;
    margin: 2px 0 8px;
    width: 100%;
}
.log-panel button.diagnosis:hover {
    background: #ffebd5;
    color: #622f14;
}
.diagnosis b {
    margin-left: auto;
}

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
.stage-list {
    max-height: 9.5rem;
    overflow: auto;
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
        grid-template-columns: minmax(12rem, 27%) minmax(0, 1fr);
        align-items: end;
    }
}
.stage-list,
.markers,
.markers > div {
    display: flex;
    align-items: center;
    gap: 6px;
    flex-wrap: wrap;
}
.stage-list button.secondary,
.stage-list button.secondary:hover {
    white-space: normal;
    display: grid;
    gap: 3px;
    padding: 6px 10px;
    font-size: 0.78rem;
    text-align: left;
    max-width: 100%;
    overflow-wrap: anywhere;
    background: #f3f7fa;
    color: #3e5c71;
    border: 1px solid #d9e3e9;
}
.stage-list button[data-state="SUCCEEDED"] span {
    color: #086242;
}
.stage-list button.secondary[data-state="FAILED"] {
    background: #fff0f0;
    color: #ac2536;
    border-color: #eda3a8;
}
.stage-list button.secondary[aria-pressed="true"] {
    box-shadow: inset 0 0 0 1px #0b756e;
    border-color: #0b756e;
}
.stage-list button.secondary:is(:hover, :focus-visible) {
    border-color: #12867b;
}
.markers {
    padding: 8px 10px;
    column-gap: 18px;
    background: #fff;
    color: #185b59;
    font-size: 0.8rem;
    border-bottom: 1px solid var(--admin-border, #dce7e8);
}
.markers .errors {
    color: #a42132;
    --line: #ecc3ca;
    --tint: #fff1f2;
}
.markers .warnings {
    color: #804300;
    --line: #e8ce96;
    --tint: #fff7e4;
}
.log-console .markers button {
    color: inherit;
    padding: 3px 8px;
    min-height: 26px;
    background: var(--tint, #eff8f7);
    border: 1px solid var(--line, #bedad7);
    font-size: 0.8rem;
    border-radius: 5px;
}
.log-console .markers button:hover {
    background: #fff;
    border-color: currentColor;
}
.error-nav {
    display: flex;
    flex-wrap: wrap;
    gap: 6px 10px;
    align-items: center;
    background: #fff1f2;
    color: #962234;
    border-bottom: 1px solid #efd1d6;
    padding: 7px 10px;
    font-size: 0.82rem;
}
.log-console .error-nav button {
    min-height: 26px;
    padding: 2px 6px;
    color: inherit;
    background: #fff;
    border: 1px solid #e1aeb7;
    font: inherit;
    border-radius: 4px;
}
.log-console .error-nav button.problem-line {
    background: transparent;
    flex: 1 1 14rem;
    min-width: 0;
    display: block;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
    text-align: left;
    border: none;
    font-family: ui-monospace, monospace;
}
.log-console .error-nav button:hover {
    background: #ffe0e3;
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
.monitor-fields {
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
.attempt-status:is([data-state="SUCCEEDED"], [data-state="PASSED"]) {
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
    border: 1px solid #cddfe1;
    border-radius: 8px;
    background: white;
    color: var(--admin-ink, #17323b);
}
.console-bar {
    background: #f2f7f7;
    padding: 6px 9px;
    border-bottom: 1px solid var(--admin-border, #dce7e8);
    font-size: 0.79rem;
}
.console-status span {
    color: #526675;
    font-variant-numeric: tabular-nums;
}
.console-status button.line-anchor,
.console-actions :is(button, a) {
    min-height: 0;
    background: transparent;
    border: 0;
    padding: 3px 0;
    color: #086761;
    font: inherit;
    font-weight: 600;
}
.console-status button.line-anchor:is(:hover, :focus-visible),
.console-actions :is(button, a):is(:hover, :focus-visible) {
    background: transparent;
    color: #064b47;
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
    color: #526675;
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
