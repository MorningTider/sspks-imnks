<script setup lang="ts">
import { onMounted, ref } from "vue";
import LogText from "../components/LogText.vue";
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
    track: [
        projectId: string,
        runId: string,
        nodeId?: string,
        keyword?: string,
    ];
    "open-build": [task: BuildTask, attemptId: string, keyword: string];
}>();
const projects = ref<BuildProject[]>([]);
const keyword = ref("");
const searched = ref("");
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
    searched.value = keyword.value;
    void search();
}

function openWorkflow(hit: WorkflowLogMatch) {
    if (hit.projectId && hit.runId)
        emit(
            "track",
            hit.projectId,
            hit.runId,
            hit.nodeId ?? undefined,
            searched.value,
        );
}
async function openBuild(hit: WorkflowLogMatch) {
    if (!hit.buildId || openingBuild.value) return;
    openingBuild.value = hit.id;
    actionError.value = "";
    try {
        const details = await getBuildProgress(hit.buildId);
        if (details?.task)
            emit(
                "open-build",
                details.task,
                hit.attemptId ?? "",
                searched.value,
            );
        else actionError.value = "未找到对应的构建任务。";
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
                :disabled="busy || !keyword || !!openingBuild"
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
        <p v-else-if="!data && !error" class="hint">
            输入日志中的文字，查找节点事件和构建输出。可按项目和北京时间筛选。
        </p>
        <template v-if="!busy && data?.items.length">
            <div class="results">
                <strong>“{{ searched }}” · {{ total }} 条结果</strong
                ><span>按时间倒序 · 北京时间</span>
            </div>
            <article v-for="hit in data.items" :key="hit.id">
                <header>
                    <span
                        class="source"
                        :class="{ build: hit.source === 'BUILD' }"
                        >{{
                            hit.source === "WORKFLOW"
                                ? "流水线节点"
                                : "构建任务"
                        }}</span
                    >
                    <strong>{{ hit.projectName || "未记录项目" }}</strong>
                    <code v-if="hit.runId" :title="hit.runId"
                        >运行 {{ hit.runId.slice(0, 8) }}</code
                    >
                    <code v-if="hit.nodeId" :title="hit.nodeId"
                        >节点 {{ hit.nodeId.slice(0, 8) }}</code
                    >
                    <code v-if="hit.buildId" :title="hit.buildId"
                        >构建 {{ hit.buildId.slice(0, 8) }}</code
                    >
                    <code v-if="hit.attemptId" :title="hit.attemptId"
                        >尝试 {{ hit.attemptId.slice(0, 8) }}</code
                    >
                    <PlatformDateTime :value="hit.occurredAt || null" />
                </header>
                <div class="hit">
                    <LogText :text="hit.snippet" :keyword="searched" />
                    <div class="workflow-log-actions">
                        <button
                            v-if="hit.projectId && hit.runId"
                            class="secondary"
                            type="button"
                            @click="openWorkflow(hit)"
                        >
                            定位节点
                        </button>
                        <button
                            v-if="hit.buildId"
                            class="secondary"
                            type="button"
                            :disabled="!!openingBuild"
                            @click="openBuild(hit)"
                        >
                            {{
                                openingBuild === hit.id
                                    ? "正在定位…"
                                    : "定位构建日志"
                            }}
                        </button>
                        <a
                            v-if="
                                hit.archiveAvailable &&
                                hit.buildId &&
                                hit.attemptId
                            "
                            :href="
                                buildLogArchiveUrl(hit.buildId, hit.attemptId)
                            "
                            >下载日志</a
                        >
                    </div>
                </div>
            </article>
        </template>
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
.workflow-log-search {
    container-type: inline-size;
}
article {
    border-top: 1px solid #d9e4e8;
    padding: 16px 0;
}
header,
.results {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 7px 14px;
    color: #50697a;
    font-size: 0.82rem;
    overflow-wrap: anywhere;
}
header strong,
.results strong {
    color: #19394a;
    font-size: 0.92rem;
}
.results {
    justify-content: space-between;
    padding: 14px 0;
}
header {
    margin: 0;
}
header time {
    margin-left: auto;
}
.source {
    font-size: 0.77rem;
    font-weight: 640;
    color: #075949;
    background: #ddf2ea;
    border-radius: 5px;
    padding: 4px 8px;
}
.source.build {
    background: #e5eefb;
    color: #1e548e;
}
.hit {
    display: grid;
    align-items: center;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 12px;
    margin-top: 10px;
}
.hit > .log-text {
    background: #f5f8fa;
    border: 1px solid #e0e9ee;
    padding: 8px 12px;
    border-radius: 6px;
}
.workflow-log-actions button {
    padding: 6px 10px;
}
@container (max-width:660px) {
    .hit {
        grid-template-columns: minmax(0, 1fr);
    }
    header time {
        margin-left: 0;
    }
}
.workflow-log-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 0.5rem;
}
</style>
