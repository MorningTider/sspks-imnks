<script setup lang="ts">
import { onMounted, ref } from "vue";
import {
    enqueueBuild,
    latestBuildCandidate,
    listBuildProjects,
    listBuildTasks,
    updateBuildTask,
    type BuildProject,
    type BuildState,
    type BuildTask,
} from "../api/buildTasks";

const failureStages: Record<string, string> = {
    "fetch-source": "拉取源码",
    "build-spk": "构建套件",
    "read-recipe-digest": "读取配方摘要",
    "upload-spk": "上传套件",
};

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
    const id = selected.value;
    if (!id) return;
    return run(async () => {
        const candidate = await latestBuildCandidate(id);
        if (!candidate?.commitSha) {
            throw new Error("请先在套件管理中检测所选项目的上游版本。");
        }
        commit.value = candidate.commitSha;
    });
}

function enqueue() {
    return run(async () => {
        await enqueueBuild(selected.value, commit.value, image.value.trim());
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
    <form class="card" @submit.prevent="enqueue">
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
                >固定镜像
                <input
                    v-model.trim="image"
                    required
                    maxlength="512"
                    placeholder="镜像@sha256:… 或 sha256:…"
            /></label>
            <button type="submit" :disabled="!commit || !image">
                加入构建队列
            </button>
        </fieldset>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy" role="status">正在处理…</p>
    </form>
    <section class="card">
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
                        </td>
                        <td>
                            {{ states[task.state]
                            }}<small v-if="task.artifactId">已入库</small>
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
.build-table {
    overflow-x: auto;
}
</style>
