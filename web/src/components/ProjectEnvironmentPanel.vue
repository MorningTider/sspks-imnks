<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listBuildHistory, type BuildHistory } from "../api/buildTasks";
import {
    readProjectEnvironment,
    type ProjectEnvironment,
} from "../api/toolchainResolution";
import { buildStates, phaseLabel } from "../utils/buildDisplay";
import { formatDateTime } from "../utils/dateTime";
import ProjectEnvironmentPolicy from "./ProjectEnvironmentPolicy.vue";
import {
    lockSource,
    runtimeLabel,
    toolchainLabel,
    versionLockLabel,
} from "../utils/toolVersions";

const props = defineProps<{ initialProject?: string }>();
const project = ref(props.initialProject ?? "");
const history = ref<BuildHistory>();
const policyProject = computed(() =>
    history.value?.projects.find((item) => item.id === project.value),
);
const selectedId = ref("");
const selected = computed(() =>
    history.value?.items.find((task) => task.id === selectedId.value),
);
const detail = ref<ProjectEnvironment>();
const taskImage = computed(() => {
    const id = selected.value?.actualImageId;
    if (id && !detail.value?.steps.some((step) => step.actualImageId === id))
        return id;
});
const error = ref("");
const loading = ref(false);

function projectName(id: string) {
    return history.value?.projects.find((item) => item.id === id)?.name ?? id;
}
function isClient(step: ProjectEnvironment["steps"][number]) {
    return step.executor === "buildkit-shell" || step.template === "buildkit";
}
function stepKind(step: ProjectEnvironment["steps"][number]) {
    if (isClient(step)) return "BuildKit 客户端";
    return step.template ? toolchainLabel(step.template) : step.executor;
}

function checkedVersions(versions: Record<string, string>) {
    return Object.entries(versions)
        .map(([name, version]) => name + " " + version)
        .join(" · ");
}

let requestNumber = 0;
async function load(page = 1) {
    const ticket = ++requestNumber;
    loading.value = true;
    detail.value = undefined;
    error.value = "";
    try {
        const result = await listBuildHistory(project.value, "", page);
        if (ticket !== requestNumber) return;
        if (!result) throw new Error("未取得构建任务列表。");
        history.value = result;
        if (!selected.value) selectedId.value = result.items[0]?.id ?? "";
        if (selected.value) await inspect();
    } catch (reason) {
        if (ticket !== requestNumber) return;
        history.value = undefined;
        error.value =
            reason instanceof Error
                ? reason.message
                : "无法读取构建记录，请重试。";
    } finally {
        if (ticket === requestNumber) loading.value = false;
    }
}

async function inspect() {
    const task = selected.value;
    if (!task) return;
    const ticket = ++requestNumber;
    loading.value = true;
    detail.value = undefined;
    error.value = "";
    try {
        const result = await readProjectEnvironment(task.id);
        if (ticket !== requestNumber) return;
        if (
            !result ||
            result.taskId !== task.id ||
            result.commitSha !== task.commitSha ||
            result.revisionId !== task.pipelineRevisionId
        ) {
            throw new Error("构建环境与所选任务不符，请刷新。");
        }
        detail.value = result;
    } catch (reason) {
        if (ticket === requestNumber)
            error.value =
                reason instanceof Error
                    ? reason.message
                    : "无法读取项目构建环境，请重试。";
    } finally {
        if (ticket === requestNumber) loading.value = false;
    }
}

onMounted(() => load());
</script>
<template>
    <section class="card evidence" :aria-busy="loading">
        <h2>项目构建环境</h2>
        <div class="filters">
            <label
                >项目
                <select v-model="project" @change="load()">
                    <option value="">全部项目</option>
                    <option
                        v-if="
                            project &&
                            !history?.projects.some(
                                (item) => item.id === project,
                            )
                        "
                        :value="project"
                    >
                        {{ project }}
                    </option>
                    <option
                        v-for="item in history?.projects"
                        :key="item.id"
                        :value="item.id"
                    >
                        {{ item.name }}
                    </option>
                </select>
            </label>
            <label
                >构建任务
                <select
                    v-model="selectedId"
                    :disabled="!history?.items.length || loading"
                    @change="inspect"
                >
                    <option
                        v-for="item in history?.items"
                        :key="item.id"
                        :value="item.id"
                    >
                        {{ projectName(item.projectId) }} ·
                        {{ formatDateTime(item.queuedAt) }} ·
                        {{ item.commitSha.slice(0, 10) }} ·
                        {{ buildStates[item.state] }} ·
                        {{ item.id.slice(0, 8) }}
                    </option>
                </select>
            </label>
            <button
                type="button"
                class="secondary"
                @click="load(history?.page)"
                :disabled="loading"
            >
                {{ loading ? "读取中…" : "刷新" }}
            </button>
        </div>
        <div
            v-if="history && history.total > history.pageSize"
            class="pagination"
        >
            <button
                type="button"
                class="secondary"
                :disabled="loading || history.page <= 1"
                @click="load(history.page - 1)"
            >
                上一页
            </button>
            第 {{ history.page }} 页 · 共 {{ history.total }} 次构建
            <button
                type="button"
                class="secondary"
                :disabled="
                    loading || history.page * history.pageSize >= history.total
                "
                @click="load(history.page + 1)"
            >
                下一页
            </button>
        </div>
        <ProjectEnvironmentPolicy
            v-if="policyProject"
            :key="policyProject.id"
            :project-id="policyProject.id"
            :project-name="policyProject.name"
        />
        <p v-else-if="!project" class="muted">
            选择具体项目后，可以配置该项目的环境适配授权。
        </p>
        <p v-if="error" role="alert">{{ error }}</p>
        <p v-else-if="!loading && !selected" role="status">
            暂无构建任务。可在「上游资源」自动接入项目，或在「工具目录」预览匹配。
        </p>
        <template v-if="detail && selected">
            <div class="context">
                <strong
                    >{{ projectName(selected.projectId) }} ·
                    {{ buildStates[selected.state] }}</strong
                >
                <span v-if="selected.targetPlatform">{{
                    selected.targetPlatform
                }}</span>
                <span
                    >提交
                    <code :title="detail.commitSha">{{
                        detail.commitSha.slice(0, 12)
                    }}</code></span
                >
                <span v-if="detail.revisionId"
                    >修订
                    <code :title="detail.revisionId">{{
                        detail.revisionId.slice(0, 12)
                    }}</code></span
                >
                <span v-if="selected.failureStage"
                    >失败阶段 · {{ phaseLabel(selected.failureStage) }}</span
                >
                <span v-if="detail.attemptId" :title="detail.attemptId"
                    >最近保存的执行记录 ·
                    {{ formatDateTime(detail.finishedAt) }}</span
                >
                <span v-else>暂无执行记录</span>
            </div>
            <article v-if="detail.environmentEvents?.length">
                <h3>环境预检与适配记录</h3>
                <ol>
                    <li
                        v-for="(event, index) in detail.environmentEvents"
                        :key="index"
                    >
                        {{ event }}
                    </li>
                </ol>
            </article>
            <p v-if="detail.packageOnly">
                本任务直接使用已有应用产物生成套件。请在原应用构建任务中查看编译环境。
            </p>
            <template v-else>
                <h3>提交中的构建声明</h3>
                <p v-if="!detail.analysisAvailable" class="muted">
                    没有匹配该提交的分析报告。可在「上游资源」分析对应提交。
                </p>
                <p v-else-if="!detail.locations.length" class="muted">
                    本次分析未识别出可匹配的构建目录。
                </p>
                <p v-if="detail.analysisTruncated" class="muted">
                    分析范围已截断，可能还有未列出的目录或版本要求。
                </p>
                <div
                    v-for="location in detail.locations"
                    :key="location.directory"
                    class="location"
                >
                    <strong>{{ location.directory || "." }}</strong>
                    <span>{{
                        location.templates.map(runtimeLabel).join("、") ||
                        "模板待确认"
                    }}</span>
                    <span v-for="(rule, index) in location.tools" :key="index">
                        <code>{{ rule.tool }} {{ rule.constraint }}</code>
                        <small>{{ rule.evidence }}</small>
                    </span>
                    <span v-if="!location.tools.length" class="muted"
                        >未识别版本要求</span
                    >
                </div>
                <h3>执行步骤</h3>
                <div v-if="taskImage" class="location">
                    <strong
                        >任务级镜像 ID ·
                        {{
                            selected.actualImagePlatform || "平台未记录"
                        }}</strong
                    >
                    <code>{{ taskImage }}</code>
                    <small>该记录仅对应任务，无法据此判断各步骤的镜像。</small>
                </div>
                <p v-if="!detail.steps.length" class="muted">
                    没有可查阅的步骤配方。
                </p>
                <article v-for="(step, index) in detail.steps" :key="index">
                    <header>
                        <strong>{{ index + 1 }}. {{ step.name }}</strong>
                        <span
                            >{{ step.directory || "." }} ·
                            {{ stepKind(step) }} ·
                            {{ lockSource(step.template) }}</span
                        >
                    </header>
                    <p v-if="isClient(step)" class="muted">
                        此镜像负责运行脚本和调用
                        BuildKit。内部编译环境请核对下方基础镜像声明和构建日志。
                    </p>
                    <div class="comparison">
                        <div>
                            <h4>配方锁定</h4>
                            <span>{{
                                versionLockLabel(step.lock) ||
                                "未单独锁定工具版本"
                            }}</span>
                            <small>执行镜像</small>
                            <code>{{ step.image || "无镜像记录" }}</code>
                        </div>
                        <div>
                            <h4>Worker 执行记录</h4>
                            <span v-if="Object.keys(step.versions).length"
                                >日志核验 ·
                                {{ checkedVersions(step.versions) }}</span
                            >
                            <span v-else>未记录工具版本核验结果</span>
                            <small>实测镜像 ID {{ step.actualPlatform }}</small>
                            <code v-if="step.actualImageId">{{
                                step.actualImageId
                            }}</code>
                            <span v-else>未上报镜像 ID</span>
                        </div>
                    </div>
                </article>
                <template
                    v-if="
                        detail.steps.some(isClient) ||
                        detail.bases.length ||
                        detail.dynamicBase
                    "
                >
                    <h3>本次任务声明的基础镜像</h3>
                    <p class="muted">
                        以下内容来自「准备并核验工具链」阶段读取的 FROM
                        声明。实际编译器版本需核对构建日志。
                    </p>
                    <code v-for="base in detail.bases" :key="base">{{
                        base
                    }}</code>
                    <p v-if="detail.dynamicBase">
                        存在动态引用或未锁定摘要的基础镜像，无法确定其镜像 ID。
                    </p>
                    <p v-else-if="!detail.bases.length">
                        没有保留可识别的基础镜像声明。
                    </p>
                </template>
            </template>
        </template>
    </section>
</template>
<style scoped>
.evidence,
article,
.comparison > div,
label {
    display: grid;
    min-width: 0;
    gap: 10px;
    overflow-wrap: anywhere;
}
.evidence {
    gap: 16px;
}
h2,
h3,
h4,
p {
    margin: 0;
}
.filters,
.comparison {
    display: grid;
    align-items: end;
    grid-template-columns: minmax(0, 1fr) minmax(0, 2fr) auto;
    gap: 12px;
}
select {
    width: 100%;
    min-width: 0;
}
article {
    border: 1px solid #cedfe1;
    border-radius: 10px;
    padding: 16px;
}
ol {
    margin: 0;
    padding-left: 1.4rem;
    line-height: 1.65;
}
header,
.context,
.pagination,
.location {
    display: flex;
    flex-wrap: wrap;
    gap: 10px 16px;
    align-items: center;
}
header span,
.muted,
small {
    color: #536d79;
}
.location,
.context {
    background: #f2f8f7;
    border-radius: 8px;
    padding: 12px 16px;
}
.comparison {
    align-items: start;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 24px;
}
.comparison > div {
    border-top: 1px solid #cedfe1;
    padding-top: 12px;
}
code {
    font-size: 0.9em;
    white-space: normal;
    overflow-wrap: anywhere;
}
[role="alert"] {
    color: #ad2638;
}
@media (max-width: 760px) {
    .filters,
    .comparison {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
