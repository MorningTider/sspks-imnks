<script setup lang="ts">
import { onMounted, ref } from "vue";
import AdminPagination from "../components/AdminPagination.vue";
import PlatformDateTime from "../components/PlatformDateTime.vue";
import {
    buildLogArchiveUrl,
    getBuildProgress,
    listBuildProjects,
    type BuildProject,
    type BuildTask,
} from "../api/buildTasks";
import {
    searchWorkflowLogs,
    type WorkflowLogMatch,
} from "../api/upstreamWorkflow";
import { useAdminPage } from "../utils/adminPage";

const emit = defineEmits<{
    track: [projectId: string, runId: string, nodeId?: string];
    "open-build": [task: BuildTask];
}>();
const projects = ref<BuildProject[]>([]);
const keyword = ref("");
const projectId = ref("");
const source = ref("");
const from = ref("");
const to = ref("");
const filterError = ref("");
const projectError = ref("");
const actionError = ref("");
const openingBuild = ref("");

function dayStart(day: string) {
    return Date.parse(day + "T00:00:00+08:00");
}

const { data, busy, error, page, pageSize, pageCount, total, load, search } =
    useAdminPage(searchWorkflowLogs, () => ({
        keyword: keyword.value,
        projectId: projectId.value,
        source: source.value,
        ...(from.value ? { from: String(dayStart(from.value)) } : {}),
        ...(to.value ? { to: String(dayStart(to.value) + 86400000) } : {}),
    }));

function query() {
    filterError.value = "";
    actionError.value = "";
    if (from.value && to.value && from.value > to.value) {
        filterError.value = "结束日期不能早于开始日期。";
        return;
    }
    void search();
}

async function openBuild(hit: WorkflowLogMatch) {
    if (!hit.buildId || openingBuild.value) return;
    openingBuild.value = hit.id;
    actionError.value = "";
    try {
        const details = await getBuildProgress(hit.buildId);
        if (details?.task) emit("open-build", details.task);
    } catch (failure) {
        actionError.value =
            failure instanceof Error ? failure.message : "无法读取构建详情。";
    } finally {
        openingBuild.value = "";
    }
}

onMounted(() => {
    void listBuildProjects()
        .then((items) => {
            projects.value = items ?? [];
        })
        .catch(() => {
            projectError.value = "项目选项暂不可用，仍可搜索全部项目。";
        });
});
</script>

<template>
    <section class="card workflow-log-search" aria-label="跨运行日志检索">
        <form class="admin-list-filters" @submit.prevent="query">
            <label>
                日志关键词
                <input
                    v-model.trim="keyword"
                    type="search"
                    required
                    maxlength="240"
                    placeholder="命令、错误或输出内容"
                />
            </label>
            <label>
                日志来源
                <select v-model="source">
                    <option value="">全部来源</option>
                    <option value="WORKFLOW">流水线节点</option>
                    <option value="BUILD">构建任务</option>
                </select>
            </label>
            <label>
                项目
                <select v-model="projectId">
                    <option value="">全部项目</option>
                    <option
                        v-for="project in projects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <label>开始日期<input v-model="from" type="date" /></label>
            <label>结束日期<input v-model="to" type="date" /></label>
            <button
                type="submit"
                class="secondary"
                :disabled="busy || !keyword"
            >
                查询
            </button>
        </form>
        <p v-if="projectError" role="status">{{ projectError }}</p>
        <p
            v-if="filterError || error || actionError"
            class="error"
            role="alert"
        >
            {{ filterError || error || actionError }}
        </p>
        <p v-if="busy" role="status">正在检索日志…</p>
        <p v-else-if="data && !data.items.length">没有找到匹配的日志。</p>
        <div v-if="data?.items.length" class="table-wrap">
            <table>
                <thead>
                    <tr>
                        <th>时间</th>
                        <th>来源 / 项目</th>
                        <th>命中内容</th>
                        <th>操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="hit in data.items" :key="hit.id">
                        <td>
                            <PlatformDateTime :value="hit.occurredAt || null" />
                        </td>
                        <td>
                            <strong>{{
                                hit.source === "WORKFLOW"
                                    ? "流水线节点"
                                    : "构建任务"
                            }}</strong>
                            <div>{{ hit.projectName || "—" }}</div>
                        </td>
                        <td>
                            <pre>{{ hit.snippet }}</pre>
                        </td>
                        <td>
                            <div class="workflow-log-actions">
                                <button
                                    v-if="hit.projectId && hit.runId"
                                    class="secondary"
                                    type="button"
                                    @click="
                                        emit(
                                            'track',
                                            hit.projectId,
                                            hit.runId,
                                            hit.nodeId ?? undefined,
                                        )
                                    "
                                >
                                    流程跟踪
                                </button>
                                <button
                                    v-if="hit.buildId"
                                    class="secondary"
                                    type="button"
                                    :disabled="!!openingBuild"
                                    @click="openBuild(hit)"
                                >
                                    构建详情
                                </button>
                                <a
                                    v-if="
                                        hit.archiveAvailable &&
                                        hit.buildId &&
                                        hit.attemptId
                                    "
                                    :href="
                                        buildLogArchiveUrl(
                                            hit.buildId,
                                            hit.attemptId,
                                        )
                                    "
                                    >下载日志</a
                                >
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="日志检索分页"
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
pre {
    margin: 0;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
.workflow-log-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.5rem;
}
</style>
