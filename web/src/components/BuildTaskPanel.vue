<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from "vue";
import { listAiProviders, type AiProvider } from "../api/aiProviders";
import {
    approvePipeline,
    createPipeline,
    enqueueBuild,
    latestBuildCandidate,
    listBuildProjects,
    listBuildLogs,
    listBuildPhases,
    type BuildAttemptPhase,
    listBuildTasks,
    listPipelines,
    listRecipeCalls,
    listRecipeRepairs,
    type RecipeRepairRecord,
    suggestRecipe,
    repairRecipe,
    recipePolicy,
    updateBuildTask,
    type BuildProject,
    type BuildState,
    type BuildTask,
    type PipelineDraft,
    type PipelineRevision,
    type RecipeSuggestion,
    type RecipeRepair,
    type RecipeCall,
    type RecipePolicy,
} from "../api/buildTasks";

const props = defineProps<{
    mode: "submit" | "history";
    initialTrace?: BuildTask | null;
}>();
const emit = defineEmits<{ openArtifact: [id: string] }>();

const failureStages: Record<string, string> = {
    claimed: "领取任务",
    "fetch-source": "拉取源码",
    "custom-stage-1": "自定义阶段 1",
    "custom-stage-2": "自定义阶段 2",
    "custom-stage-3": "自定义阶段 3",
    "custom-stage-4": "自定义阶段 4",
    "check-image": "检查构建镜像",
    "build-spk": "执行构建",
    "assemble-spk": "组装 SPK",
    "validate-spk": "静态校验 SPK",
    "read-recipe-digest": "读取配方摘要",
    "upload-spk": "上传套件",
};

const selectedTrace = ref<BuildTask>();
const traceDialog = ref<HTMLDialogElement>();
const traceLoading = ref(false);
const traceError = ref("");
const phases = ref<BuildAttemptPhase[]>([]);
const logs = ref<Record<string, string>>({});
const repairHistory = ref<RecipeRepairRecord[]>([]);
const repairStatuses = {
    RUNNING: "生成中",
    FAILED: "生成失败",
    NO_CHANGES: "无改动",
    SUGGESTED: "已生成建议",
};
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
    logs.value = {};
    repairHistory.value = [];
    await nextTick();
    if (!traceDialog.value?.open) traceDialog.value?.showModal();
    try {
        const [taskPhases, taskLogs, taskRepairs] = await Promise.all([
            listBuildPhases(task.id),
            listBuildLogs(task.id),
            task.pipelineRevisionId
                ? listRecipeRepairs(task.projectId, task.id)
                : [],
        ]);
        phases.value = taskPhases ?? [];
        repairHistory.value = taskRepairs ?? [];
        logs.value = Object.fromEntries(
            (taskLogs ?? []).map((log) => [log.attemptId, log.output]),
        );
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
const historyProject = ref("");
const historyState = ref<BuildState | "">("");
const historyProjects = computed(() => {
    const names = new Map(
        projects.value.map((project) => [project.id, project.name]),
    );
    const found = new Map<string, string>();
    for (const task of tasks.value) {
        found.set(task.projectId, names.get(task.projectId) ?? task.repository);
    }
    return [...found].map(([id, name]) => ({ id, name }));
});
const projectHistory = computed(() =>
    tasks.value.filter(
        (task) =>
            !historyProject.value || task.projectId === historyProject.value,
    ),
);
const historyStateCounts = computed(() => {
    const counts = new Map<BuildState, number>();
    for (const task of projectHistory.value) {
        counts.set(task.state, (counts.get(task.state) ?? 0) + 1);
    }
    return counts;
});
const visibleHistory = computed(() =>
    projectHistory.value.filter(
        (task) => !historyState.value || task.state === historyState.value,
    ),
);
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
        stages: [],
    };
}

const draft = ref<PipelineDraft>(emptyDraft());
const busy = ref(false);
const error = ref("");
const notice = ref("");
const providers = ref<AiProvider[]>([]);
const suggestionProvider = ref("");
const suggestionNotes = ref("");
const suggestion = ref<RecipeSuggestion | null>(null);
const failedTaskId = ref("");
const repair = ref<RecipeRepair | null>(null);
const repairableTasks = computed(() =>
    tasks.value.filter(
        (task) =>
            task.projectId === selected.value &&
            task.commitSha === commit.value &&
            task.state === "FAILED" &&
            task.pipelineRevisionId,
    ),
);
const providerError = ref("");
const recipeCalls = ref<RecipeCall[] | null>(null);
const activeRecipePolicy = ref<RecipePolicy | null>(null);
const policyProviders = ref(["", "", ""]);
const dailyCalls = ref(10);
const maxOutputTokens = ref(1600);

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
    suggestion.value = null;
    suggestionNotes.value = "";
    failedTaskId.value = "";
    repair.value = null;
    recipeCalls.value = null;
    fillRecipePolicy(null);
    const id = selected.value;
    if (!id) return;
    return run(async () => {
        revisions.value = (await listPipelines(id)) ?? [];
        revisionId.value = revisions.value[0]?.id ?? "";
        const candidate = await latestBuildCandidate(id);
        commit.value = candidate?.commitSha ?? "";
        fillRecipePolicy(await recipePolicy(id));
    });
}

async function loadSuggestionProviders() {
    try {
        providers.value = ((await listAiProviders()) ?? []).filter(
            (provider) => provider.enabled && provider.credentialConfigured,
        );
    } catch (failure) {
        providerError.value =
            failure instanceof Error ? failure.message : "无法读取 AI 服务。";
    }
}

function generateSuggestion() {
    if (
        !commit.value ||
        (!activeRecipePolicy.value && !suggestionProvider.value)
    )
        return;
    return run(async () => {
        suggestion.value = null;
        repair.value = null;
        const provider = activeRecipePolicy.value
            ? null
            : suggestionProvider.value;
        if (failedTaskId.value) {
            repair.value = await repairRecipe(
                selected.value,
                failedTaskId.value,
                commit.value,
                provider,
                suggestionNotes.value.trim(),
            );
            suggestion.value = repair.value?.suggestion ?? null;
            return;
        }
        suggestion.value = await suggestRecipe(
            selected.value,
            commit.value,
            provider,
            suggestionNotes.value.trim(),
        );
    });
}

function fillRecipePolicy(policy: RecipePolicy | null) {
    activeRecipePolicy.value = policy;
    policyProviders.value = [0, 1, 2].map(
        (index) => policy?.providers[index] ?? "",
    );
    dailyCalls.value = policy?.dailyCalls ?? 10;
    maxOutputTokens.value = policy?.maxOutputTokens ?? 1600;
}

function saveRecipePolicy() {
    return run(async () => {
        fillRecipePolicy(
            await recipePolicy(selected.value, {
                providers: policyProviders.value.filter(Boolean),
                dailyCalls: dailyCalls.value,
                maxOutputTokens: maxOutputTokens.value,
            }),
        );
        notice.value = "模型顺序与预算已保存。";
    });
}

function refreshRecipeCalls() {
    return run(async () => {
        recipeCalls.value = (await listRecipeCalls(selected.value)) ?? [];
    });
}

function applySuggestion() {
    const result = suggestion.value;
    if (
        !result ||
        result.deploymentMode !== "NATIVE" ||
        (!result.template && !repair.value)
    )
        return;
    if (repair.value) {
        if (
            !repair.value.changedFields.length ||
            !revisions.value.some(
                (item) => item.id === repair.value?.originalRevisionId,
            )
        )
            return;
        revisionId.value = repair.value.originalRevisionId;
        copyRevision();
    }
    draft.value = {
        ...draft.value,
        template: result.template ?? draft.value.template,
        workDirectory: result.workDirectory ?? draft.value.workDirectory,
        artifactPath: result.artifactPath ?? draft.value.artifactPath,
        packageInfo: result.packageInfo ?? draft.value.packageInfo,
        serviceScript: result.serviceScript ?? draft.value.serviceScript,
    };
    notice.value = "建议已带入编辑区。请核对镜像、套件配置和脚本后保存草稿。";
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
        stages,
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
        stages: (stages ?? []).map((stage) => ({ ...stage })),
    };
}

function addStage() {
    draft.value.stages.push({
        name: "",
        image: "",
        workDirectory: ".",
        command: "",
        artifactPath: "",
    });
}

function removeStage(index: number) {
    draft.value.stages.splice(index, 1);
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

onMounted(() => {
    void refreshView();
    if (props.initialTrace) void showPhases(props.initialTrace);
    if (props.mode === "submit") void loadSuggestionProviders();
});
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
                        {{ item.template }} · {{ item.id.slice(0, 8) }} ·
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
        <p v-if="selected && !commit && !busy && !error">
            草稿和审批可先完成。提交构建前，请在「上游项目」检测当前提交。
        </p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy" role="status">正在处理…</p>
    </form>
    <section v-if="mode === 'submit' && selected && !legacy" class="card">
        <h2>项目流水线</h2>
        <details>
            <summary>项目模型顺序与预算</summary>
            <form @submit.prevent="saveRecipePolicy">
                <fieldset class="build-fields" :disabled="busy">
                    <label v-for="(_, index) in policyProviders" :key="index">
                        {{ index === 0 ? "首选服务" : "备用服务 " + index }}
                        <select v-model="policyProviders[index]">
                            <option value="">未配置</option>
                            <option
                                v-for="provider in providers"
                                :key="provider.name"
                                :value="provider.name"
                                :disabled="
                                    policyProviders.some(
                                        (name, slot) =>
                                            slot !== index &&
                                            name === provider.name,
                                    )
                                "
                            >
                                {{ provider.name }} · {{ provider.model }}
                            </option>
                        </select>
                    </label>
                    <label
                        >每日调用上限（UTC）
                        <input
                            v-model.number="dailyCalls"
                            type="number"
                            min="1"
                            max="100"
                            required
                        />
                    </label>
                    <label
                        >单次输出令牌上限
                        <input
                            v-model.number="maxOutputTokens"
                            type="number"
                            min="128"
                            max="4096"
                            required
                        />
                    </label>
                    <p>
                        每次尝试都计入预算，包括切换备用服务。清空服务顺序可恢复手动选择。
                    </p>
                    <button type="submit" class="secondary">
                        保存模型策略
                    </button>
                </fieldset>
            </form>
        </details>
        <details v-if="commit">
            <summary>AI 候选配方</summary>
            <fieldset class="build-fields" :disabled="busy">
                <p v-if="providerError" class="error" role="alert">
                    {{ providerError }}
                </p>
                <p v-else-if="!providers.length">
                    请先在 AI 配置中启用服务并配置密钥。
                </p>
                <p v-else-if="activeRecipePolicy">
                    已保存的调用顺序：{{
                        activeRecipePolicy.providers.join(" → ")
                    }}
                </p>
                <label v-else>
                    模型服务
                    <select v-model="suggestionProvider">
                        <option value="">选择服务</option>
                        <option
                            v-for="provider in providers"
                            :key="provider.name"
                            :value="provider.name"
                        >
                            {{ provider.name }} · {{ provider.model }}
                        </option>
                    </select>
                </label>
                <label>
                    {{
                        failedTaskId ? "确认发送的失败日志片段" : "项目补充说明"
                    }}
                    <textarea
                        v-model="suggestionNotes"
                        :maxlength="failedTaskId ? 1200 : 2000"
                        rows="3"
                    />
                </label>
                <label v-if="repairableTasks.length">
                    根据失败任务修复
                    <select v-model="failedTaskId">
                        <option value="">生成新建议</option>
                        <option
                            v-for="task in repairableTasks"
                            :key="task.id"
                            :value="task.id"
                        >
                            {{ task.id.slice(0, 8) }} ·
                            {{ task.failureStage ?? "构建失败" }}
                        </option>
                    </select>
                </label>
                <p>
                    生成时向所选服务发送静态分析（含依赖名称）和填写的说明或日志。请先移除凭证等敏感信息。
                </p>
                <button
                    type="button"
                    :disabled="
                        (!activeRecipePolicy && !suggestionProvider) ||
                        (!!failedTaskId &&
                            (!suggestionNotes.trim() ||
                                suggestionNotes.length > 1200))
                    "
                    @click="generateSuggestion"
                >
                    生成建议
                </button>
                <template v-if="suggestion">
                    <p>
                        {{ suggestion.model }} ·
                        {{
                            {
                                NATIVE: "原生",
                                CONTAINER: "容器",
                                UNDETERMINED: "待确认",
                            }[suggestion.deploymentMode]
                        }}
                    </p>
                    <p>{{ suggestion.summary }}</p>
                    <p v-if="suggestion.template">
                        候选模板 {{ suggestion.template }}
                    </p>
                    <p v-if="repair">
                        原修订 <code>{{ repair.originalRevisionId }}</code> ·
                        {{
                            repair.changedFields.length
                                ? "建议修改 " + repair.changedFields.join("、")
                                : "无可应用的修改"
                        }}
                        · 剩余 {{ repair.remaining }} 次
                    </p>
                    <button
                        v-if="
                            (suggestion.template || repair) &&
                            suggestion.deploymentMode === 'NATIVE'
                        "
                        type="button"
                        class="secondary"
                        @click="applySuggestion"
                    >
                        带入新修订编辑区
                    </button>
                </template>
                <button
                    type="button"
                    class="secondary"
                    @click="refreshRecipeCalls"
                >
                    查看调用记录
                </button>
                <p v-if="recipeCalls && !recipeCalls.length">暂无调用记录。</p>
                <ul v-else-if="recipeCalls">
                    <li v-for="call in recipeCalls" :key="call.id">
                        {{ new Date(call.startedAt).toLocaleString() }} ·
                        {{ call.provider }}／{{ call.model }} ·
                        {{ call.commitSha.slice(0, 8) }} ·
                        {{
                            {
                                RUNNING: "进行中",
                                SUCCEEDED: "成功",
                                FAILED: "失败",
                            }[call.status]
                        }}
                        · {{ call.elapsedMillis }} 毫秒
                        <template
                            v-if="
                                call.promptTokens !== null ||
                                call.completionTokens !== null
                            "
                        >
                            · 输入 {{ call.promptTokens ?? "未报告" }}／输出
                            {{ call.completionTokens ?? "未报告" }}令牌
                        </template>
                        <template v-else> · 用量未报告</template>
                        <template v-if="call.errorCode">
                            · {{ call.errorCode }}</template
                        >
                    </li>
                </ul>
            </fieldset>
        </details>
        <div v-if="revision">
            <h3>所选修订</h3>
            <p>
                <code>{{ revision.id }}</code>
                <span> · 配置格式 v{{ revision.schemaVersion ?? 1 }}</span>
                <span v-if="revision.approvedBy">
                    · 审批人 {{ revision.approvedBy }}
                </span>
                <span v-else> · 待审批</span>
            </p>
            <p>
                {{ revision.template }} · {{ revision.workDirectory }} ·
                {{ revision.artifactPath }}
            </p>
            <p>
                <code>{{ revision.image }}</code>
            </p>
            <details v-for="(stage, index) in revision.stages" :key="index">
                <summary>{{ index + 1 }}. {{ stage.name }}</summary>
                <p>
                    <code>{{ stage.image }}</code>
                </p>
                <p>
                    工作目录 {{ stage.workDirectory }} · 归档
                    {{ stage.artifactPath }}
                </p>
                <pre class="build-output">{{ stage.command }}</pre>
            </details>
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
            <h3>新建修订</h3>
            <fieldset class="build-fields" :disabled="busy">
                <fieldset
                    v-for="(stage, index) in draft.stages"
                    :key="index"
                    class="build-fields"
                >
                    <legend>自定义阶段 {{ index + 1 }}</legend>
                    <label
                        >阶段名称<input
                            v-model.trim="stage.name"
                            maxlength="40"
                            required
                    /></label>
                    <label
                        >固定构建镜像<input
                            v-model.trim="stage.image"
                            maxlength="512"
                            required
                    /></label>
                    <label
                        >工作目录<input
                            v-model.trim="stage.workDirectory"
                            maxlength="512"
                            required
                    /></label>
                    <label
                        >执行命令<textarea
                            v-model="stage.command"
                            maxlength="16384"
                            rows="4"
                            required
                        />
                    </label>
                    <label
                        >归档产物路径<input
                            v-model.trim="stage.artifactPath"
                            maxlength="512"
                            required
                    /></label>
                    <button
                        type="button"
                        class="secondary"
                        @click="removeStage(index)"
                    >
                        移除此阶段
                    </button>
                </fieldset>
                <button
                    v-if="draft.stages.length < 4"
                    type="button"
                    class="secondary"
                    @click="addStage"
                >
                    添加前置阶段
                </button>
                <p v-if="draft.stages.length">
                    按列表顺序执行。上一阶段归档以只读方式挂载到
                    <code>/stage-input</code>。
                </p>
                <label
                    >构建模板
                    <select v-model="draft.template">
                        <option value="maven">Java · Maven</option>
                        <option value="npm">Node.js · npm</option>
                        <option value="pnpm">Node.js · pnpm</option>
                        <option value="python">Python · wheel</option>
                        <option value="compose">Compose · 容器运行</option>
                    </select>
                </label>
                <p v-if="draft.template === 'compose'">
                    项目需允许容器运行。产物路径填写 Compose 文件，INFO 声明
                    ContainerManager&gt;=1432。 DSM
                    管理容器启停，套件脚本负责应用准备和状态检查。
                </p>
                <label
                    >固定构建镜像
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
        <div v-if="tasks.length" class="build-history-filters">
            <label>
                项目
                <select v-model="historyProject">
                    <option value="">全部项目</option>
                    <option
                        v-for="project in historyProjects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <label>
                状态
                <select v-model="historyState">
                    <option value="">
                        全部状态（{{ projectHistory.length }}）
                    </option>
                    <option
                        v-for="(label, state) in states"
                        :key="state"
                        :value="state"
                    >
                        {{ label }}（{{ historyStateCounts.get(state) ?? 0 }}）
                    </option>
                </select>
            </label>
        </div>
        <p v-if="tasks.length && !visibleHistory.length" class="empty">
            没有符合筛选条件的构建任务。
        </p>
        <div v-if="visibleHistory.length" class="build-table">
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
                    <tr v-for="task in visibleHistory" :key="task.id">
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
                <details
                    v-if="logs[attempt[0].attemptId]"
                    :open="index === 0 && Boolean(selectedTrace?.failureStage)"
                >
                    <summary>构建输出</summary>
                    <pre class="build-output">{{
                        logs[attempt[0].attemptId]
                    }}</pre>
                </details>
            </details>
            <section v-if="repairHistory.length" aria-label="AI 修复历史">
                <h4>AI 修复历史</h4>
                <details v-for="record in repairHistory" :key="record.id">
                    <summary>
                        {{ new Date(record.startedAt).toLocaleString() }} ·
                        {{ repairStatuses[record.status] }}
                    </summary>
                    <p>
                        原流水线修订
                        <code>{{ record.originalRevisionId }}</code>
                    </p>
                    <div v-for="(change, field) in record.changes" :key="field">
                        <h5>{{ field }}</h5>
                        <p>原值</p>
                        <pre class="build-output">{{
                            change.before ?? "未设置"
                        }}</pre>
                        <p>建议值</p>
                        <pre class="build-output">{{ change.after }}</pre>
                    </div>
                </details>
            </section>
        </dialog>
    </section>
</template>

<style scoped>
.build-output {
    max-height: 24rem;
    overflow: auto;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}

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
.build-history-filters {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
    margin: 12px 0 16px;
}
.build-history-filters label {
    display: grid;
    gap: 4px;
    width: min(100%, 15rem);
}
.build-table {
    overflow-x: auto;
}
</style>
