<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import {
    approvePipeline,
    approveScriptRepair,
    listBuildPhases,
    listRecipeRepairs,
    matchingRepairs,
    replayRecipe,
    reuseRepair,
    type BuildTask,
    type BuildAttemptPhase,
    type RecipeRepairRecord,
    type ReusableRepair,
} from "../api/buildTasks";
import PlatformDateTime from "./PlatformDateTime.vue";
import RecipeRepairRequest from "./RecipeRepairRequest.vue";
import TraceCode from "./TraceCode.vue";
import { buildStates, phaseLabel } from "../utils/buildDisplay";

const props = defineProps<{
    project: string;
    taskId: string;
    newRepair?: string;
    history?: RecipeRepairRecord[];
    failedTask?: BuildTask;
}>();
const emit = defineEmits<{ changed: [] }>();
const records = ref<RecipeRepairRecord[]>(props.history ?? []);
const matches = ref<ReusableRepair[]>();
const canRepair = computed(
    () =>
        props.failedTask?.state === "FAILED" &&
        !props.failedTask.replay &&
        Boolean(
            props.failedTask.pipelineRevisionId ||
            props.failedTask.scriptRepairable,
        ),
);
const busy = ref(false);
const generatedId = ref("");
function generated(id: string) {
    generatedId.value = id;
    void refresh();
}
const message = ref("");
const phases = ref<Record<string, BuildAttemptPhase[]>>({});
const statuses = {
    RUNNING: "生成中",
    FAILED: "生成失败",
    REDACTED: "历史差异疑含凭证，已隐藏",
    NO_CHANGES: "无改动",
    SUGGESTED: "已生成建议",
};
const fields: Record<string, string> = {
    template: "构建方式",
    workDirectory: "工作目录",
    artifactPath: "产物路径",
    packageInfo: "套件 INFO",
    serviceScript: "服务脚本",
};
const interval = useRefreshInterval("recipe-replay", 5);
const replaying = computed(() =>
    records.value.some(
        (item) =>
            item.replayState &&
            ["RUNNING", "QUEUED", "CANCELLING"].includes(item.replayState),
    ),
);
usePolling(
    computed(() => (replaying.value ? interval.value : 0)),
    () => {
        if (!busy.value) return refresh();
    },
);
let disposed = false;
let pendingRefresh = false;

async function refresh(action?: () => Promise<unknown>) {
    if (busy.value) {
        pendingRefresh = true;
        return;
    }
    busy.value = true;
    message.value = "";
    try {
        if (action) {
            await action();
            emit("changed");
        }
        const items =
            (await listRecipeRepairs(props.project, props.taskId)) ?? [];
        records.value = items;
        for (const record of items) {
            if (
                record.replayId &&
                record.replayState !== "DELETED" &&
                record.replayState !== "QUEUED"
            ) {
                phases.value[record.id] =
                    (await listBuildPhases(record.replayId)) ?? [];
            }
        }
    } catch (error) {
        message.value =
            error instanceof Error
                ? error.message
                : "无法读取试构建记录，请刷新。";
    } finally {
        busy.value = false;
        if (pendingRefresh && !disposed) {
            pendingRefresh = false;
            void refresh();
        }
    }
}
function isScript(record: RecipeRepairRecord) {
    return record.originalRevisionId.startsWith("script:");
}
function blockedByGitScope(record: RecipeRepairRecord) {
    return (
        record.gitBinding === "ACTIVE" &&
        Object.keys(record.changes).some(
            (field) => field !== "packageInfo" && field !== "artifactPath",
        )
    );
}
function canSubmit(record: RecipeRepairRecord) {
    return (
        record.status === "SUGGESTED" &&
        !record.replayId &&
        record.gitBinding !== "STALE" &&
        !blockedByGitScope(record)
    );
}
function submit(record: RecipeRepairRecord) {
    if (!canSubmit(record)) return;
    return refresh(() => replayRecipe(props.project, props.taskId, record.id));
}
async function findMatches() {
    if (busy.value || !canRepair.value) return;
    busy.value = true;
    message.value = "";
    matches.value = undefined;
    try {
        matches.value =
            (await matchingRepairs(props.project, props.taskId)) ?? [];
    } catch (error) {
        message.value =
            error instanceof Error ? error.message : "未能核对历史修复记录";
    } finally {
        busy.value = false;
    }
}
function reuse(source: ReusableRepair) {
    if (!canRepair.value) return;
    return refresh(async () => {
        matches.value = undefined;
        const result = await reuseRepair(
            props.project,
            props.taskId,
            source.id,
        );
        generatedId.value =
            result?.find((item) => item.reusedFrom === source.id)?.id ?? "";
    });
}
function passed(record: RecipeRepairRecord) {
    return (
        record.status === "SUGGESTED" &&
        record.gitBinding !== "STALE" &&
        record.replayState === "SUCCEEDED" &&
        !!record.digest &&
        !!record.revisionId &&
        !record.approvedBy
    );
}
function approve(record: RecipeRepairRecord) {
    const revision = record.revisionId;
    if (!passed(record) || !revision) return;
    if (isScript(record))
        return refresh(() =>
            approveScriptRepair(props.project, props.taskId, record.id),
        );
    return refresh(() => approvePipeline(props.project, revision));
}
onMounted(() => refresh());
watch(
    () => props.newRepair,
    () => refresh(),
);
onUnmounted(() => {
    disposed = true;
});
</script>

<template>
    <section class="replays" aria-label="AI 修复历史">
        <div class="toolbar">
            <h4>AI 修复与试构建</h4>
            <RefreshInterval
                v-if="replaying"
                v-model="interval"
                label="试构建自动刷新"
            />
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="refresh()"
            >
                刷新
            </button>
        </div>
        <section v-if="canRepair" class="reuse" aria-label="隔离修复方案">
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="findMatches"
            >
                查找相同故障的已批准修复
            </button>
            <p v-if="matches && !matches.length">
                未找到可复用的记录。需在相同输入、授权和镜像下保留一致的失败阶段输出，以及已审批的成功试构建。
            </p>
            <details v-for="source in matches" :key="source.id">
                <summary>
                    {{ phaseLabel(source.stage) }} · {{ source.platform }} ·
                    {{ source.approvedBy }} 已批准原修复
                </summary>
                <p>
                    原任务 <code>{{ source.failedTask }}</code> · 成功试构建
                    <code>{{ source.replayId }}</code>
                </p>
                <p>
                    锁定提交 <code>{{ source.commitSha }}</code> · 执行镜像
                    <code>{{ source.image }}</code>
                </p>
                <p>
                    历史验证摘要 <code>{{ source.digest }}</code>
                </p>
                <div v-for="(change, field) in source.changes" :key="field">
                    <h5>{{ fields[field] ?? field }}</h5>
                    <TraceCode
                        :text="change.before ?? '未设置'"
                        label="原值"
                        wrap
                    />
                    <TraceCode :text="change.after" label="试构建值" wrap />
                </div>
                <p>
                    仅复用差异，不调用模型。Worker
                    会重新隔离验证。通过后仍需人工审批，不写回仓库、不切换流水线、不发布。
                </p>
                <button type="button" :disabled="busy" @click="reuse(source)">
                    复用差异并重新试构建
                </button>
            </details>
        </section>
        <RecipeRepairRequest
            v-if="canRepair && failedTask"
            :task="failedTask"
            @generated="generated"
        />
        <p v-if="message" role="alert">{{ message }}</p>
        <p v-if="records.length">
            先核对差异。提交后将按原提交和镜像在 Worker
            隔离环境重新执行构建，保留步骤结果和输出摘要。试构建不会入库、发布或修改原任务。
        </p>
        <p v-else-if="!busy && !message">尚无修复建议。</p>
        <details
            v-for="record in records"
            :key="record.id"
            :open="(generatedId || newRepair) === record.id"
        >
            <summary>
                <PlatformDateTime :value="record.startedAt" /> ·
                {{ statuses[record.status] }}
                <template v-if="record.replayState">
                    · 试构建{{
                        record.replayState === "DELETED"
                            ? "记录已删除"
                            : buildStates[record.replayState]
                    }}</template
                >
                <span v-if="record.approvedBy"> · 已审批</span>
            </summary>
            <p>
                原修订 <code>{{ record.originalRevisionId }}</code>
            </p>
            <p v-if="record.reusedFrom">
                复用自修复记录
                <code>{{ record.reusedFrom }}</code>。当前试构建单独验证和审批。
            </p>
            <p v-if="isScript(record)">
                仅调整工作目录，保留原命令和固定镜像。审批后请在流水线脚本节点中核对并应用目录。
            </p>
            <p
                v-if="record.gitBinding === 'STALE' && !record.approvedBy"
                role="alert"
            >
                原仓库或 Git 凭据绑定已失效。请核对项目设置和凭据状态后刷新。
            </p>
            <p v-else-if="blockedByGitScope(record)" role="alert">
                建议超出了 Git
                凭据允许的试构建范围。请重新生成建议，只修改产物路径或套件
                INFO。
            </p>
            <p v-else-if="record.gitBinding === 'ACTIVE' && !record.replayId">
                需要拉取源码时，Worker 将使用原项目绑定的 Git
                凭据。试构建只允许修改产物路径或套件 INFO。
            </p>
            <div v-for="(change, field) in record.changes" :key="field">
                <h5>{{ fields[field] ?? field }}</h5>
                <TraceCode
                    :text="change.before ?? '未设置'"
                    label="原值"
                    wrap
                />
                <TraceCode :text="change.after" label="建议值" wrap />
            </div>
            <button
                v-if="canSubmit(record)"
                type="button"
                :disabled="busy"
                @click="submit(record)"
            >
                保存修复草稿并试构建
            </button>
            <template v-if="record.replayId">
                <p>
                    试构建 <code>{{ record.replayId }}</code> ·
                    {{ record.requestedBy }} 提交
                </p>
                <p>
                    新修订 <code>{{ record.revisionId }}</code>
                </p>
                <p v-if="record.failureStage">
                    失败阶段 · {{ phaseLabel(record.failureStage) }}
                </p>
                <ol v-if="phases[record.id]?.length">
                    <li
                        v-for="step in phases[record.id]"
                        :key="step.attemptId + '-' + step.position"
                    >
                        {{ step.name || phaseLabel(step.stage) }} ·
                        {{ step.state ? buildStates[step.state] : "已记录"
                        }}<template v-if="step.durationMillis != null">
                            · {{ step.durationMillis }} 毫秒</template
                        >
                    </li>
                </ol>
                <p v-if="record.digest">
                    {{ isScript(record) ? "脚本输入与阶段" : "试构建输出" }}
                    SHA-256 <code>{{ record.digest }}</code>
                </p>
                <p v-if="record.approvedBy && isScript(record)">
                    {{ record.approvedBy }} 已批准目录调整，待应用到脚本节点。
                </p>
                <p v-else-if="record.approvedBy">
                    {{ record.approvedBy }} 已批准修订，尚需手动在流水线选用。
                </p>
                <button
                    v-else-if="passed(record)"
                    type="button"
                    :disabled="busy"
                    @click="approve(record)"
                >
                    {{
                        isScript(record)
                            ? "批准脚本目录调整"
                            : "批准这份修复修订"
                    }}
                </button>
            </template>
        </details>
    </section>
</template>

<style scoped>
.replays {
    min-width: 0;
    overflow-wrap: anywhere;
}
.toolbar {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 0.75rem;
}
details {
    padding: 0.75rem 0;
    border-top: 1px solid #cedddd;
}
summary {
    cursor: pointer;
    font-weight: 600;
}
p[role="alert"] {
    color: #ad3030;
}
</style>
