<script setup lang="ts">
import { nextTick, onMounted, ref } from "vue";
import WorkflowScheduleHistory from "./WorkflowScheduleHistory.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import AdminPagination from "./AdminPagination.vue";
import { requestPage, useAdminPage } from "../utils/adminPage";
import { calendarLabel } from "../utils/workflowCalendar";
import type { WorkflowCalendar } from "../api/upstreamWorkflow";

const props = defineProps<{ initialProjectId?: string; active: boolean }>();
const emit = defineEmits<{
    openWorkflow: [projectId: string, entryId: string];
    track: [projectId: string, runId: string];
}>();

type Row = {
    projectId: string;
    projectName: string;
    entryId: string;
    name: string;
    status: string;
    calendarJson?: string | null;
    intervalMinutes: number;
    defaultZone?: string | null;
    nextAt?: number | null;
    lastAt?: number | null;
};
const history = ref<Row>();
const back = ref<HTMLButtonElement>();
let origin: HTMLButtonElement | undefined;
let listOffset = 0;

async function showHistory(row: Row, event: Event) {
    origin = event.currentTarget as HTMLButtonElement;
    listOffset = window.scrollY;
    history.value = row;
    await nextTick();
    window.scrollTo(0, 0);
    back.value?.focus({ preventScroll: true });
}

async function closeHistory() {
    history.value = undefined;
    await nextTick();
    window.scrollTo(0, listOffset);
    origin?.focus({ preventScroll: true });
}

function configure(row: Row) {
    emit("openWorkflow", row.projectId, row.entryId);
}

function track(projectId: string, runId: string) {
    emit("track", projectId, runId);
}

const keyword = ref("");
const status = ref("");
const projectScope = ref(props.initialProjectId ?? "");
const {
    data,
    busy: loading,
    error,
    total,
    page,
    pageSize,
    pageCount,
    load,
    search,
} = useAdminPage(
    async (page, filters) => {
        const result = await requestPage<Row>(
            "/api/admin/upstream/projects/schedules/page",
            page,
            filters,
        );
        return (
            result && {
                ...result,
                items: result.items.map((row) => {
                    const calendar: WorkflowCalendar | null = row.calendarJson
                        ? JSON.parse(row.calendarJson)
                        : null;
                    return {
                        ...row,
                        zone: calendar?.zone ?? row.defaultZone,
                        rule:
                            row.status === "平台检测"
                                ? "跟随平台调度"
                                : row.status === "已启用" || row.entryId
                                  ? calendarLabel(calendar, row.intervalMinutes)
                                  : "—",
                    };
                }),
            }
        );
    },
    () => ({
        keyword: keyword.value,
        status: status.value,
        projectId: projectScope.value,
    }),
);

function clearProjectScope() {
    projectScope.value = "";
    void search();
}

onMounted(() => load(1));
</script>

<template>
    <section v-if="history" class="card" aria-label="调度执行记录">
        <div class="section-head config-list-header history-header">
            <div>
                <h2>{{ history.projectName }} · 执行记录</h2>
                <p>{{ history.name || "默认触发" }} · 北京时间（UTC+8）</p>
            </div>
            <button
                type="button"
                class="secondary"
                ref="back"
                @click="closeHistory"
            >
                返回调度任务
            </button>
        </div>
        <WorkflowScheduleHistory
            :project-id="history.projectId"
            :entry="history.entryId"
            :active="active"
            @track="track"
        />
    </section>
    <section v-show="!history" class="card" aria-label="流水线调度">
        <div class="section-head config-list-header">
            <h2>流水线调度</h2>
            <button
                type="button"
                class="secondary"
                :disabled="loading"
                @click="load()"
            >
                刷新
            </button>
        </div>
        <form class="admin-list-filters" @submit.prevent="search">
            <label class="list-keyword">
                搜索调度
                <input
                    v-model="keyword"
                    type="search"
                    placeholder="项目或触发节点名称"
                />
            </label>
            <label>
                调度状态
                <select v-model="status">
                    <option value="">全部状态</option>
                    <option
                        v-for="item in [
                            '已启用',
                            '已停用',
                            '平台检测',
                            '未配置',
                        ]"
                        :key="item"
                    >
                        {{ item }}
                    </option>
                </select>
            </label>
            <button type="submit" :disabled="loading">查询</button>
            <button
                v-if="projectScope"
                type="button"
                class="secondary"
                :disabled="loading"
                @click="clearProjectScope"
            >
                查看全部项目
            </button>
        </form>
        <p v-if="loading" role="status">正在读取调度任务…</p>
        <p v-else-if="error" role="alert">{{ error }}</p>
        <p v-else-if="!total" class="empty">没有符合条件的流水线调度。</p>
        <div v-else class="config-table schedule-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">项目 / 触发节点</th>
                        <th scope="col">调度规则</th>
                        <th scope="col">状态</th>
                        <th scope="col">上次检查</th>
                        <th scope="col">下次触发</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="row in data?.items"
                        :key="row.projectId + '/' + row.entryId"
                        :class="{
                            'selected-schedule':
                                row.projectId === initialProjectId,
                        }"
                    >
                        <th scope="row">
                            {{ row.projectName
                            }}<small class="schedule-details">{{
                                row.name
                            }}</small>
                        </th>
                        <td data-label="调度规则">
                            {{ row.rule
                            }}<small
                                v-if="row.zone && row.rule !== '—'"
                                class="schedule-details"
                                >{{ row.zone }}</small
                            >
                        </td>
                        <td data-label="状态">{{ row.status }}</td>
                        <td data-label="上次检查">
                            <PlatformDateTime :value="row.lastAt" />
                        </td>
                        <td data-label="下次触发">
                            <PlatformDateTime :value="row.nextAt" />
                        </td>
                        <td>
                            <div class="config-row-actions">
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="showHistory(row, $event)"
                                >
                                    执行记录
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="configure(row)"
                                >
                                    配置触发节点
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="流水线调度分页"
            :page="page"
            :page-count="pageCount"
            :page-size="pageSize"
            :total="total"
            :busy="loading"
            @update:page="load"
        />
    </section>
</template>

<style scoped>
.history-header {
    flex-wrap: wrap;
    margin-bottom: 18px;
}
.history-header h2 {
    margin: 0;
    overflow-wrap: anywhere;
}
.history-header p {
    margin: 6px 0 0;
    font-size: 0.86rem;
    color: #526a75;
}

.schedule-details {
    display: block;
    color: #526a75;
    font-weight: 400;
}
.selected-schedule {
    background: #edf7f4;
}
</style>
