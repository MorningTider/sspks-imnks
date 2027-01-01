<script setup lang="ts">
import { phaseOutput } from "../utils/buildLog";
import { computed, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import RecipeReplay from "./RecipeReplay.vue";
import TraceCode from "./TraceCode.vue";
import {
    buildStates,
    phaseLabel,
    isVerificationBuild,
} from "../utils/buildDisplay";
import { formatElapsedTime } from "../utils/dateTime";
import {
    buildLogArchiveUrl,
    type BuildAttemptLog,
    type BuildAttemptPhase,
    type BuildTask,
    type RecipeRepairRecord,
} from "../api/buildTasks";

const props = defineProps<{
    task: BuildTask;
    selectedAttempt: string;
    phases: BuildAttemptPhase[];
    logs: BuildAttemptLog[];
    repairHistory: RecipeRepairRecord[];
    active: boolean;
    loading: boolean;
}>();

const activePhaseLog = ref("");
function projectTestResult(attempt: BuildAttemptPhase[]) {
    const tests = attempt.filter((phase) => phase.executor === "test-shell");
    if (!tests.length) return "未执行";
    if (tests.some((phase) => phase.state === "FAILED")) return "失败";
    const passed = tests.filter((phase) => phase.state === "SUCCEEDED").length;
    return passed === tests.length
        ? `${passed} 步通过`
        : `${passed} 步通过，其余结果未记录`;
}

function staticCheckResult(attempt: BuildAttemptPhase[]) {
    const check = attempt.find((phase) => phase.stage === "validate-spk");
    if (!check) return "未执行";
    return check.state ? buildStates[check.state] : "结果未记录";
}

const attempts = computed(() => {
    const grouped = new Map<string, BuildAttemptPhase[]>();
    for (const phase of props.phases) {
        const attempt = grouped.get(phase.attemptId) ?? [];
        attempt.push(phase);
        grouped.set(phase.attemptId, attempt);
    }
    for (const log of props.logs) {
        if (!grouped.has(log.attemptId)) grouped.set(log.attemptId, []);
    }
    return [...grouped.entries()].map(([id, stages]) => ({
        id,
        stages,
        log: props.logs.find((item) => item.attemptId === id),
    }));
});

function phaseLogKey(phase: BuildAttemptPhase) {
    return phase.attemptId + ":" + phase.stage;
}

function togglePhaseLog(phase: BuildAttemptPhase) {
    const key = phaseLogKey(phase);
    activePhaseLog.value = activePhaseLog.value === key ? "" : key;
}
</script>

<template>
    <section class="build-trace-details" aria-label="构建详情">
        <dl class="build-image">
            <dt>源码仓库</dt>
            <dd>{{ task.repository }}</dd>
            <dt>源码引用</dt>
            <dd>{{ task.refName }}</dd>
            <dt>应用版本</dt>
            <dd>{{ task.applicationVersion ?? "未记录" }}</dd>
            <dt>固定提交</dt>
            <dd>
                <code>{{ task.commitSha }}</code>
            </dd>
            <dt v-if="task.pipelineRevisionId">流水线修订</dt>
            <dd v-if="task.pipelineRevisionId">
                <code>{{ task.pipelineRevisionId }}</code>
            </dd>
            <dt v-if="task.recipeSha256">配方 SHA-256</dt>
            <dd v-if="task.recipeSha256">
                <code>{{ task.recipeSha256 }}</code>
            </dd>
            <template v-if="task.artifactVersion ?? task.packageVersion">
                <dt>SPK 版本</dt>
                <dd>
                    {{ task.artifactVersion ?? task.packageVersion }}
                </dd>
            </template>
            <dt v-if="task.spkRevision">SPK 修订号</dt>
            <dd v-if="task.spkRevision">
                {{ task.spkRevision }}
            </dd>
            <dt>配置镜像</dt>
            <dd v-if="isVerificationBuild(task)">从已授权镜像目录自动选择</dd>
            <dd v-else>
                <code>{{ task.image }}</code>
            </dd>
            <dt>实际镜像 ID</dt>
            <dd>
                <code v-if="task.actualImageId">{{
                    task.actualImageId
                }}</code><span v-else>未记录</span>
            </dd>
            <dt>目标平台</dt>
            <dd>{{ task.targetPlatform ?? "linux/amd64" }}</dd>
            <dt>实际平台</dt>
            <dd>{{ task.actualImagePlatform ?? "未记录" }}</dd>
        </dl>
        <p v-if="loading" role="status">正在读取阶段时间线…</p>
        <p v-else-if="!attempts.length && !active">尚无已保存的阶段或日志。</p>
        <details
            v-for="(attempt, index) in attempts"
            :key="attempt.id + '/' + selectedAttempt"
            class="build-attempt"
            :class="{ selected: attempt.id === selectedAttempt }"
            :open="attempt.id === selectedAttempt"
        >
            <summary>
                <strong>尝试 {{ attempts.length - index }}</strong>
                <code :title="attempt.id">{{ attempt.id.slice(0, 8) }}</code>
                <span
                    v-if="attempt.id === selectedAttempt"
                    class="selected-label"
                    >当前查看</span
                >
                <PlatformDateTime
                    v-if="attempt.stages[0]"
                    :value="attempt.stages[0].finishedAt"
                />
            </summary>
            <template v-if="attempt.stages.length">
                <p v-if="attempt.stages[0].queueMillis != null">
                    Worker 排队耗时
                    {{ formatElapsedTime(attempt.stages[0].queueMillis) }}
                </p>
                <p>
                    项目测试 · {{ projectTestResult(attempt.stages) }} ／
                    {{
                        isVerificationBuild(task)
                            ? "包内运行验证"
                            : "SPK 静态校验"
                    }}
                    ·
                    {{ staticCheckResult(attempt.stages) }}
                </p>
                <div class="config-table">
                    <table class="phase-table">
                        <thead>
                            <tr>
                                <th scope="col">阶段</th>
                                <th scope="col">状态</th>
                                <th scope="col">耗时</th>
                                <th scope="col">日志</th>
                            </tr>
                        </thead>
                        <tbody>
                            <template
                                v-for="phase in attempt.stages"
                                :key="phase.position"
                            >
                                <tr>
                                    <th scope="row">
                                        <span
                                            v-if="
                                                phase.executor === 'test-shell'
                                            "
                                            >项目测试 ·
                                        </span>
                                        {{
                                            phase.name ??
                                            phaseLabel(phase.stage, task)
                                        }}
                                        <details
                                            v-if="
                                                attempt.log?.phaseImages?.[
                                                    phase.stage
                                                ]
                                            "
                                            class="phase-image"
                                        >
                                            <summary>
                                                实际镜像 ·
                                                {{
                                                    attempt.log.phaseImages[
                                                        phase.stage
                                                    ].actualImagePlatform
                                                }}
                                            </summary>
                                            <code>{{
                                                attempt.log.phaseImages[
                                                    phase.stage
                                                ].actualImageId
                                            }}</code>
                                        </details>
                                    </th>
                                    <td
                                        :class="{
                                            'phase-failed':
                                                phase.state === 'FAILED',
                                        }"
                                    >
                                        {{
                                            phase.state
                                                ? buildStates[phase.state]
                                                : "未记录"
                                        }}
                                    </td>
                                    <td class="phase-duration">
                                        {{
                                            phase.durationMillis == null
                                                ? "—"
                                                : (
                                                      phase.durationMillis /
                                                      1000
                                                  ).toFixed(2) + " 秒"
                                        }}
                                    </td>
                                    <td>
                                        <button
                                            v-if="
                                                phaseOutput(
                                                    attempt.log?.phaseOutputs,
                                                    phase.stage,
                                                )
                                            "
                                            class="secondary phase-log-button"
                                            type="button"
                                            :aria-expanded="
                                                activePhaseLog ===
                                                phaseLogKey(phase)
                                            "
                                            :aria-label="
                                                '日志 · ' +
                                                (phase.name ??
                                                    phaseLabel(
                                                        phase.stage,
                                                        task,
                                                    ))
                                            "
                                            @click="togglePhaseLog(phase)"
                                        >
                                            {{
                                                activePhaseLog ===
                                                phaseLogKey(phase)
                                                    ? "收起"
                                                    : "查看"
                                            }}
                                        </button>
                                        <span v-else>—</span>
                                    </td>
                                </tr>
                                <tr
                                    v-if="activePhaseLog === phaseLogKey(phase)"
                                >
                                    <td colspan="4">
                                        <TraceCode
                                            :text="
                                                phaseOutput(
                                                    attempt.log?.phaseOutputs,
                                                    phase.stage,
                                                ) ?? ''
                                            "
                                            label="阶段日志"
                                        />
                                    </td>
                                </tr>
                            </template>
                        </tbody>
                    </table>
                </div>
            </template>
            <p v-if="attempt.log?.archiveAvailable">
                <a :href="buildLogArchiveUrl(task.id, attempt.id)"
                    >下载构建日志（.gz）</a
                >
            </p>
            <details
                v-if="attempt.log?.output"
                :open="
                    !attempt.stages.length ||
                    (index === 0 && Boolean(task.failureStage))
                "
            >
                <summary>输出预览</summary>
                <TraceCode :text="attempt.log.output" label="构建输出预览" />
            </details>
        </details>
        <RecipeReplay
            v-if="
                repairHistory.length ||
                (task.state === 'FAILED' &&
                    !isVerificationBuild(task) &&
                    !task.replay &&
                    (task.pipelineRevisionId || task.scriptRepairable))
            "
            :failed-task="task"
            :key="task.id"
            :project="task.projectId"
            :task-id="task.id"
            :history="repairHistory"
        />
    </section>
</template>

<style scoped>
.build-trace-details {
    display: grid;
    gap: 12px;
    min-width: 0;
}
.build-trace-details summary {
    cursor: pointer;
}
.build-image {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    gap: 8px 12px;
    margin: 0;
}
.build-image dd {
    margin: 0;
    overflow-wrap: anywhere;
}
.build-attempt {
    border: 1px solid #d4e5e5;
    border-radius: 8px;
    padding: 10px 12px;
}
.build-attempt.selected {
    border-color: #79b5ad;
}
.build-attempt > summary > * {
    margin-right: 10px;
}
.build-attempt > summary code,
.build-attempt > summary time {
    font-size: 0.81rem;
    color: #506879;
}
.selected-label {
    color: #0a6556;
    background: #ddf3eb;
    border-radius: 5px;
    padding: 3px 7px;
    font-size: 0.8rem;
}
.phase-table {
    margin-block: 10px 12px;
}
.phase-table tbody th {
    background: transparent;
    font-weight: 500;
    overflow-wrap: anywhere;
}
.phase-image {
    margin-top: 4px;
    font-size: 0.875rem;
    overflow-wrap: anywhere;
}
.phase-failed {
    color: var(--danger, #9c2727);
    font-weight: 600;
}
.phase-duration {
    font-variant-numeric: tabular-nums;
    white-space: nowrap;
}
.phase-log-button {
    padding: 4px 8px;
    white-space: nowrap;
}
</style>
