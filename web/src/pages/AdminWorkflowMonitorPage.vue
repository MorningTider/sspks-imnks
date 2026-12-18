<script setup lang="ts">
import WorkflowScheduleHistory from "../components/WorkflowScheduleHistory.vue";
import WorkflowRunSource from "../components/WorkflowRunSource.vue";
import WorkflowRunBadge from "../components/WorkflowRunBadge.vue";
import WorkflowConclusion from "../components/WorkflowConclusion.vue";
import BuildEnvironmentStatus from "../components/BuildEnvironmentStatus.vue";
import { computed, onMounted, onUnmounted, ref } from "vue";
import AdminPagination from "../components/AdminPagination.vue";
import PlatformDateTime from "../components/PlatformDateTime.vue";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import WorkflowComparison from "../components/WorkflowComparison.vue";
import { runSummary } from "../utils/traceMetrics";
import {
    listMonitoredWorkflowRuns,
    type WorkflowRunSummary,
} from "../api/upstreamWorkflow";
import { useAdminPage } from "../utils/adminPage";
import { formatElapsedTime } from "../utils/dateTime";

const emit = defineEmits<{
    track: [projectId: string, runId: string, nodeId?: string];
}>();
const projects = ref<BuildProject[]>([]);
const projectError = ref("");
const keyword = ref("");
const projectId = ref("");
const view = ref<"runs" | "checks">("runs");
const state = ref("ALL");
function showRuns() {
    view.value = "runs";
    void load();
}
function showChecks() {
    view.value = "checks";
}
function trackCheck(id: string, run: string) {
    emit("track", id, run);
}
const trigger = ref("");
const from = ref("");
const to = ref("");
const filterError = ref("");
const states = {
    QUEUED: "排队中",
    RUNNING: "运行中",
    WAITING: "等待中",
    FAILED: "失败",
    CANCELLING: "取消中",
    CANCELLED: "已取消",
    SUCCEEDED: "完成",
};
const triggers = { CRON: "调度", MANUAL: "手动", WEBHOOK: "Webhook" };

function dayStart(day: string) {
    return Date.parse(day + "T00:00:00+08:00");
}

const { data, busy, error, page, pageSize, pageCount, total, load, search } =
    useAdminPage(listMonitoredWorkflowRuns, () => ({
        keyword: keyword.value,
        projectId: projectId.value,
        state: state.value,
        trigger: trigger.value,
        ...(from.value ? { from: String(dayStart(from.value)) } : {}),
        ...(to.value ? { to: String(dayStart(to.value) + 86400000) } : {}),
    }));

const stats = computed(() =>
    runSummary((data.value?.items ?? []).map((row) => row.run)),
);
const selection = ref<{ project: string; run: WorkflowRunSummary }[]>([]);
const comparing = ref(false);
function toggleComparison(project: string, run: WorkflowRunSummary) {
    if (selection.value.some((row) => row.run.id === run.id))
        selection.value = selection.value.filter(
            (row) => row.run.id !== run.id,
        );
    else if (
        selection.value.length < 2 &&
        (!selection.value.length || project === selection.value[0].project)
    )
        selection.value.push({ project, run });
}
function clearSelection() {
    selection.value = [];
}
function compare() {
    comparing.value = true;
}
function showAllStates() {
    state.value = "ALL";
    query();
}

function query() {
    filterError.value = "";
    if (from.value && to.value && from.value > to.value) {
        filterError.value = "结束日期不能早于开始日期。";
        return;
    }
    void search();
}

let timer: ReturnType<typeof setInterval>;
function refreshVisible() {
    if (
        view.value !== "runs" ||
        document.visibilityState !== "visible" ||
        busy.value
    )
        return;
    if (
        page.value === 1 ||
        data.value?.items.some(({ run }) =>
            ["QUEUED", "RUNNING", "WAITING", "CANCELLING"].includes(run.state),
        )
    )
        void load();
}

onMounted(() => {
    void listBuildProjects()
        .then((items) => {
            projects.value = items ?? [];
        })
        .catch(() => {
            projectError.value = "项目选项暂不可用，可以用名称搜索。";
        });
    query();
    timer = setInterval(refreshVisible, 10000);
});
onUnmounted(() => clearInterval(timer));
</script>

<template>
    <section class="card" aria-label="全局运行监控">
        <BuildEnvironmentStatus />
        <div role="group" aria-label="监控内容" class="monitor-views">
            <button
                type="button"
                :aria-pressed="view === 'runs'"
                :class="{ secondary: view !== 'runs' }"
                @click="showRuns"
            >
                流水线运行
            </button>
            <button
                type="button"
                :aria-pressed="view === 'checks'"
                :class="{ secondary: view !== 'checks' }"
                @click="showChecks"
            >
                上游检查
            </button>
        </div>
        <template v-if="view === 'checks'">
            <p class="muted">
                时间均为北京时间（UTC+8）。版本检查失败时还没有启动构建。已处理过的版本会关联原运行，跳过重复构建。
            </p>
            <WorkflowScheduleHistory :labels="states" @monitor="trackCheck" />
        </template>
        <template v-else>
            <form class="admin-list-filters" @submit.prevent="query">
                <label
                    >搜索运行<input
                        v-model.trim="keyword"
                        type="search"
                        placeholder="项目、版本或运行 ID"
                /></label>
                <label
                    >项目<select v-model="projectId" aria-label="项目">
                        <option value="">全部项目</option>
                        <option
                            v-for="project in projects"
                            :key="project.id"
                            :value="project.id"
                        >
                            {{ project.name }}
                        </option>
                    </select></label
                >
                <label
                    >状态<select v-model="state" aria-label="状态">
                        <option value="ATTENTION">活动或失败</option>
                        <option value="ALL">全部状态</option>
                        <option value="APPROVAL">待人工审批</option>
                        <option
                            v-for="(label, name) in states"
                            :key="name"
                            :value="name"
                        >
                            {{ label }}
                        </option>
                    </select></label
                >
                <label
                    >触发方式<select v-model="trigger" aria-label="触发方式">
                        <option value="">全部方式</option>
                        <option
                            v-for="(label, name) in triggers"
                            :key="name"
                            :value="name"
                        >
                            {{ label }}
                        </option>
                    </select></label
                >
                <label>入队日期起<input v-model="from" type="date" /></label>
                <label>入队日期止<input v-model="to" type="date" /></label>
                <button type="submit" class="secondary" :disabled="busy">
                    查询
                </button>
            </form>
            <p class="muted">
                时间均为北京时间（UTC+8）。
                <template v-if="state === 'ATTENTION'">
                    当前只显示活动和失败的运行。
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy"
                        @click="showAllStates"
                    >
                        查看全部状态
                    </button>
                </template>
            </p>
            <div v-if="data?.items.length" class="overview">
                <strong>本页 {{ data.items.length }} 次运行</strong>
                <span
                    title="完成且未被拒绝的运行占完成与失败总数的比例，未计取消和进行中"
                    >成功率
                    <b>{{
                        stats.count
                            ? Math.round((100 * stats.success) / stats.count) +
                              "%"
                            : "—"
                    }}</b>
                    · {{ stats.success }} / {{ stats.count }}</span
                >
                <span
                    >平均执行
                    <b>{{ formatElapsedTime(stats.average) }}</b></span
                >
                <span v-if="stats.rejected">审批拒绝 {{ stats.rejected }}</span>
                <span
                    class="fault"
                    v-for="[label, n] in stats.reasons"
                    :key="label"
                    >{{ label }} {{ n }}</span
                >
            </div>
            <div v-if="selection.length" class="compare-bar">
                <strong>同一项目对比 · {{ selection.length }} / 2</strong>
                <code v-for="item in selection" :key="item.run.id"
                    >{{ item.run.ref }} · {{ item.run.id.slice(0, 8) }}</code
                >
                <button class="secondary" type="button" @click="clearSelection">
                    清除
                </button>
                <button
                    type="button"
                    @click="compare"
                    :disabled="selection.length !== 2"
                >
                    对比运行
                </button>
            </div>
            <WorkflowComparison
                v-if="selection.length === 2"
                v-model="comparing"
                :selected="selection"
            />
            <p v-if="projectError" role="status">{{ projectError }}</p>
            <p v-if="filterError || error" role="alert" class="error">
                {{ filterError || error }}
            </p>
            <p v-else-if="busy && !data" role="status">正在读取运行记录…</p>
            <p v-else-if="!data?.items.length">暂无匹配的运行记录。</p>
            <div v-else class="config-table">
                <table>
                    <thead>
                        <tr>
                            <th scope="col">项目 / 运行</th>
                            <th scope="col">触发入口</th>
                            <th scope="col">开始时间</th>
                            <th scope="col">完成时间</th>
                            <th scope="col">状态</th>
                            <th scope="col">操作</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr
                            v-for="{
                                projectId: id,
                                projectName,
                                run,
                                approvals,
                            } in data.items"
                            :key="run.id"
                        >
                            <th scope="row">
                                {{ projectName }}
                                <small
                                    >{{ run.ref || "—" }} · 运行
                                    <code :title="run.id">{{
                                        run.id.slice(0, 8)
                                    }}</code></small
                                >
                                <WorkflowRunSource :run="run" />
                            </th>
                            <td>
                                {{ run.entryName || "默认入口"
                                }}<small>{{
                                    run.trigger ? triggers[run.trigger] : "—"
                                }}</small>
                            </td>
                            <td class="monitor-time">
                                <PlatformDateTime
                                    :value="run.timing?.startedAt"
                                />
                            </td>
                            <td class="monitor-time">
                                <PlatformDateTime
                                    :value="
                                        run.timing?.completedAt ??
                                        run.completedAt
                                    "
                                />
                            </td>
                            <td>
                                <WorkflowRunBadge
                                    :run="run"
                                    :label="
                                        approvals.length
                                            ? '待人工审批'
                                            : states[run.state]
                                    "
                                />
                                <small
                                    v-for="approval in approvals"
                                    :key="approval.nodeId"
                                >
                                    {{ approval.nodeName }} ·
                                    {{ approval.approver || "未指定审批人" }}
                                    <template
                                        v-if="approval.waitingSince != null"
                                    >
                                        · 已等待
                                        {{
                                            formatElapsedTime(
                                                Math.max(
                                                    0,
                                                    Date.now() -
                                                        approval.waitingSince,
                                                ),
                                            )
                                        }}</template
                                    >
                                </small>
                                <WorkflowConclusion
                                    v-if="run.outcome"
                                    :outcome="run.outcome"
                                />
                                <small
                                    v-else-if="
                                        run.state === 'FAILED' && run.message
                                    "
                                    >{{ run.message }}</small
                                >
                            </td>
                            <td>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="
                                        emit(
                                            'track',
                                            id,
                                            run.id,
                                            approvals[0]?.nodeId,
                                        )
                                    "
                                >
                                    流程跟踪
                                </button>
                                <label class="compare-toggle">
                                    <input
                                        type="checkbox"
                                        :checked="
                                            selection.some(
                                                (item) =>
                                                    item.run.id === run.id,
                                            )
                                        "
                                        :disabled="
                                            !!selection.length &&
                                            (selection[0].project !== id ||
                                                (selection.length === 2 &&
                                                    !selection.some(
                                                        (item) =>
                                                            item.run.id ===
                                                            run.id,
                                                    )))
                                        "
                                        @change="toggleComparison(id, run)"
                                    />
                                    对比
                                </label>
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <AdminPagination
                label="运行监控分页"
                :page="page"
                :page-count="pageCount"
                :page-size="pageSize"
                :total="total"
                :busy="busy"
                @update:page="load"
            />
        </template>
    </section>
</template>

<style scoped>
.overview,
.compare-bar {
    display: flex;
    gap: 8px 22px;
    flex-wrap: wrap;
    align-items: center;
    background: #eff7f6;
    padding: 12px 16px;
    border-radius: 8px;
    color: #305264;
    margin: 10px 0;
    font-size: 0.88rem;
}
.overview b {
    color: #08685e;
}
.overview .fault {
    color: #a73540;
}
.compare-bar {
    background: #eef4fe;
}
.compare-toggle {
    display: inline-flex;
    align-items: center;
    gap: 5px;
    cursor: pointer;
    margin: 4px;
    color: #255462;
}
.compare-toggle input {
    min-height: auto;
    width: 16px;
    height: 16px;
    accent-color: #0e736c;
}

.monitor-views {
    display: flex;
    gap: 8px;
    flex-wrap: wrap;
    margin: 16px 0;
}
small {
    display: block;
    margin-top: 4px;
    color: #526675;
}
.monitor-time {
    white-space: nowrap;
}
</style>
