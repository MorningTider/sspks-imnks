<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from "vue";
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import { workflowRunLabels } from "../utils/workflowTrace";
import WorkflowRunBadge from "./WorkflowRunBadge.vue";
import AdminPagination from "./AdminPagination.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    listMonitoredChecks,
    listWorkflowScheduleChecks,
    retryWorkflowScheduleCheck,
    type WorkflowScheduleCheck,
} from "../api/upstreamWorkflow";
import { useAdminPage } from "../utils/adminPage";

const props = withDefaults(
    defineProps<{
        projectId?: string;
        entry?: string;
        active?: boolean;
        refreshSeconds?: number;
    }>(),
    { active: true },
);
const emit = defineEmits<{
    track: [projectId: string, runId: string];
}>();
const keyword = ref("");
const outcome = ref("");
const outcomes: Record<WorkflowScheduleCheck["outcome"], string> = {
    CHECKING: "检查中",
    STARTED: "已入队",
    SKIPPED: "跳过",
    FAILED: "检查或入队失败",
    LEGACY: "历史运行",
};
const retryLabels = {
    ...outcomes,
    CHECKING: "补查中",
    STARTED: "补查已入队",
    SKIPPED: "补查后跳过",
    FAILED: "本次补查失败",
    RETRYING: "补查后等待再次检查",
};
const { data, busy, error, page, pageSize, pageCount, total, load, search } =
    useAdminPage(
        (next, filters) =>
            props.projectId
                ? listWorkflowScheduleChecks(props.projectId, next, filters)
                : listMonitoredChecks(next, filters),
        () => ({
            entry: props.entry ?? "",
            keyword: keyword.value,
            outcome: outcome.value,
        }),
    );
const retrying = ref("");
const retryError = ref("");
const notice = ref("");
const interval = useRefreshInterval("workflow-schedule", 15);
const refreshDisabled = computed(() => busy.value || !!retrying.value);
function refresh() {
    if (!refreshDisabled.value) return load();
}
defineExpose({ refresh, refreshDisabled });
usePolling(
    computed(() =>
        props.active ? (props.refreshSeconds ?? interval.value) : 0,
    ),
    refresh,
);
onMounted(search);

let origin: HTMLButtonElement | undefined;
let historyOffset = 0;

function viewRun(item: WorkflowScheduleCheck, event: Event) {
    if (!item.runId) return;
    origin = event.currentTarget as HTMLButtonElement;
    historyOffset = window.scrollY;
    emit("track", item.projectId, item.runId);
}

watch(
    () => props.active,
    async (active) => {
        if (!active || !origin) return;
        await nextTick();
        window.scrollTo(0, historyOffset);
        origin.focus({ preventScroll: true });
        origin = undefined;
        void load();
    },
);

async function retry(item: WorkflowScheduleCheck) {
    if (retrying.value) return;
    retrying.value = item.id;
    retryError.value = "";
    notice.value = "";
    try {
        await retryWorkflowScheduleCheck(item.projectId, item.id);
        notice.value = "已完成补查，请查看最新记录。";
    } catch (failure) {
        retryError.value =
            failure instanceof Error ? failure.message : "无法补查调度。";
    } finally {
        await load(1);
        retrying.value = "";
    }
}
</script>

<template>
    <p class="muted">
        <template v-if="!projectId">时间均为北京时间（UTC+8）。</template>
        版本检查失败时未启动构建。「跳过」表示本次未新建运行。关联运行显示最近刷新时的状态，原运行可能在检查后完成或失败。
    </p>
    <form class="admin-list-filters" @submit.prevent="search">
        <label class="list-keyword"
            >搜索调度记录
            <input
                v-model.trim="keyword"
                type="search"
                placeholder="项目、入口、版本或结果"
            />
        </label>
        <label
            >检查结果
            <select v-model="outcome">
                <option value="">全部结果</option>
                <option value="RETRYING">待自动补查</option>
                <option value="RETRIED">已有补查记录</option>
                <option
                    v-for="(label, value) in outcomes"
                    :key="value"
                    :value="value"
                >
                    {{ label }}
                </option>
            </select>
        </label>
        <button type="submit" :disabled="refreshDisabled">查询</button>
        <RefreshInterval
            v-if="refreshSeconds === undefined"
            v-model="interval"
        />
        <button
            v-if="refreshSeconds === undefined"
            type="button"
            class="secondary"
            :disabled="refreshDisabled"
            @click="refresh"
        >
            刷新
        </button>
    </form>
    <p v-if="retryError" role="alert" class="error">{{ retryError }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="busy && !data" role="status">正在读取调度记录…</p>
    <p v-else-if="!data?.items.length">暂无匹配的调度记录。</p>
    <div v-else class="config-table schedule-table">
        <table>
            <thead>
                <tr>
                    <th scope="col">
                        {{ projectId ? "入口 / 版本" : "项目 / 入口 / 版本" }}
                    </th>
                    <th scope="col">计划时间</th>
                    <th scope="col">检查时间</th>
                    <th scope="col">检查结果（当时）</th>
                    <th scope="col">关联运行（当前）</th>
                    <th scope="col">操作</th>
                </tr>
            </thead>
            <tbody>
                <tr v-for="item in data.items" :key="item.id">
                    <th scope="row">
                        <div v-if="!projectId">{{ item.projectName }}</div>
                        {{ item.entryName || "默认触发"
                        }}<small v-if="item.ref">{{ item.ref }}</small>
                    </th>
                    <td class="schedule-date" data-label="计划时间">
                        <PlatformDateTime :value="item.scheduledAt" />
                    </td>
                    <td class="schedule-date" data-label="检查时间">
                        <PlatformDateTime :value="item.checkedAt" />
                    </td>
                    <td class="check-result" data-label="当时检查">
                        <strong :data-result="item.outcome">{{
                            outcomes[item.outcome]
                        }}</strong>
                        <small v-if="item.detail">{{ item.detail }}</small>
                        <small v-if="item.retryAt" class="pending"
                            >等待第 {{ item.retryAttempt }} 次补查 ·
                            <PlatformDateTime :value="item.retryAt"
                        /></small>
                        <small
                            v-else-if="item.retryOutcome"
                            :data-result="item.retryOutcome"
                            >{{ retryLabels[item.retryOutcome] }}</small
                        >
                    </td>
                    <td data-label="当前状态">
                        <template v-if="item.runId && item.runState">
                            <WorkflowRunBadge
                                :run="{ state: item.runState }"
                                :label="workflowRunLabels[item.runState]"
                            />
                            <small :title="item.runId"
                                >{{
                                    item.outcome === "SKIPPED" ? "原运行 " : ""
                                }}#{{ item.runId.slice(0, 8) }}</small
                            >
                        </template>
                        <span v-else class="muted">{{
                            item.runId
                                ? "记录不可用"
                                : item.outcome === "SKIPPED"
                                  ? "未新建运行"
                                  : "—"
                        }}</span>
                    </td>
                    <td>
                        <button
                            v-if="item.runId && item.runState"
                            type="button"
                            class="secondary"
                            @click="viewRun(item, $event)"
                        >
                            {{
                                item.outcome === "SKIPPED"
                                    ? "查看原运行"
                                    : "流程跟踪"
                            }}
                        </button>
                        <button
                            v-else-if="item.retryable && !item.retryAt"
                            type="button"
                            class="secondary"
                            :disabled="!!retrying"
                            @click="retry(item)"
                        >
                            {{ retrying === item.id ? "补查中…" : "重新检查" }}
                        </button>
                        <span v-else class="empty-action">—</span>
                    </td>
                </tr>
            </tbody>
        </table>
    </div>
    <AdminPagination
        label="调度记录分页"
        :page="page"
        :page-count="pageCount"
        :page-size="pageSize"
        :total="total"
        :busy="busy"
        @update:page="load"
    />
</template>

<style scoped>
.check-result {
    min-width: 12rem;
    max-width: 25rem;
}
[data-result="FAILED"] {
    color: #a42132;
}
[data-result="STARTED"] {
    color: #096846;
}
.pending,
[data-result="RETRYING"] {
    color: #8b4b06;
}
[data-result="SKIPPED"],
.muted {
    color: #526675;
}

.schedule-date {
    white-space: nowrap;
}
small {
    display: block;
    margin-top: 4px;
    color: #526675;
}
</style>
