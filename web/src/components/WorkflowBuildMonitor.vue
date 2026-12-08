<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    buildLogArchiveUrl,
    getBuildProgress,
    listBuildLogs,
    listBuildPhases,
    type BuildProgress,
    type BuildAttemptLog,
    type BuildAttemptPhase,
} from "../api/buildTasks";

const props = defineProps<{ buildId: string }>();
const progress = ref<BuildProgress>();
const phases = ref<BuildAttemptPhase[]>([]);
const logs = ref<BuildAttemptLog[]>([]);
const attempt = ref("");
const phase = ref("");
const query = ref("");
const error = ref("");
const busy = ref(false);
const states: Record<string, string> = {
    QUEUED: "排队中",
    RUNNING: "运行中",
    CANCELLING: "正在取消",
    SUCCEEDED: "完成",
    FAILED: "失败",
    TIMED_OUT: "超时",
    CANCELLED: "已取消",
    OUTPUT_DELETED: "产物已删除",
};
const active = computed(
    () =>
        !progress.value ||
        ["QUEUED", "RUNNING", "CANCELLING"].includes(progress.value.task.state),
);
const selectedLog = computed(() =>
    logs.value.find((item) => item.attemptId === attempt.value),
);
const attemptPhases = computed(() =>
    phases.value.filter((item) => item.attemptId === attempt.value),
);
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
async function refresh() {
    if (busy.value) return;
    busy.value = true;
    try {
        const current = await getBuildProgress(props.buildId);
        if (!current) return;
        const changed = current.task.state !== progress.value?.task.state;
        progress.value = current;
        if (changed || !active.value || !logs.value.length) {
            const [stages, records] = await Promise.all([
                listBuildPhases(props.buildId),
                listBuildLogs(props.buildId),
            ]);
            phases.value = stages ?? [];
            logs.value = records ?? [];
            if (
                !active.value &&
                !logs.value.some((item) => item.attemptId === attempt.value)
            ) {
                attempt.value = logs.value[0]?.attemptId ?? "";
                phase.value = "";
            }
        }
        error.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取构建日志。";
    } finally {
        busy.value = false;
    }
}
onMounted(() => {
    void refresh();
    timer = setInterval(() => {
        if (active.value && document.visibilityState === "visible")
            void refresh();
    }, 5000);
});
onUnmounted(() => clearInterval(timer));
</script>

<template>
    <section class="build-monitor" aria-label="构建日志监控">
        <h4>构建日志监控</h4>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="!progress && busy" role="status">正在读取构建进度…</p>
        <dl v-if="progress" class="monitor-fields">
            <dt>任务</dt>
            <dd>
                <code>{{ buildId }}</code>
            </dd>
            <dt>状态</dt>
            <dd>
                {{ states[progress.task.state]
                }}<span v-if="progress.phase">
                    · {{ progress.phaseName ?? progress.phase }}</span
                >
            </dd>
            <dt>入队时间</dt>
            <dd><PlatformDateTime :value="progress.task.queuedAt" /></dd>
            <template v-if="progress.task.heartbeatAt"
                ><dt>最近心跳</dt>
                <dd><PlatformDateTime :value="progress.task.heartbeatAt" /></dd
            ></template>
            <template v-if="progress.task.failureStage"
                ><dt>失败阶段</dt>
                <dd>{{ progress.task.failureStage }}</dd></template
            >
        </dl>
        <div class="monitor-actions">
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="refresh"
            >
                刷新日志
            </button>
            <a
                v-if="selectedLog?.archiveAvailable"
                class="button-link secondary"
                :href="buildLogArchiveUrl(buildId, attempt)"
                >下载完整日志</a
            >
        </div>
        <label v-if="logs.length"
            >构建尝试
            <select v-model="attempt" @change="phase = ''">
                <option v-if="active" value="">当前尝试 · 实时日志</option>
                <option
                    v-for="(item, index) in logs"
                    :key="item.attemptId"
                    :value="item.attemptId"
                >
                    尝试 {{ logs.length - index }} ·
                    {{ item.attemptId.slice(0, 8) }}
                </option>
            </select>
        </label>
        <label v-if="attemptPhases.length"
            >构建阶段
            <select v-model="phase">
                <option value="">全部阶段</option>
                <option
                    v-for="item in attemptPhases"
                    :key="item.stage"
                    :value="item.stage"
                >
                    {{ item.name || item.stage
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
    </section>
</template>

<style scoped>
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
.monitor-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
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
