<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import AdminPagination from "../components/AdminPagination.vue";
import PlatformDateTime from "../components/PlatformDateTime.vue";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import { listMonitoredWorkflowRuns } from "../api/upstreamWorkflow";
import { useAdminPage } from "../utils/adminPage";
import { formatElapsedTime } from "../utils/dateTime";

const emit = defineEmits<{
    track: [projectId: string, runId: string, nodeId?: string];
}>();
const projects = ref<BuildProject[]>([]);
const projectError = ref("");
const keyword = ref("");
const projectId = ref("");
const state = ref("ATTENTION");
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
    if (document.visibilityState !== "visible" || busy.value) return;
    if (
        data.value?.items.some(({ run }) =>
            ["QUEUED", "RUNNING", "WAITING", "CANCELLING"].includes(run.state),
        )
    ) {
        void load();
    }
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
                                >{{ run.ref || "—" }} ·
                                <code :title="run.id">{{
                                    run.id.slice(0, 8)
                                }}</code></small
                            >
                        </th>
                        <td>
                            {{ run.entryName || "默认入口"
                            }}<small>{{
                                run.trigger ? triggers[run.trigger] : "—"
                            }}</small>
                        </td>
                        <td class="monitor-time">
                            <PlatformDateTime :value="run.timing?.startedAt" />
                        </td>
                        <td class="monitor-time">
                            <PlatformDateTime
                                :value="
                                    run.timing?.completedAt ?? run.completedAt
                                "
                            />
                        </td>
                        <td>
                            {{
                                approvals.length
                                    ? "待人工审批"
                                    : states[run.state]
                            }}
                            <small
                                v-for="approval in approvals"
                                :key="approval.nodeId"
                            >
                                {{ approval.nodeName }} ·
                                {{ approval.approver || "未指定审批人" }}
                                <template v-if="approval.waitingSince != null">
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
                            <small
                                v-if="run.state === 'FAILED' && run.message"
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
    </section>
</template>

<style scoped>
small {
    display: block;
    margin-top: 4px;
    color: #526675;
}
.monitor-time {
    white-space: nowrap;
}
</style>
