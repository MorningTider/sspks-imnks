<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from "vue";
import {
    approvePipeline,
    createPipeline,
    enqueueBuild,
    latestBuildCandidate,
    listBuildProjects,
    listBuildPhases,
    type BuildAttemptPhase,
    listBuildTasks,
    listPipelines,
    updateBuildTask,
    type BuildProject,
    type BuildState,
    type BuildTask,
    type PipelineDraft,
    type PipelineRevision,
} from "../api/buildTasks";

defineProps<{ mode: "submit" | "history" }>();
const emit = defineEmits<{ openArtifact: [id: string] }>();

const failureStages: Record<string, string> = {
    claimed: "领取任务",
    "fetch-source": "拉取源码",
    "check-image": "检查构建镜像",
    "build-spk": "执行构建",
    "assemble-spk": "组装 SPK",
    "read-recipe-digest": "读取配方摘要",
    "upload-spk": "上传套件",
};

const selectedTrace = ref<BuildTask>();
const traceDialog = ref<HTMLDialogElement>();
const traceLoading = ref(false);
const traceError = ref("");
const phases = ref<BuildAttemptPhase[]>([]);
const attempts = computed(() => {
    const grouped = new Map<string, BuildAttemptPhase[]>();
    for (const phase of phases.value) {
        const attempt = grouped.get(phase.attemptId) ?? [];
        attempt.push(phase);
        grouped.set(phase.attemptId, attempt);
    }
    return [...grouped.values()];
});

async function showPhases(task: BuildTask) {
    if (traceLoading.value) return;
    selectedTrace.value = task;
    traceLoading.value = true;
    traceError.value = "";
    phases.value = [];
    await nextTick();
    if (!traceDialog.value?.open) traceDialog.value?.showModal();
    try {
        phases.value = (await listBuildPhases(task.id)) ?? [];
    } catch (failure) {
        traceError.value =
            failure instanceof Error ? failure.message : "无法读取阶段时间线。";
    } finally {
        traceLoading.value = false;
    }
}

function closePhases() {
    traceDialog.value?.close();
    selectedTrace.value = undefined;
}

const states: Record<BuildState, string> = {
    QUEUED: "排队中",
    RUNNING: "构建中",
    SUCCEEDED: "成功",
    FAILED: "失败",
    TIMED_OUT: "超时",
    CANCELLED: "已取消",
};
const retryable = new Set<BuildState>(["FAILED", "TIMED_OUT", "CANCELLED"]);
const tasks = ref<BuildTask[]>([]);
const projects = ref<BuildProject[]>([]);
const selected = ref("");
const commit = ref("");
const image = ref("");
const packageVersion = ref("");
const legacy = ref(false);
const revisions = ref<PipelineRevision[]>([]);
const revisionId = ref("");
const revision = computed(() =>
    revisions.value.find((item) => item.id === revisionId.value),
);

function emptyDraft(): PipelineDraft {
    return {
        template: "maven",
        image: "",
        workDirectory: ".",
        artifactPath: "",
        packageInfo: "",
        serviceScript: "",
    };
}

const draft = ref<PipelineDraft>(emptyDraft());
const busy = ref(false);
const error = ref("");
const notice = ref("");

async function run(operation: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        await operation();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "构建操作失败";
    } finally {
        busy.value = false;
    }
}

async function refresh() {
    const [taskList, projectList] = await Promise.all([
        listBuildTasks(),
        listBuildProjects(),
    ]);
    tasks.value = taskList ?? [];
    projects.value = projectList ?? [];
}

function refreshView() {
    return run(refresh);
}

function loadCandidate() {
    commit.value = "";
    packageVersion.value = "";
    revisions.value = [];
    revisionId.value = "";
    draft.value = emptyDraft();
    const id = selected.value;
    if (!id) return;
    return run(async () => {
        revisions.value = (await listPipelines(id)) ?? [];
        revisionId.value = revisions.value[0]?.id ?? "";
        const candidate = await latestBuildCandidate(id);
        if (!candidate?.commitSha) {
            throw new Error("请先在套件管理中检测所选项目的上游版本。");
        }
        commit.value = candidate.commitSha;
    });
}

function copyRevision() {
    if (!revision.value) return;
    const {
        template,
        image,
        workDirectory,
        artifactPath,
        packageInfo,
        serviceScript,
        preUpgrade,
        postUpgrade,
    } = revision.value;
    draft.value = {
        template,
        image,
        workDirectory,
        artifactPath,
        packageInfo,
        serviceScript,
        preUpgrade,
        postUpgrade,
    };
}

function saveRevision() {
    return run(async () => {
        const created = await createPipeline(selected.value, {
            ...draft.value,
            preUpgrade: draft.value.preUpgrade || null,
            postUpgrade: draft.value.postUpgrade || null,
        });
        revisions.value = (await listPipelines(selected.value)) ?? [];
        revisionId.value = created?.id ?? "";
        notice.value = "草稿已保存，请核对修订内容后审批。";
    });
}

function approveRevision() {
    return run(async () => {
        await approvePipeline(selected.value, revisionId.value);
        revisions.value = (await listPipelines(selected.value)) ?? [];
        notice.value = "流水线修订已审批。";
    });
}

function enqueue() {
    return run(async () => {
        await enqueueBuild(
            selected.value,
            commit.value,
            legacy.value ? image.value.trim() : "",
            legacy.value ? undefined : revisionId.value,
            legacy.value ? undefined : packageVersion.value || undefined,
        );
        await refresh();
        notice.value = "任务已提交，可在下方查看状态。";
    });
}

function cancel(task: BuildTask) {
    return run(async () => {
        await updateBuildTask(task.id, "cancel");
        await refresh();
        notice.value = "任务已取消。";
    });
}

function retry(task: BuildTask) {
    return run(async () => {
        await updateBuildTask(task.id, "retry");
        await refresh();
        notice.value = "任务已重新排队。";
    });
}

onMounted(refreshView);
</script>

<template>
    <form v-if="mode === 'submit'" class="card" @submit.prevent="enqueue">
        <h2>提交构建</h2>
        <fieldset class="build-fields" :disabled="busy">
            <label
                >项目
                <select v-model="selected" required @change="loadCandidate">
                    <option value="" disabled>选择已配置的项目</option>
                    <option
                        v-for="project in projects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <label>已检测的提交 <input :value="commit" readonly /></label>
            <label
                >执行方式
                <select v-model="legacy">
                    <option :value="false">平台流水线</option>
                    <option :value="true">仓库自带 .spk/build.sh</option>
                </select>
            </label>
            <label v-if="!legacy"
                >流水线修订
                <select v-model="revisionId">
                    <option value="" disabled>选择修订</option>
                    <option
                        v-for="item in revisions"
                        :key="item.id"
                        :value="item.id"
                    >
                        {{ item.template }} · {{ item.id }} ·
                        {{ item.approvedBy ? "已审批" : "草稿" }}
                    </option>
                </select>
            </label>
            <label v-else
                >固定镜像
                <input
                    v-model.trim="image"
                    required
                    maxlength="512"
                    placeholder="镜像@sha256:… 或 sha256:…"
            /></label>
            <label v-if="!legacy"
                >套件版本
                <input
                    v-model.trim="packageVersion"
                    maxlength="64"
                    placeholder="留空使用 INFO 中的版本"
                />
            </label>
            <button
                type="submit"
                :disabled="!commit || (legacy ? !image : !revision?.approvedBy)"
            >
                加入构建队列
            </button>
        </fieldset>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy" role="status">正在处理…</p>
    </form>
    <section v-if="mode === 'submit' && selected && !legacy" class="card">
        <h2>项目流水线</h2>
        <div v-if="revision">
            <p>
                {{ revision.template }} · {{ revision.workDirectory }} ·
                {{ revision.artifactPath }}
            </p>
            <p>
                <code>{{ revision.image }}</code>
            </p>
            <details open>
                <summary>套件 INFO 与启停脚本</summary>
                <pre>{{ revision.packageInfo }}</pre>
                <pre>{{ revision.serviceScript }}</pre>
                <template v-if="revision.preUpgrade">
                    <p>升级前脚本</p>
                    <pre>{{ revision.preUpgrade }}</pre>
                </template>
                <template v-if="revision.postUpgrade">
                    <p>升级后脚本</p>
                    <pre>{{ revision.postUpgrade }}</pre>
                </template>
            </details>
            <button
                v-if="!revision.approvedBy"
                type="button"
                :disabled="busy"
                @click="approveRevision"
            >
                审批所选修订
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="copyRevision"
            >
                复制到新草稿
            </button>
        </div>
        <form @submit.prevent="saveRevision">
            <fieldset class="build-fields" :disabled="busy">
                <label
                    >构建模板
                    <select v-model="draft.template">
                        <option value="maven">Java · Maven</option>
                        <option value="npm">Node.js · npm</option>
                        <option value="pnpm">Node.js · pnpm</option>
                        <option value="python">Python · wheel</option>
                    </select>
                </label>
                <label
                    >固定镜像
                    <input v-model.trim="draft.image" required maxlength="512"
                /></label>
                <label
                    >工作目录
                    <input
                        v-model.trim="draft.workDirectory"
                        required
                        maxlength="512"
                /></label>
                <label
                    >产物路径
                    <input
                        v-model.trim="draft.artifactPath"
                        required
                        maxlength="512"
                /></label>
                <label
                    >套件 INFO
                    <textarea
                        v-model="draft.packageInfo"
                        placeholder="必填：package、version、arch、os_min_ver、description、maintainer"
                        required
                        maxlength="16384"
                        rows="5"
                    ></textarea>
                </label>
                <label
                    >DSM 启停脚本
                    <textarea
                        v-model="draft.serviceScript"
                        required
                        maxlength="16384"
                        rows="5"
                    ></textarea>
                </label>
                <label
                    >升级前脚本（可选）
                    <textarea
                        v-model="draft.preUpgrade"
                        maxlength="16384"
                        rows="4"
                    ></textarea>
                </label>
                <label
                    >升级后脚本（可选）
                    <textarea
                        v-model="draft.postUpgrade"
                        maxlength="16384"
                        rows="4"
                    ></textarea>
                </label>
                <button type="submit">保存新草稿</button>
            </fieldset>
        </form>
    </section>
    <section v-if="mode === 'history'" class="card">
        <div class="section-head">
            <h2>最近的构建</h2>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="refreshView"
            >
                刷新
            </button>
        </div>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="!tasks.length && !busy" class="empty">暂无构建任务。</p>
        <div v-if="tasks.length" class="build-table">
            <table>
                <thead>
                    <tr>
                        <th>仓库 / 引用</th>
                        <th>提交</th>
                        <th>状态</th>
                        <th>入队时间</th>
                        <th>操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="task in tasks" :key="task.id">
                        <td>
                            {{ task.repository
                            }}<small>{{ task.refName }}</small>
                        </td>
                        <td>
                            <code :title="task.commitSha">{{
                                task.commitSha.slice(0, 12)
                            }}</code>
                            <small v-if="task.packageVersion">
                                SPK {{ task.packageVersion }}
                            </small>
                            <small
                                v-if="task.pipelineRevisionId"
                                :title="task.pipelineRevisionId"
                            >
                                流水线 {{ task.pipelineRevisionId.slice(0, 8) }}
                            </small>
                        </td>
                        <td>
                            {{ states[task.state]
                            }}<small
                                v-if="
                                    task.state === 'RUNNING' && task.heartbeatAt
                                "
                            >
                                最近心跳
                                {{
                                    new Date(
                                        task.heartbeatAt,
                                    ).toLocaleTimeString()
                                }}
                            </small>
                            <small
                                v-if="
                                    task.failureStage &&
                                    failureStages[task.failureStage]
                                "
                            >
                                {{ failureStages[task.failureStage] }}失败
                            </small>
                        </td>
                        <td>
                            <time :datetime="task.queuedAt">{{
                                new Date(task.queuedAt).toLocaleString()
                            }}</time>
                        </td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="traceLoading"
                                @click="showPhases(task)"
                            >
                                阶段时间线
                            </button>
                            <button
                                v-if="task.artifactId"
                                class="secondary"
                                type="button"
                                @click="emit('openArtifact', task.artifactId)"
                            >
                                查看入库套件
                            </button>
                            <button
                                v-if="task.state === 'QUEUED'"
                                class="secondary"
                                type="button"
                                :disabled="busy"
                                @click="cancel(task)"
                            >
                                取消
                            </button>
                            <button
                                v-if="retryable.has(task.state)"
                                class="secondary"
                                type="button"
                                :disabled="busy"
                                @click="retry(task)"
                            >
                                重试
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <dialog
            v-if="selectedTrace"
            ref="traceDialog"
            class="card build-trace"
            @cancel.prevent="closePhases"
            aria-labelledby="build-trace-title"
        >
            <div class="section-head">
                <h3 id="build-trace-title">构建阶段时间线</h3>
                <button type="button" class="secondary" @click="closePhases">
                    关闭
                </button>
            </div>
            <dl class="build-image">
                <dt>源码仓库</dt>
                <dd>{{ selectedTrace.repository }}</dd>
                <dt>源码引用</dt>
                <dd>{{ selectedTrace.refName }}</dd>
                <dt>固定提交</dt>
                <dd>
                    <code>{{ selectedTrace.commitSha }}</code>
                </dd>
                <dt v-if="selectedTrace.pipelineRevisionId">流水线修订</dt>
                <dd v-if="selectedTrace.pipelineRevisionId">
                    <code>{{ selectedTrace.pipelineRevisionId }}</code>
                </dd>
                <dt v-if="selectedTrace.recipeSha256">配方 SHA-256</dt>
                <dd v-if="selectedTrace.recipeSha256">
                    <code>{{ selectedTrace.recipeSha256 }}</code>
                </dd>
                <dt v-if="selectedTrace.packageVersion">SPK 版本</dt>
                <dd v-if="selectedTrace.packageVersion">
                    {{ selectedTrace.packageVersion }}
                </dd>
                <dt>配置镜像</dt>
                <dd>
                    <code>{{ selectedTrace.image }}</code>
                </dd>
                <dt>实际镜像 ID</dt>
                <dd>
                    <code v-if="selectedTrace.actualImageId">{{
                        selectedTrace.actualImageId
                    }}</code><span v-else>未记录</span>
                </dd>
                <dt>实际平台</dt>
                <dd>{{ selectedTrace.actualImagePlatform ?? "未记录" }}</dd>
            </dl>
            <p v-if="traceLoading" role="status">正在读取…</p>
            <p v-else-if="traceError" class="error" role="alert">
                {{ traceError }}
            </p>
            <p v-else-if="!attempts.length">Worker 尚未回传阶段时间线。</p>
            <details
                v-for="(attempt, index) in attempts"
                :key="attempt[0].attemptId"
                :open="index === 0"
            >
                <summary>
                    {{ new Date(attempt[0].finishedAt).toLocaleString() }}
                </summary>
                <ol>
                    <li v-for="phase in attempt" :key="phase.position">
                        {{ failureStages[phase.stage] }} · +{{
                            (phase.elapsedMillis / 1000).toFixed(2)
                        }}
                        秒
                    </li>
                </ol>
            </details>
        </dialog>
    </section>
</template>

<style scoped>
.build-fields {
    display: grid;
    gap: 12px;
    max-width: 38rem;
    border: 0;
    margin: 0;
    padding: 0;
}
.build-fields label {
    display: grid;
    gap: 5px;
}
.build-fields button {
    justify-self: start;
}
pre {
    overflow-x: auto;
    max-height: 16rem;
}
.build-trace {
    width: min(36rem, calc(100% - 2rem));
    max-height: calc(100dvh - 2rem);
    overflow: auto;
    color: inherit;
}
.build-trace::backdrop {
    background: rgb(9 30 37 / 48%);
}
.build-image {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    gap: 8px 12px;
}
.build-image dd {
    margin: 0;
    overflow-wrap: anywhere;
}
.build-trace summary {
    cursor: pointer;
}
.build-table {
    overflow-x: auto;
}
</style>
