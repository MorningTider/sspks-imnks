<script setup lang="ts">
import { listWorkers } from "../api/buildEnvironment";
import RecipeReplay from "./RecipeReplay.vue";
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import RecipeInputFields from "./RecipeInputFields.vue";
import { chooseRecipe } from "../utils/recipeSelection";
import ContainerInsights from "./ContainerInsights.vue";
import {
    isNativeExport,
    layerCache,
    parseInputs,
    withRuntimeDependency,
    withCache,
    suggestInfo,
    composeService,
    composeDependency,
    type ContainerInsight,
} from "../utils/containerRecipes";
import StageLimitsEditor from "./StageLimitsEditor.vue";
import { useTargetProfile } from "../utils/targetProfile";
import { readAutomation, type Environment } from "../api/automation";
import {
    resolveToolchain,
    type ToolchainPlatform,
} from "../api/toolchainResolution";
import { readInfoField, writeInfoField } from "../utils/packageInfo";
import {
    automaticPresetLock,
    platformForArchitecture,
    toolchainLabel,
    versionLockLabel,
} from "../utils/toolVersions";
import {
    analyzeCandidate,
    type RecipeCandidate,
} from "../utils/recipeCandidates";
import PlatformDateTime from "./PlatformDateTime.vue";
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatDateTime } from "../utils/dateTime";
import { defineAsyncComponent } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import WorkflowBuildMonitor from "./WorkflowBuildMonitor.vue";
import {
    buildStates as states,
    phaseLabel,
    isVerificationBuild,
} from "../utils/buildDisplay";
import PackageInfoEditor from "./PackageInfoEditor.vue";
import UpgradePolicyFields from "./UpgradePolicyFields.vue";
import { checkPackageInfo } from "../utils/packageInfoValidation";
import BuildPackageMetadataFields from "./BuildPackageMetadataFields.vue";
import WorkflowGraph from "./WorkflowGraph.vue";
import type {
    WorkflowKind,
    WorkflowPosition,
    WorkflowStep,
} from "../api/upstreamWorkflow";
import { computed, onMounted, ref, watch } from "vue";
import { listAiProviders, type AiProvider } from "../api/aiProviders";
import {
    approvePipeline,
    createPipeline,
    deleteBuildTask,
    enqueueBuild,
    latestBuildCandidate,
    listBuildProjects,
    listBuildTasks,
    listBuildHistory,
    listBuildRecipes,
    listPipelines,
    loadBuildRecipe,
    listRecipeCalls,
    publishBuildRecipe,
    type BuildRecipeVersion,
    type RecipeConfiguration,
    suggestRecipe,
    repairRecipe,
    recipePolicy,
    updateBuildTask,
    type BuildProject,
    type BuildState,
    type BuildTask,
    type BuildHistory,
    type PipelineDraft,
    type PipelineStage,
    stageLimits,
    type StepExecutor,
    type PipelineRevision,
    type RecipeSuggestion,
    type RecipeRepair,
    type RecipeCall,
    type RecipePolicy,
} from "../api/buildTasks";
import {
    nativeServiceScript,
    nativeUpgradePolicy,
} from "../utils/nativeServiceScript";

const defaultTarget = useTargetProfile();
const props = defineProps<{
    mode: "submit" | "history";
    initialTrace?: BuildTask | null;
    initialAttemptId?: string;
    initialKeyword?: string;
    initialProjectId?: string;
    initialRevisionId?: string;
    embedded?: boolean;
    compact?: boolean;
    applicationOnly?: boolean;
    embeddedView?: "steps" | "package";
    manual?: boolean;
}>();
const emit = defineEmits<{
    openArtifact: [id: string];
    openHistory: [task: BuildTask];
    openUpstream: [];
    revisionApproved: [revision: PipelineRevision];
    editorView: [view: "steps" | "package"];
    manualClosed: [];
}>();

const ScriptCodeEditor = defineAsyncComponent(
    () => import("./ScriptCodeEditor.vue"),
);

const executorLabels: Record<StepExecutor, string> = {
    shell: "Shell (Bash)",
    "buildkit-shell": "隔离 BuildKit (Bash)",
    "test-shell": "项目测试 (Bash)",
    "python-script": "Python 3 脚本",
    maven: "Maven",
    npm: "npm",
    pnpm: "pnpm",
    python: "Python wheel",
    compose: "Compose（群晖容器运行）",
};

const revisionLabels = { ...executorLabels, package: "生成 SPK" };

type StepDraft = PipelineStage & { stepKey: string; inputSteps: string[] };
type PipelineEditor = Omit<PipelineDraft, "stages" | "packageStep"> & {
    stages: StepDraft[];
    packageStep: string;
};

const presets = ref<Environment[]>([]);
const presetError = ref("");
async function loadPresets() {
    try {
        presets.value = (await readAutomation())?.environments ?? [];
    } catch (e) {
        presetError.value = e instanceof Error ? e.message : "无法读取环境预设";
    }
}
function applyEnvironment(step: StepDraft, event: Event) {
    const input = event.target as HTMLSelectElement;
    const preset = presets.value.find((item) => item.name === input.value);
    input.value = "";
    if (!preset || step.autoToolchain) return;
    copyEnvironment(step, preset);
}
function copyEnvironment(step: StepDraft, preset: Environment) {
    if (step.executor !== preset.executor) {
        step.executor = preset.executor;
        changeStepExecutor(step);
    }
    for (const [key] of stageLimits) step[key] = preset[key] ?? null;
    step.image = preset.image;
    step.dependencyArchiveSha256 = preset.dependency || null;
    if (preset.dependency) step.dependencyInput = null;
}
function fixImage(step: StepDraft) {
    delete step.autoToolchain;
    delete step.toolchainLock;
    notice.value =
        "已保留当前镜像摘要，后续提交不再自动匹配工具。请确认镜像内已包含所需工具。";
}

function runsScript(executor: StepExecutor) {
    return (
        executor === "shell" ||
        executor === "buildkit-shell" ||
        executor === "python-script" ||
        executor === "test-shell"
    );
}

function usesNodeScript(executor: StepExecutor) {
    return executor === "npm" || executor === "pnpm";
}

function producesArtifact(step: StepDraft) {
    return step.executor !== "test-shell";
}

const selectedTrace = ref<BuildTask>();
const traceOpen = ref(false);

function showPhases(task: BuildTask) {
    selectedTrace.value = task;
    traceOpen.value = true;
}

const retryable = new Set<BuildState>([
    "FAILED",
    "TIMED_OUT",
    "CANCELLED",
    "OUTPUT_DELETED",
]);
const tasks = ref<BuildTask[]>([]);
const projects = ref<BuildProject[]>([]);
const historyProject = ref("");
const historyState = ref<BuildState | "">("");
const onlineTargets = ref<Set<string>>();
const workerLoadError = ref("");

async function refreshWorkerTargets() {
    workerLoadError.value = "";
    onlineTargets.value = undefined;
    if (!buildHistory.value?.items.some((task) => task.state === "QUEUED"))
        return;
    try {
        const workers = (await listWorkers()) ?? [];
        const cutoff = Date.now() - 90000;
        onlineTargets.value = new Set(
            workers
                .filter(
                    (worker) =>
                        worker.name === "local" || worker.lastSeen >= cutoff,
                )
                .map((worker) => worker.targetPlatform ?? "linux/amd64"),
        );
    } catch {
        workerLoadError.value =
            "无法读取在线 Worker 架构，暂时无法判定排队原因。";
    }
}

const buildHistory = ref<BuildHistory>();
const historyProjectNames = computed(
    () =>
        new Map(
            buildHistory.value?.projects.map((project) => [
                project.id,
                project.name,
            ]),
        ),
);
const historyStateCounts = computed(
    () =>
        new Map(
            buildHistory.value?.stateCounts.map((entry) => [
                entry.state,
                entry.count,
            ]),
        ),
);
const historyProjectTotal = computed(
    () =>
        buildHistory.value?.stateCounts.reduce(
            (sum, entry) => sum + entry.count,
            0,
        ) ?? 0,
);
const historyPageCount = computed(() =>
    buildHistory.value
        ? Math.max(
              1,
              Math.ceil(buildHistory.value.total / buildHistory.value.pageSize),
          )
        : 1,
);
const selected = ref("");
const selectedProject = computed(() =>
    projects.value.find((project) => project.id === selected.value),
);
const submitOpen = ref(false);
const pipelineOpen = ref(false);
const submittedTask = ref<BuildTask>();
const approvedRevisions = computed(() =>
    revisions.value.filter(
        (item) =>
            item.approvedBy && item.template !== "package" && item.packageInfo,
    ),
);
function requiresWorkflowInputs(item: PipelineRevision) {
    return item.stages.some((stage) => !!stage.dependencyInput);
}

const commit = ref("");
const image = ref("");
const packageVersion = ref("");
const applicationVersion = ref("");
const upstreamVersion = ref("");
const legacy = ref(false);
const revisions = ref<PipelineRevision[]>([]);
const revisionId = ref("");
const revision = computed(() =>
    revisions.value.find((item) => item.id === revisionId.value),
);
const sourceProjectId = ref("");
const sourceRevisions = ref<PipelineRevision[] | null>(null);
const sourceRevisionId = ref("");
const buildRecipes = ref<BuildRecipeVersion[]>([]);
const recipeKey = ref("");
const recipeChoice = ref("");
const chosenRecipe = computed(() =>
    buildRecipes.value.find(
        (recipe) =>
            recipeChoice.value === recipe.recipeKey + "/" + recipe.version,
    ),
);
const sourceProjects = computed(() =>
    projects.value.filter((project) => project.id !== selected.value),
);

function newStep(stepKey: string): StepDraft {
    return {
        stepKey,
        executor: "maven",
        inputSteps: [],
        name: "",
        image: "",
        workDirectory: ".",
        command: "",
        artifactPath: "",
    };
}

function emptyDraft(): PipelineEditor {
    return {
        packageStep: "step-1",
        packageInfo: "",
        serviceScript: "",
        stages: [newStep("step-1")],
    };
}

const draft = ref<PipelineEditor>(emptyDraft());
const originalInfo = ref("");
const metadata = ref<InstanceType<typeof BuildPackageMetadataFields>>();
const attributes = ref<InstanceType<typeof PackageInfoEditor>>();
const infoIssues = computed(() =>
    buildOnly.value
        ? []
        : checkPackageInfo(
              draft.value.packageInfo,
              originalInfo.value,
              false,
              packageSource.value?.executor === "compose",
          ),
);
const infoInvalid = computed(
    () =>
        !!attributes.value?.invalidName ||
        infoIssues.value.some((issue) => issue.severity === "error"),
);
const draftSelection = ref("");
const packagingSelected = ref(false);
const stageTab = ref<"settings" | "ports">("settings");
const choosingPackageOutput = ref(false);
const selectedDraftKey = computed(
    () =>
        draft.value.stages.find((step) => step.stepKey === draftSelection.value)
            ?.stepKey ?? draft.value.stages[0]?.stepKey,
);
const stagePositions = ref<Record<string, WorkflowPosition>>({});
const draftGraph = computed<WorkflowStep[]>(() =>
    draft.value.stages.map((step, index) => {
        const row = Math.floor(index / 3);
        const column = row % 2 ? 2 - (index % 3) : index % 3;
        return {
            id: step.stepKey,
            kind: "SCRIPT",
            name: step.name || executorLabels[step.executor],
            value: "",
            after: step.inputSteps,
            position: stagePositions.value[step.stepKey] ?? {
                x: 32 + column * 228,
                y: 26 + row * 128,
            },
        };
    }),
);
const stageLabels = {
    SCRIPT: { name: "构建步骤", output: "步骤产物", color: "teal" },
} satisfies Partial<
    Record<WorkflowKind, { name: string; output: string; color: string }>
>;

function stageStatus(index: number) {
    const step = draft.value.stages[index];
    if (draft.value.packageStep === step?.stepKey)
        return "应用产物 · 交给生成 SPK";
    return step ? executorLabels[step.executor] : "";
}

function moveStageOnCanvas(key: string, position: WorkflowPosition) {
    stagePositions.value[key] = position;
}

function resetStageCanvas() {
    stagePositions.value = {};
}

function connectStage(from: string, to: string) {
    const index = draft.value.stages.findIndex((step) => step.stepKey === to);
    const target = draft.value.stages[index];
    if (
        !target ||
        !earlierArtifactSteps(index).some((step) => step.stepKey === from)
    ) {
        error.value = "路径需要连接到后续步骤，源步骤必须产出归档。";
        return;
    }
    if (!target.inputSteps.includes(from)) target.inputSteps.push(from);
    error.value = "";
}

function disconnectStage(from: string, to: string) {
    const target = draft.value.stages.find((step) => step.stepKey === to);
    if (target)
        target.inputSteps = target.inputSteps.filter((key) => key !== from);
}

function removeStageFromCanvas(key: string) {
    if (draft.value.stages.length < 2) return;
    const index = draft.value.stages.findIndex((step) => step.stepKey === key);
    if (index >= 0) removeStage(index);
}

watch(
    () => props.embeddedView,
    (view) => {
        if (view) packagingSelected.value = view === "package";
    },
    { immediate: true },
);

function selectDraftStep(key: string) {
    if (draftSelection.value !== key) stageTab.value = "settings";
    draftSelection.value = key;
    packagingSelected.value = false;
    emit("editorView", "steps");
}

function selectPackaging() {
    choosingPackageOutput.value = false;
    packagingSelected.value = true;
    if (!props.applicationOnly) emit("editorView", "package");
}

function usePackageOutput(step: StepDraft) {
    if (!producesArtifact(step)) return;
    draft.value.packageStep = step.stepKey;
    selectPackaging();
}

function changePackageOutput() {
    choosingPackageOutput.value = false;
}
function stepName(key: string) {
    const step = draft.value.stages.find((item) => item.stepKey === key);
    return step?.name || key;
}

const artifactSteps = computed(() =>
    draft.value.stages.filter(producesArtifact),
);
const packageSource = computed(() =>
    artifactSteps.value.find(
        (step) => step.stepKey === draft.value.packageStep,
    ),
);
const nativeExport = computed(() => isNativeExport(packageSource.value));
const buildOnly = computed(
    () =>
        props.applicationOnly &&
        packageSource.value?.executor !== "compose" &&
        !nativeExport.value,
);
const busy = ref(false);
const error = ref("");
const nativeStartCommand = ref("");
const nativeDataDirectory = ref("");
const nativeReadinessCommand = ref("");
const nativeReadinessTimeout = ref(180);

function generateNativeServiceScript() {
    error.value = "";
    try {
        draft.value.serviceScript = nativeServiceScript(
            nativeStartCommand.value,
            nativeDataDirectory.value,
            nativeReadinessCommand.value,
            nativeReadinessTimeout.value,
            nativeExport.value ? "sspks-native" : ".",
        );
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法生成启停脚本。";
    }
}
function generateProtectedService() {
    if (draft.value.upgradePolicy || buildOnly.value) return;
    generateNativeServiceScript();
    if (error.value) return;
    draft.value.upgradePolicy = nativeUpgradePolicy(nativeDataDirectory.value);
    draft.value.cleanupAfterUpgrade = false;
}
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
            !isVerificationBuild(task) &&
            !task.replay &&
            (task.pipelineRevisionId || task.scriptRepairable),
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
    if (props.mode === "history") {
        await reloadHistory();
        return;
    }
    const [taskList, projectList] = await Promise.all([
        props.embedded ? Promise.resolve([]) : listBuildTasks(),
        listBuildProjects(),
    ]);
    tasks.value = taskList ?? [];
    projects.value = projectList ?? [];
}

async function reloadHistory(page = buildHistory.value?.page ?? 1) {
    buildHistory.value =
        (await listBuildHistory(
            historyProject.value,
            historyState.value,
            page,
        )) ?? undefined;
    await refreshWorkerTargets();
}

function refreshView() {
    return run(() => reloadHistory());
}

function filterHistory() {
    return run(() => reloadHistory(1));
}

function moveHistoryPage(offset: -1 | 1) {
    const current = buildHistory.value?.page ?? 1;
    return run(() => reloadHistory(current + offset));
}

function loadCandidate() {
    toolchainTarget.value = "linux/amd64";
    commit.value = "";
    packageVersion.value = "";
    applicationVersion.value = "";
    upstreamVersion.value = "";
    revisions.value = [];
    revisionId.value = "";
    sourceProjectId.value = "";
    sourceRevisions.value = null;
    sourceRevisionId.value = "";
    recipeChoice.value = "";
    recipeKey.value = "";
    draft.value = emptyDraft();
    originalInfo.value = "";
    resetStageCanvas();
    nativeStartCommand.value = "";
    nativeDataDirectory.value = "";
    nativeReadinessCommand.value = "";
    nativeReadinessTimeout.value = 180;
    suggestion.value = null;
    suggestionNotes.value = "";
    failedTaskId.value = "";
    repair.value = null;
    recipeCalls.value = null;
    fillRecipePolicy(null);
    const id = selected.value;
    if (!id) return;
    return run(async () => {
        const [options, candidate] = await Promise.all([
            listPipelines(id),
            selectedProject.value?.source === "WORKSPACE"
                ? Promise.resolve(null)
                : latestBuildCandidate(id),
        ]);
        revisions.value = (options ?? []).filter(
            (item) =>
                item.template !== "package" &&
                (props.applicationOnly || item.packageInfo),
        );
        revisionId.value = pipelineOpen.value
            ? (revisions.value.find(
                  (item) => item.id === props.initialRevisionId,
              )?.id ??
              revisions.value[0]?.id ??
              "")
            : (approvedRevisions.value.find(
                  (item) => !requiresWorkflowInputs(item),
              )?.id ?? "");
        applyCandidate(candidate);
        if (props.embedded && revision.value) copyRevision();
        if (pipelineOpen.value) await loadPipelineOptions(id);
    });
}

const detected = ref<RecipeCandidate[]>([]);
const toolchainTarget = ref<ToolchainPlatform>("linux/amd64");
const packageArch = computed(() =>
    buildOnly.value ? "" : readInfoField(draft.value.packageInfo, "arch"),
);
const insights = ref<ContainerInsight[]>([]);
function changeCache(step: StepDraft, event: Event) {
    step.command = withCache(
        step.command,
        (event.target as HTMLInputElement).checked,
    );
}
function selectPreset(step: StepDraft) {
    const matches = presets.value.filter(
        (item) => item.executor === step.executor && !item.dependency,
    );
    if (!step.image && matches.length === 1) {
        step.image = matches[0].image;
        for (const [key] of stageLimits) step[key] = matches[0][key] ?? null;
    }
}
function linkCompose(
    step: StepDraft,
    item: RecipeCandidate,
    existing?: StepDraft,
) {
    let key = "compose";
    for (
        let counter = 1;
        draft.value.stages.some((entry) => entry.stepKey === key);
        counter++
    )
        key = "compose-" + counter;
    const bundle = existing ?? newStep(key);
    bundle.name = "归档 Compose 服务";
    bundle.executor = "compose";
    bundle.inputSteps = [step.stepKey];
    bundle.artifactPath =
        "input:" + step.stepKey + "/sspks-bundle/compose.yaml";
    selectPreset(bundle);
    if (!bundle.image) bundle.image = step.image;
    if (!existing)
        draft.value.stages.splice(
            draft.value.stages.indexOf(step) + 1,
            0,
            bundle,
        );
    draft.value.packageStep = bundle.stepKey;
    if (
        !draft.value.serviceScript &&
        !/^\s*adminport\s*=/m.test(draft.value.packageInfo)
    )
        draft.value.serviceScript = composeService(item.port ?? "");
    notice.value =
        "已绑定 Compose 输出。请核对两个步骤的固定镜像、SPK 信息和状态检查，再保存修订。";
}

const executable = ref("");
const parameters = ref("");
const files = ref("");
watch([executable, parameters, files], resetAnalysis, { flush: "sync" });
watch(selected, () => {
    executable.value = "";
    parameters.value = "";
    files.value = "";
});
const detectionNotes = ref<string[]>([]);
const recommended = ref<RecipeCandidate>();
const selectionReason = ref("");
let analysisVersion = 0;
function resetAnalysis() {
    analysisVersion++;
    recommended.value = undefined;
    selectionReason.value = "";
    detected.value = [];
    insights.value = [];
    detectionNotes.value = [];
}
watch([selected, commit], resetAnalysis, { flush: "sync" });
watch(
    failedTaskId,
    () => {
        suggestion.value = null;
        repair.value = null;
    },
    { flush: "sync" },
);
function analyzeLayout(step?: StepDraft) {
    const id = selected.value;
    return run(async () => {
        resetAnalysis();
        const pending = analysisVersion;
        if (!commit.value) {
            const candidate = await latestBuildCandidate(id, true);
            if (pending !== analysisVersion || selected.value !== id) return;
            applyCandidate(candidate);
        }
        const sha = commit.value;
        if (!sha)
            throw new Error("未获得可分析的上游提交，请检查上游版本配置。");
        const active = analysisVersion;
        const result = await analyzeCandidate(
            id,
            sha,
            parseInputs(executable.value, parameters.value, files.value),
        );
        if (
            active !== analysisVersion ||
            selected.value !== id ||
            commit.value !== sha
        )
            return;
        detected.value = result.items;
        insights.value = result.containers;
        detectionNotes.value = result.notes;
        const choice = chooseRecipe(
            detected.value,
            result.composeFiles,
            result.truncated,
        );
        recommended.value = choice.item;
        selectionReason.value = choice.reason;
        if (step && choice.item) await selectLayout(step, choice.item);
    });
}
function useLayout(step: StepDraft, item: RecipeCandidate) {
    return run(() => selectLayout(step, item));
}
async function matchTools(step: StepDraft, item: RecipeCandidate) {
    if (
        !item.tools?.length ||
        item.incomplete ||
        step.image ||
        step.dependencyArchiveSha256 ||
        step.dependencyInput
    )
        return;
    const platform = packageArch.value
        ? platformForArchitecture(packageArch.value)
        : toolchainTarget.value;
    const match = await resolveToolchain(item.template, platform, item.tools);
    if (
        !detected.value.includes(item) ||
        !draft.value.stages.includes(step) ||
        step.executor !== item.executor ||
        step.workDirectory !== item.workDirectory ||
        step.image
    )
        return;
    if (match.environment) {
        if (match.environment.executor !== step.executor)
            throw new Error("预设与当前执行器不匹配，请手动指定镜像。");
        copyEnvironment(step, match.environment);
        const pin = automaticPresetLock(
            item.template,
            match.lock,
            match.environment.dependency,
        );
        if (pin) Object.assign(step, pin);
        notice.value =
            (pin ? "已自动匹配预设 " : "已套用固定预设 ") +
            match.environment.name +
            "，请核对后保存修订。";
    } else {
        step.image = match.image;
        step.autoToolchain = item.template;
        step.toolchainLock = match.lock;
        notice.value = "已按当前提交锁定工具版本，请核对后保存修订。";
    }
}
async function selectLayout(step: StepDraft, item: RecipeCandidate) {
    if (item.runtime && !item.launch) {
        error.value = item.hint;
        return;
    }
    if (
        step.autoToolchain &&
        (step.autoToolchain.replace(/^preset:/, "") !== item.template ||
            step.workDirectory !== item.workDirectory)
    ) {
        error.value =
            "当前工具版本锁绑定了其他模板或目录。请先改用固定镜像，再调整构建入口。";
        return;
    }
    const existing = draft.value.stages.find(
        (entry) =>
            entry.executor === "compose" &&
            entry.artifactPath ===
                "input:" + step.stepKey + "/sspks-bundle/compose.yaml",
    );
    if (item.compose && !existing && draft.value.stages.length >= 12) {
        error.value = "Compose 需要增加一个归档步骤，当前已达 12 步上限。";
        return;
    }
    if (existing && !item.compose) {
        error.value = "当前步骤已绑定 Compose 归档，请先移除关联的归档步骤。";
        return;
    }
    if (
        (item.compose || step.command || step.artifactPath || step.image) &&
        !(await confirmAdmin({
            title: "替换步骤配置",
            message: item.compose
                ? "将替换当前步骤，绑定 Compose 归档和套件依赖。请确认端口映射、命名卷、清单内的明文配置和外部镜像可以随包分发。" +
                  (item.convert
                      ? "明确选择的只读文件将随包分发。其余相对目录将转成命名卷，非空时会阻止构建。"
                      : "") +
                  (item.optional ? "将下载固定摘要的外部镜像并随包分发。" : "")
                : "将替换执行器、命令、工作目录和产物路径。执行器变化时还会清空旧镜像和依赖绑定。",
            confirmLabel: "套用候选",
        }))
    )
        return;
    if (!detected.value.includes(item) || !draft.value.stages.includes(step))
        return;
    if (step.executor !== item.executor) {
        step.image = "";
        step.dependencyArchiveSha256 = null;
        step.dependencyInput = null;
    }
    Object.assign(step, {
        executor: item.executor,
        workDirectory: item.workDirectory,
        command: item.command,
        artifactPath: item.artifactPath,
    });
    if (!step.name)
        step.name = item.compose
            ? "准备 Compose 服务"
            : "构建 " + item.template.replace(" · ", " ");
    if (!item.tools?.length) selectPreset(step);
    if (item.compose) linkCompose(step, item, existing);
    else if (item.launch && step.stepKey === draft.value.packageStep) {
        nativeStartCommand.value = item.launch;
        nativeDataDirectory.value = "data";
        nativeReadinessCommand.value = "";
        if (!draft.value.serviceScript.trim()) {
            generateNativeServiceScript();
            notice.value =
                "已生成原生构建步骤、数据目录和启停脚本，请核对运行配置并保存修订。";
        } else {
            notice.value =
                "已保留现有启停脚本。若入口有变化，可在运行配置中按新命令重新生成脚本。";
        }
    } else {
        notice.value =
            "已生成构建步骤。保留现有运行配置，请核对应用入口及依赖。";
    }
    if (
        !buildOnly.value &&
        (item.compose || step.stepKey === draft.value.packageStep)
    ) {
        const useArm =
            !draft.value.packageInfo.trim() &&
            toolchainTarget.value === "linux/arm64";
        draft.value.packageInfo = withRuntimeDependency(
            suggestInfo(
                draft.value.packageInfo,
                selectedProject.value?.repository ?? "",
                upstreamVersion.value,
                defaultTarget.value?.firmware ?? "",
                item.port ?? "",
                Boolean(item.compose),
            ),
            item.dependency,
        );
        if (useArm)
            draft.value.packageInfo = writeInfoField(
                draft.value.packageInfo,
                "arch",
                "armv8",
            );
    }
    await matchTools(step, item);
}

function applyCandidate(
    candidate: Awaited<ReturnType<typeof latestBuildCandidate>>,
) {
    commit.value = candidate?.commitSha ?? "";
    upstreamVersion.value = candidate?.ref ?? "";
}

function detectCandidate() {
    return run(async () => {
        applyCandidate(await latestBuildCandidate(selected.value, true));
    });
}

async function loadPipelineOptions(id: string) {
    const [policy, recipes] = await Promise.all([
        recipePolicy(id),
        listBuildRecipes(),
    ]);
    fillRecipePolicy(policy);
    buildRecipes.value = recipes ?? [];
    if (props.embedded && !props.compact) {
        tasks.value = [];
        try {
            const history = await listBuildHistory(id, "FAILED", 1);
            if (selected.value === id) tasks.value = history?.items ?? [];
        } catch (failure) {
            providerError.value =
                failure instanceof Error
                    ? failure.message
                    : "无法读取失败任务。";
        }
    }
}

function openBuildForm(project: BuildProject) {
    if (busy.value) return;
    selected.value = project.id;
    legacy.value = false;
    image.value = "";
    submitOpen.value = true;
    return loadCandidate();
}

function openPipeline(project: BuildProject) {
    if (busy.value) return;
    submitOpen.value = false;
    pipelineOpen.value = true;
    selected.value = project.id;
    legacy.value = false;
    void loadSuggestionProviders();
    return loadCandidate();
}

function editSelectedPipeline() {
    if (props.manual) {
        submitOpen.value = false;
        return;
    }
    if (selectedProject.value) return openPipeline(selectedProject.value);
}

function closePipeline() {
    pipelineOpen.value = false;
    selected.value = "";
    error.value = "";
    notice.value = "";
}

function showSubmittedTask() {
    if (submittedTask.value) emit("openHistory", submittedTask.value);
}

function openUpstreamProjects() {
    emit("openUpstream");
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

async function refreshAfterReplay() {
    const project = selected.value;
    try {
        const items = await listPipelines(project);
        if (project === selected.value) revisions.value = items ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "刷新修订失败，请重新打开项目。";
    }
}

function applySuggestion() {
    const result = suggestion.value;
    if (
        !result ||
        repair.value ||
        result.deploymentMode !== "NATIVE" ||
        !result.template
    )
        return;
    const step = packageSource.value;
    if (step) {
        if (
            step.autoToolchain &&
            (step.executor !== result.template ||
                (result.workDirectory &&
                    result.workDirectory !== step.workDirectory))
        ) {
            error.value =
                "应用建议将改变工具版本锁绑定的步骤，请先改用固定镜像。";
            return;
        }
        if (result.template) {
            step.executor = result.template;
            step.command = "";
        }
        step.workDirectory = result.workDirectory ?? step.workDirectory;
        step.artifactPath = result.artifactPath ?? step.artifactPath;
    }
    draft.value.packageInfo = result.packageInfo ?? draft.value.packageInfo;
    draft.value.serviceScript =
        result.serviceScript ?? draft.value.serviceScript;
    notice.value = "建议已带入编辑区。请核对镜像、套件配置和脚本后保存草稿。";
}

function editableSteps(item: RecipeConfiguration): StepDraft[] {
    if (item.packageStep) {
        return item.stages.map((step) => ({
            ...step,
            stepKey: step.stepKey ?? "",
            inputSteps: [...(step.inputSteps ?? [])],
        }));
    }
    const steps: StepDraft[] = item.stages.map((stage, index) => ({
        ...stage,
        stepKey: `step-${index + 1}`,
        inputSteps: index > 0 ? [`step-${index}`] : [],
        executor: stage.executor === "python" ? "python-script" : "shell",
    }));
    steps.push({
        ...newStep(`step-${steps.length + 1}`),
        name: "构建部署物",
        executor: item.template === "package" ? "shell" : item.template,
        image: item.image,
        workDirectory: item.workDirectory,
        artifactPath: item.artifactPath,
        inputSteps: steps.length ? [`step-${steps.length}`] : [],
    });
    return steps;
}

const selectedSteps = computed(() =>
    revision.value ? editableSteps(revision.value) : [],
);

function copyRevision() {
    const item = revision.value;
    if (!item) return;
    const stages = editableSteps(item);
    originalInfo.value = item.packageInfoSource ?? item.packageInfo;
    draft.value = {
        packageInfo: originalInfo.value,
        payloadIconPath: item.payloadIconPath,
        serviceScript: item.serviceScript,
        preUpgrade: item.preUpgrade,
        postUpgrade: item.postUpgrade,
        upgradePolicy: item.upgradePolicy,
        cleanupAfterUpgrade: item.cleanupAfterUpgrade,
        packageStep: item.packageStep ?? stages[stages.length - 1].stepKey,
        stages,
    };
}

function loadSourceRevisions() {
    sourceRevisions.value = null;
    sourceRevisionId.value = "";
    if (!sourceProjectId.value) return;
    return run(async () => {
        const items = (await listPipelines(sourceProjectId.value)) ?? [];
        sourceRevisions.value = items.filter(
            (item) => item.approvedBy && item.template !== "package",
        );
        sourceRevisionId.value = sourceRevisions.value[0]?.id ?? "";
    });
}

function copySourceSteps() {
    const source = sourceRevisions.value?.find(
        (item) => item.id === sourceRevisionId.value,
    );
    if (!source) return;
    copyBuildSteps(source);
}

function copyBuildSteps(configuration: RecipeConfiguration) {
    const stages = editableSteps(configuration);
    draft.value.stages = stages;
    draft.value.packageStep =
        configuration.packageStep ?? stages[stages.length - 1].stepKey;
    draft.value.payloadIconPath = configuration.payloadIconPath;
    error.value = "";
    notice.value = "已带入构建步骤。核对项目路径和脚本参数后保存新修订。";
}

function publishSelectedRecipe() {
    const source = revision.value;
    if (!source?.approvedBy) return;
    return run(async () => {
        const published = await publishBuildRecipe(
            recipeKey.value,
            selected.value,
            source.id,
        );
        if (!published) return;
        buildRecipes.value = (await listBuildRecipes()) ?? [];
        recipeChoice.value = published.recipeKey + "/" + published.version;
        notice.value = `已发布配方 ${published.recipeKey} v${published.version}。`;
    });
}

function copyPublishedRecipe() {
    const source = chosenRecipe.value;
    if (!source) return;
    return run(async () => {
        const configuration = await loadBuildRecipe(
            source.recipeKey,
            source.version,
        );
        if (configuration) copyBuildSteps(configuration);
    });
}

function addStage() {
    const existing = new Set(draft.value.stages.map((step) => step.stepKey));
    let index = 1;
    while (existing.has(`step-${index}`)) index++;
    const step = newStep(`step-${index}`);
    step.executor = "shell";
    draft.value.stages.push(step);
    selectDraftStep(step.stepKey);
    if (!draft.value.packageStep) draft.value.packageStep = step.stepKey;
}

function removeStage(index: number) {
    const [removed] = draft.value.stages.splice(index, 1);
    removeArtifactReferences(removed.stepKey);
}

function changeStepExecutor(step: StepDraft) {
    step.command = "";
    if (!producesArtifact(step)) {
        step.artifactPath = "";
        removeArtifactReferences(step.stepKey);
    }
}

function removeArtifactReferences(stepKey: string) {
    for (const step of draft.value.stages) {
        step.inputSteps = step.inputSteps.filter((key) => key !== stepKey);
    }
    if (draft.value.packageStep === stepKey) {
        draft.value.packageStep =
            artifactSteps.value.length === 1
                ? artifactSteps.value[0].stepKey
                : "";
    }
}

function earlierArtifactSteps(index: number) {
    return draft.value.stages.slice(0, index).filter(producesArtifact);
}

function canMoveStage(index: number, offset: -1 | 1) {
    const next = index + offset;
    const steps = draft.value.stages;
    if (next < 0 || next >= steps.length) return false;
    const first = steps[Math.min(index, next)];
    const second = steps[Math.max(index, next)];
    return !second.inputSteps.includes(first.stepKey);
}

function moveStage(index: number, offset: -1 | 1) {
    if (!canMoveStage(index, offset)) return;
    const steps = draft.value.stages;
    const next = index + offset;
    [steps[index], steps[next]] = [steps[next], steps[index]];
}

function saveRevision() {
    if (infoInvalid.value) {
        selectPackaging();
        return;
    }
    return run(async () => {
        const created = await createPipeline(selected.value, {
            ...draft.value,
            ...(buildOnly.value
                ? {
                      template: "application",
                      packageInfo: "",
                      serviceScript: "",
                      payloadIconPath: null,
                  }
                : {}),
            stages: draft.value.stages.map((step) => ({
                ...step,
                command:
                    runsScript(step.executor) || usesNodeScript(step.executor)
                        ? step.command
                        : "",
            })),
            preUpgrade: buildOnly.value ? null : draft.value.preUpgrade || null,
            upgradePolicy: buildOnly.value ? null : draft.value.upgradePolicy,
            cleanupAfterUpgrade: buildOnly.value
                ? null
                : draft.value.cleanupAfterUpgrade,
            postUpgrade: buildOnly.value
                ? null
                : draft.value.postUpgrade || null,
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
        if (props.embedded && revision.value?.approvedBy) {
            emit("revisionApproved", revision.value);
        }
    });
}

const canEnqueue = computed(
    () =>
        !!commit.value &&
        (legacy.value
            ? !!image.value.trim()
            : !!revision.value?.approvedBy &&
              !requiresWorkflowInputs(revision.value)),
);

function enqueue() {
    if (!canEnqueue.value) return;
    return run(async () => {
        const task = await enqueueBuild(
            selected.value,
            commit.value,
            legacy.value ? image.value.trim() : "",
            legacy.value ? undefined : revisionId.value,
            packageVersion.value || undefined,
            applicationVersion.value || undefined,
        );
        if (task) {
            submittedTask.value = task;
            tasks.value = [task, ...tasks.value];
            submitOpen.value = false;
        }
    });
}

function cancel(task: BuildTask) {
    return run(async () => {
        const updated = await updateBuildTask(task.id, "cancel");
        await refresh();
        notice.value =
            updated?.state === "CANCELLING"
                ? "已请求取消，等待执行端停止。"
                : "任务已取消。";
    });
}

function retry(task: BuildTask) {
    return run(async () => {
        await updateBuildTask(task.id, "retry");
        await refresh();
        notice.value = "任务已重新排队。";
    });
}

async function removeBuildTask(task: BuildTask) {
    if (
        !(await confirmAdmin({
            title: "删除构建记录",
            message: "永久删除这条构建记录、构建日志和该任务的脚本输出？",
            confirmLabel: "删除记录",
        }))
    )
        return;
    return run(async () => {
        await deleteBuildTask(task.id);
        await refresh();
        notice.value = "构建记录已删除。";
    });
}

onMounted(() => {
    void initializeProjects();
    void loadPresets();
    if (props.initialTrace) showPhases(props.initialTrace);
});

async function initializeProjects() {
    await run(refresh);
    const id = props.initialProjectId;
    const project = projects.value.find((item) => item.id === id);
    if (props.mode === "submit" && project) {
        if (props.manual) await openBuildForm(project);
        else await openPipeline(project);
    } else if (props.manual) {
        emit("manualClosed");
    }
}

watch(submitOpen, (open) => {
    if (!open && props.manual && !submittedTask.value) emit("manualClosed");
});

const interval = useRefreshInterval("build-history", 3);
usePolling(
    computed(() =>
        props.mode === "history" &&
        (historyStateCounts.value.get("CANCELLING") ?? 0) > 0
            ? interval.value
            : 0,
    ),
    refreshView,
);
</script>

<template>
    <p v-if="embedded && (busy || error) && !pipelineOpen" role="status">
        {{ error || "正在读取构建配置…" }}
    </p>
    <section
        v-if="
            mode === 'submit' &&
            !pipelineOpen &&
            (!embedded || (manual && submittedTask))
        "
        class="card"
    >
        <div v-if="!manual" class="section-head">
            <h2>可构建项目</h2>
            <button
                type="button"
                class="secondary"
                @click="openUpstreamProjects"
            >
                管理上游项目
            </button>
        </div>
        <p v-if="error && !submitOpen" class="error" role="alert">
            {{ error }}
        </p>
        <div
            v-if="submittedTask"
            class="action-row build-feedback"
            role="status"
        >
            <span>构建已加入队列</span>
            <button type="button" class="secondary" @click="showSubmittedTask">
                查看构建任务
            </button>
        </div>
        <p v-if="busy && !projects.length" role="status">正在读取项目…</p>
        <p v-else-if="!projects.length && !error" class="empty">
            添加上游项目后即可提交构建。
        </p>
        <div v-if="projects.length && !manual" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">项目</th>
                        <th scope="col">仓库</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="project in projects" :key="project.id">
                        <th scope="row">{{ project.name }}</th>
                        <td>{{ project.repository ?? "—" }}</td>
                        <td>
                            <div class="action-row">
                                <button
                                    type="button"
                                    :disabled="busy"
                                    @click="openBuildForm(project)"
                                >
                                    提交构建
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="openPipeline(project)"
                                >
                                    配置流水线
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>

    <AdminFormDialog
        v-if="mode === 'submit'"
        v-model="submitOpen"
        :busy="busy"
        :title="(selectedProject?.name ?? '') + ' · 单次构建'"
    >
        <form class="build-submit" @submit.prevent="enqueue">
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <p v-if="busy" role="status">正在处理…</p>
            <div class="build-candidate">
                <div>
                    <strong>上游候选</strong>
                    <p v-if="commit">
                        {{ upstreamVersion }}
                        <code :title="commit">{{ commit.slice(0, 12) }}</code>
                    </p>
                    <p v-else-if="!busy">尚未检测到提交。</p>
                </div>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="detectCandidate"
                >
                    {{ commit ? "重新检测" : "检测上游" }}
                </button>
            </div>
            <fieldset class="build-fields" :disabled="busy">
                <label v-if="!legacy && approvedRevisions.length">
                    流水线修订
                    <select v-model="revisionId" required>
                        <option disabled value="">选择已审批修订</option>
                        <option
                            v-for="item in approvedRevisions"
                            :key="item.id"
                            :value="item.id"
                            :disabled="requiresWorkflowInputs(item)"
                        >
                            {{ revisionLabels[item.template] }} ·
                            {{ item.id.slice(0, 8) }}
                            {{
                                requiresWorkflowInputs(item)
                                    ? " · 需要工作流输入"
                                    : ""
                            }}
                        </option>
                    </select>
                </label>
                <div
                    v-else-if="!legacy && !busy"
                    class="action-row build-feedback"
                >
                    <span>这个项目还没有已审批的流水线。</span>
                    <button
                        type="button"
                        class="secondary"
                        @click="editSelectedPipeline"
                    >
                        配置流水线
                    </button>
                </div>
                <p
                    v-if="
                        !legacy &&
                        approvedRevisions.length &&
                        approvedRevisions.every(requiresWorkflowInputs)
                    "
                >
                    这些修订需要归档输入。请在「流水线编排」绑定归档后运行。
                </p>
                <div class="build-versions">
                    <label
                        >应用版本（选填）
                        <input
                            v-model.trim="applicationVersion"
                            maxlength="128"
                            :placeholder="upstreamVersion || '例如 3.3.0'"
                        />
                    </label>
                    <label
                        >SPK 版本（选填）
                        <input
                            v-model.trim="packageVersion"
                            maxlength="64"
                            :placeholder="
                                legacy ? '例如 3.3.0-1' : '默认使用 INFO 版本'
                            "
                        />
                    </label>
                </div>
                <details class="build-advanced">
                    <summary>高级选项</summary>
                    <label
                        >执行方式
                        <select v-model="legacy">
                            <option :value="false">平台流水线</option>
                            <option :value="true">
                                仓库自带 .spk/build.sh
                            </option>
                        </select>
                    </label>
                    <label v-if="legacy"
                        >固定镜像
                        <input
                            v-model.trim="image"
                            required
                            maxlength="512"
                            placeholder="镜像@sha256:… 或 sha256:…"
                        />
                    </label>
                </details>
                <div class="action-row build-submit-actions">
                    <button
                        type="button"
                        class="secondary"
                        @click="submitOpen = false"
                    >
                        取消
                    </button>
                    <button type="submit" :disabled="!canEnqueue">
                        加入构建队列
                    </button>
                </div>
            </fieldset>
        </form>
    </AdminFormDialog>

    <section
        v-if="mode === 'submit' && pipelineOpen && selected"
        :class="{
            card: !embedded,
            'inline-recipe': embedded,
            'compact-recipe': compact,
        }"
    >
        <div v-if="!embedded" class="section-head">
            <h2>{{ selectedProject?.name }} · 项目流水线</h2>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="closePipeline"
            >
                返回项目列表
            </button>
        </div>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy" role="status">正在处理…</p>
        <details v-if="!compact" class="recipe-administration">
            <summary>构建管理</summary>
            <details>
                <summary>项目模型顺序与预算</summary>
                <form @submit.prevent="saveRecipePolicy">
                    <fieldset class="build-fields" :disabled="busy">
                        <label
                            v-for="(_, index) in policyProviders"
                            :key="index"
                        >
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
                            failedTaskId
                                ? "确认发送的失败日志片段"
                                : "项目补充说明"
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
                                {{ task.scriptRepairable ? "独立脚本 · " : "" }}
                                {{
                                    task.failureStage
                                        ? phaseLabel(task.failureStage)
                                        : "构建失败"
                                }}
                            </option>
                        </select>
                    </label>
                    <p v-if="failedTaskId">
                        Compose 保留清单和依赖，BuildKit
                        保留执行命令。独立脚本只允许调整工作目录，试构建不会替换原脚本。
                    </p>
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
                            原修订
                            <code>{{ repair.originalRevisionId }}</code> ·
                            {{
                                repair.changedFields.length
                                    ? "建议修改 " +
                                      repair.changedFields.join("、")
                                    : "无可应用的修改"
                            }}
                            · 剩余 {{ repair.remaining }} 次
                        </p>
                        <button
                            v-if="
                                suggestion.template &&
                                !repair &&
                                suggestion.deploymentMode === 'NATIVE'
                            "
                            type="button"
                            class="secondary"
                            @click="applySuggestion"
                        >
                            带入新修订编辑区
                        </button>
                    </template>
                    <RecipeReplay
                        v-if="failedTaskId"
                        :key="failedTaskId"
                        :project="selected"
                        :task-id="failedTaskId"
                        :new-repair="repair?.repairId"
                        @changed="refreshAfterReplay"
                    />
                    <button
                        type="button"
                        class="secondary"
                        @click="refreshRecipeCalls"
                    >
                        查看调用记录
                    </button>
                    <p v-if="recipeCalls && !recipeCalls.length">
                        暂无调用记录。
                    </p>
                    <ul v-else-if="recipeCalls">
                        <li v-for="call in recipeCalls" :key="call.id">
                            <PlatformDateTime :value="call.startedAt" /> ·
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
                            <template v-if="call.estimatedCost">
                                · 估算费用 {{ call.estimatedCost.currency }}
                                {{ call.estimatedCost.amount }}
                            </template>
                            <template v-else> · 费用未知</template>
                            <template v-if="call.errorCode">
                                · {{ call.errorCode }}</template
                            >
                        </li>
                    </ul>
                </fieldset>
            </details>
            <div v-if="revision" class="recipe-revision">
                <h3>构建修订</h3>
                <p>
                    <code :title="revision.id">{{
                        embedded ? revision.id.slice(0, 8) : revision.id
                    }}</code>
                    <span> · 配置格式 v{{ revision.schemaVersion ?? 1 }}</span>
                    <span v-if="revision.approvedBy">
                        · 审批人 {{ revision.approvedBy }}
                    </span>
                    <span v-else> · 待审批</span>
                </p>
                <template v-if="!embedded">
                    <details
                        v-for="(step, index) in selectedSteps"
                        :key="step.stepKey"
                    >
                        <summary>
                            {{ index + 1 }}. {{ step.name }} ·
                            {{ executorLabels[step.executor] }}
                            <span
                                v-if="
                                    step.stepKey ===
                                    (revision.packageStep ??
                                        selectedSteps[selectedSteps.length - 1]
                                            ?.stepKey)
                                "
                            >
                                · SPK 打包来源
                            </span>
                        </summary>
                        <p>
                            <code>{{ step.image }}</code>
                        </p>
                        <p v-if="step.autoToolchain">
                            自动工具链 ·
                            {{ toolchainLabel(step.autoToolchain) }} ·
                            {{ versionLockLabel(step.toolchainLock) }}
                        </p>
                        <p v-if="step.dependencyInput">
                            工作流归档输入 {{ step.dependencyInput }}
                        </p>
                        <p v-else-if="step.dependencyArchiveSha256">
                            依赖归档 SHA-256
                            <code>{{ step.dependencyArchiveSha256 }}</code>
                        </p>
                        <p>
                            工作目录 {{ step.workDirectory }}
                            <span v-if="producesArtifact(step)">
                                · 归档 {{ step.artifactPath }}</span
                            >
                            <span v-if="step.inputSteps.length">
                                · 输入 {{ step.inputSteps.join("、") }}</span
                            >
                        </p>
                        <pre
                            v-if="runsScript(step.executor)"
                            class="build-output"
                            >{{ step.command }}</pre>
                        <p v-if="usesNodeScript(step.executor)">
                            构建脚本 <code>{{ step.command || "build" }}</code>
                        </p>
                    </details>
                    <details open>
                        <summary>套件 INFO 与启停脚本</summary>
                        <p v-if="revision.payloadIconPath">
                            套件图标来自打包产物
                            <code>{{ revision.payloadIconPath }}</code>
                        </p>
                        <p v-else>
                            套件图标 ·
                            {{
                                revision.packageIconSource === "UPLOAD"
                                    ? "项目上传"
                                    : revision.packageIconSource ||
                                      "平台默认图标"
                            }}
                        </p>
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
                </template>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="copyRevision"
                >
                    复制到新草稿
                </button>
            </div>
            <details>
                <summary>构建配方目录</summary>
                <form
                    v-if="revision?.approvedBy"
                    @submit.prevent="publishSelectedRecipe"
                >
                    <label>
                        配方标识
                        <input
                            v-model.trim="recipeKey"
                            required
                            maxlength="64"
                            pattern="[a-z][a-z0-9\-]{0,63}"
                        />
                    </label>
                    <button type="submit" :disabled="busy">
                        将所选修订发布为配方版本
                    </button>
                </form>
                <p v-if="!buildRecipes.length">暂无已发布的配方版本。</p>
                <div v-else class="build-fields">
                    <label>
                        已发布配方版本
                        <select v-model="recipeChoice" :disabled="busy">
                            <option value="">选择配方版本</option>
                            <option
                                v-for="item in buildRecipes"
                                :key="item.recipeKey + '/' + item.version"
                                :value="item.recipeKey + '/' + item.version"
                            >
                                {{ item.recipeKey }} · v{{ item.version }}
                            </option>
                        </select>
                    </label>
                    <p v-if="chosenRecipe">
                        来源修订 {{ chosenRecipe.revisionId.slice(0, 8) }} ·
                        发布人
                        {{ chosenRecipe.publishedBy }}
                    </p>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy || !chosenRecipe"
                        @click="copyPublishedRecipe"
                    >
                        带入配方版本
                    </button>
                </div>
            </details>
        </details>
        <form @submit.prevent="saveRevision">
            <h3 v-if="!embedded">新建修订</h3>
            <details
                v-if="sourceProjects.length && !compact"
                class="recipe-copy"
            >
                <summary>从其他项目复用构建步骤</summary>
                <fieldset class="build-fields" :disabled="busy">
                    <label>
                        来源项目
                        <select
                            v-model="sourceProjectId"
                            @change="loadSourceRevisions"
                        >
                            <option value="">选择项目</option>
                            <option
                                v-for="project in sourceProjects"
                                :key="project.id"
                                :value="project.id"
                            >
                                {{ project.name }}
                            </option>
                        </select>
                    </label>
                    <label v-if="sourceRevisions?.length">
                        已审批的来源修订
                        <select v-model="sourceRevisionId">
                            <option
                                v-for="item in sourceRevisions"
                                :key="item.id"
                                :value="item.id"
                            >
                                {{ item.id.slice(0, 8) }} ·
                                {{ revisionLabels[item.template] }}
                            </option>
                        </select>
                    </label>
                    <p v-else-if="sourceRevisions">
                        此项目暂无已审批的流水线修订。
                    </p>
                    <p>
                        带入后会替换当前草稿的构建步骤和 SPK
                        打包来源。请为当前项目配置套件信息与运行入口。
                    </p>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!sourceRevisionId"
                        @click="copySourceSteps"
                    >
                        带入构建步骤
                    </button>
                </fieldset>
            </details>
            <fieldset
                class="build-fields build-recipe-editor"
                :class="{ 'show-package': packagingSelected }"
                :disabled="busy"
            >
                <section
                    v-if="!compact"
                    class="recipe-graph-panel"
                    aria-label="构建与测试"
                >
                    <header class="recipe-graph-header">
                        <div>
                            <h3>构建与测试</h3>
                            <span>{{ draft.stages.length }} 个步骤</span>
                        </div>
                        <button
                            v-if="draft.stages.length < 12"
                            type="button"
                            class="secondary"
                            @click="addStage"
                        >
                            添加步骤
                        </button>
                    </header>
                    <div class="recipe-graph">
                        <div
                            v-if="
                                draft.stages.some(
                                    (step) => step.dependencyInput,
                                )
                            "
                            class="recipe-graph-input"
                        >
                            <strong>输入</strong>
                            <span>{{
                                Array.from(
                                    new Set(
                                        draft.stages
                                            .map((step) => step.dependencyInput)
                                            .filter(Boolean),
                                    ),
                                ).join(" · ")
                            }}</span>
                        </div>
                        <WorkflowGraph
                            :steps="draftGraph"
                            :labels="stageLabels"
                            :active="
                                packagingSelected
                                    ? ''
                                    : (selectedDraftKey ?? '')
                            "
                            :editable="!busy"
                            :can-remove="draft.stages.length > 1"
                            nested
                            :status="stageStatus"
                            @select="selectDraftStep"
                            @move="moveStageOnCanvas"
                            @connect="connectStage"
                            @disconnect="disconnectStage"
                            @remove="removeStageFromCanvas"
                            @layout="resetStageCanvas"
                        />
                    </div>
                    <button
                        type="button"
                        class="secondary recipe-package-action"
                        :aria-pressed="packagingSelected"
                        @click="selectPackaging"
                    >
                        <strong>{{
                            buildOnly ? "应用归档输出" : "交给「生成 SPK」"
                        }}</strong>
                        <span v-if="packageSource"
                            >{{ stepName(packageSource.stepKey) }} →
                            {{ packageSource.artifactPath }}</span
                        >
                        <span v-else>绑定一个步骤的应用产物</span>
                    </button>
                </section>
                <template
                    v-for="(step, index) in draft.stages"
                    :key="step.stepKey"
                >
                    <fieldset
                        v-if="
                            !packagingSelected &&
                            selectedDraftKey === step.stepKey
                        "
                        class="build-fields pipeline-step"
                    >
                        <div class="recipe-inspector-heading">
                            <h3>
                                {{ step.name || executorLabels[step.executor] }}
                            </h3>
                            <div class="recipe-tabs" aria-label="构建步骤面板">
                                <button
                                    type="button"
                                    class="secondary"
                                    :aria-pressed="stageTab === 'settings'"
                                    @click="stageTab = 'settings'"
                                >
                                    配置
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :aria-pressed="stageTab === 'ports'"
                                    @click="stageTab = 'ports'"
                                >
                                    输入 / 输出
                                </button>
                            </div>
                        </div>
                        <div
                            v-if="stageTab === 'settings'"
                            class="recipe-inspector-fields"
                        >
                            <label
                                >步骤名称
                                <input
                                    v-model.trim="step.name"
                                    maxlength="40"
                                    required
                                />
                            </label>
                            <details v-if="selectedProject?.repository">
                                <summary>从固定提交生成步骤</summary>
                                <RecipeInputFields
                                    v-model:executable="executable"
                                    v-model:parameters="parameters"
                                    v-model:files="files"
                                />
                                <p>
                                    只读分析固定提交。自动生成只更新当前草稿，不会直接执行或发布。
                                </p>
                                <label v-if="!packageArch"
                                    >匹配工具的目标架构
                                    <select v-model="toolchainTarget">
                                        <option value="linux/amd64">
                                            x86_64 · linux/amd64
                                        </option>
                                        <option value="linux/arm64">
                                            ARM64 · linux/arm64
                                        </option>
                                    </select>
                                </label>
                                <small
                                    >步骤未指定镜像、依赖归档或依赖输入时，完整候选会按「语言与工具规则」自动匹配环境。切换执行器可能清空原绑定。若要手动指定，请使用「套用构建环境」。</small
                                >
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="detectCandidate"
                                >
                                    {{
                                        commit ? "重新检查上游" : "获取上游提交"
                                    }}
                                </button>
                                <button
                                    v-if="commit"
                                    type="button"
                                    class="secondary"
                                    @click="analyzeLayout()"
                                >
                                    分析 {{ commit.slice(0, 8) }}
                                </button>
                                <button
                                    type="button"
                                    :disabled="busy"
                                    @click="analyzeLayout(step)"
                                >
                                    自动选型并生成草稿
                                </button>
                                <p v-if="selectionReason" role="status">
                                    {{ selectionReason }}
                                </p>
                                <ContainerInsights :items="insights" />
                                <div
                                    v-for="item in detected"
                                    :key="
                                        item.workDirectory + ':' + item.template
                                    "
                                >
                                    <button
                                        type="button"
                                        class="secondary"
                                        @click="useLayout(step, item)"
                                    >
                                        {{
                                            item === recommended
                                                ? "推荐 · "
                                                : ""
                                        }}{{ item.workDirectory }} ·
                                        {{ item.template }}
                                    </button>
                                    <small>{{ item.hint }}</small>
                                    <small v-if="item.tools?.length">
                                        {{
                                            item.tools
                                                .map(
                                                    (tool) =>
                                                        tool.tool +
                                                        " " +
                                                        tool.constraint,
                                                )
                                                .join("、")
                                        }}
                                    </small>
                                    <small v-if="item.convert"
                                        >需要确认将空相对目录转换成命名卷。</small
                                    >
                                </div>
                                <p
                                    v-for="note in detectionNotes"
                                    :key="note"
                                    class="muted"
                                >
                                    {{ note }}
                                </p>
                            </details>
                            <p v-if="presetError">{{ presetError }}</p>
                            <StageLimitsEditor :value="step" />
                            <div v-if="step.autoToolchain" class="locked-tools">
                                <strong
                                    >自动工具链 ·
                                    {{
                                        toolchainLabel(step.autoToolchain)
                                    }}</strong
                                >
                                <code>{{
                                    versionLockLabel(step.toolchainLock)
                                }}</code>
                                <small v-if="step.autoToolchain === 'buildkit'"
                                    >每次运行先核对客户端版本。容器内的编译工具由
                                    Dockerfile 和源码锁文件决定。</small
                                >
                                <small
                                    v-else-if="step.autoToolchain === 'script'"
                                    >每次运行前核对脚本执行环境。原有归档输入保持不变。</small
                                >
                                <small
                                    v-else-if="
                                        step.autoToolchain.startsWith('preset:')
                                    "
                                    >新提交将复核声明版本。只有同平台、无固定归档的唯一合格预设可用于自动更新。</small
                                >
                                <small v-else
                                    >新提交会复核版本。改用固定镜像将停止自动准备工具，请确认镜像内的工具齐全。</small
                                >
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="fixImage(step)"
                                >
                                    改用固定镜像
                                </button>
                            </div>
                            <label v-else-if="presets.length"
                                >套用构建环境
                                <select
                                    @change="applyEnvironment(step, $event)"
                                >
                                    <option value="">
                                        选择后复制到当前步骤
                                    </option>
                                    <option
                                        v-for="item in presets"
                                        :key="item.name"
                                        :value="item.name"
                                    >
                                        {{ item.name }} · {{ item.executor }}
                                        {{ item.platform }}
                                    </option>
                                </select>
                            </label>
                            <label
                                >执行器
                                <select
                                    v-model="step.executor"
                                    :disabled="!!step.autoToolchain"
                                    @change="changeStepExecutor(step)"
                                >
                                    <option
                                        v-for="(label, key) in executorLabels"
                                        :key="key"
                                        :value="key"
                                    >
                                        {{ label }}
                                    </option>
                                </select>
                            </label>
                            <label v-if="step.executor === 'buildkit-shell'">
                                <input
                                    type="checkbox"
                                    :checked="
                                        step.command.startsWith(layerCache)
                                    "
                                    @change="changeCache(step, $event)"
                                />
                                复用当前项目和修订的 BuildKit 层缓存
                                <small
                                    >仅适用于 docker buildx
                                    build。含私密文件的镜像层请关闭缓存。显式缓存参数优先。</small
                                >
                            </label>
                            <details v-if="step.executor === 'buildkit-shell'">
                                <summary>
                                    在构建前下载并校验 Python 依赖
                                </summary>
                                <p>
                                    在脚本首行写入
                                    <code
                                        ># spk:python-wheels 3.12
                                        demo==1.0</code
                                    >，按项目替换 Python
                                    版本和完整的依赖版本列表。启用层缓存时放在缓存声明的下一行。不能与固定依赖归档混用。
                                </p>
                                <p>
                                    在 buildx 命令加上
                                    <code
                                        >--build-context
                                        wheels=/dependency-cache</code
                                    >，在 Dockerfile 中只读挂载并断网安装。
                                </p>
                                <code
                                    >RUN --network=none
                                    --mount=type=bind,from=wheels,target=/wheels
                                    python -m pip install --no-index
                                    --find-links=/wheels demo==1.0</code
                                >
                            </details>
                            <ScriptCodeEditor
                                v-if="runsScript(step.executor)"
                                v-model="step.command"
                                :ai-project-id="selected"
                                :ai-context="{
                                    executor: step.executor,
                                    workDirectory: step.workDirectory,
                                    artifactPath: step.artifactPath,
                                    inputSteps: step.inputSteps,
                                }"
                                :runtime="
                                    step.executor === 'python-script'
                                        ? 'python'
                                        : 'shell'
                                "
                                :label="
                                    step.executor === 'test-shell'
                                        ? '测试命令'
                                        : '脚本内容'
                                "
                            />
                            <ScriptCodeEditor
                                v-if="
                                    step.executor === 'npm' ||
                                    step.executor === 'pnpm'
                                "
                                v-model="step.command"
                                :ai-project-id="selected"
                                :ai-context="{
                                    executor: step.executor,
                                    workDirectory: step.workDirectory,
                                }"
                                :runtime="step.executor"
                                label="package.json 构建脚本（留空使用 build）"
                                optional
                            />
                            <details
                                class="recipe-technical"
                                :open="!step.image || !step.workDirectory"
                            >
                                <summary>执行环境</summary>
                                <div class="recipe-inspector-fields">
                                    <label
                                        >固定构建镜像
                                        <input
                                            v-model.trim="step.image"
                                            :readonly="!!step.autoToolchain"
                                            maxlength="512"
                                            required
                                        />
                                    </label>
                                    <label
                                        >工作目录
                                        <input
                                            v-model.trim="step.workDirectory"
                                            :readonly="!!step.autoToolchain"
                                            maxlength="512"
                                            required
                                        />
                                    </label>
                                    <label>
                                        依赖归档 SHA-256（可选）
                                        <input
                                            v-model.trim="
                                                step.dependencyArchiveSha256
                                            "
                                            :disabled="
                                                !!step.autoToolchain ||
                                                !!step.dependencyInput
                                            "
                                            maxlength="64"
                                            pattern="[0-9a-f]{64}"
                                        />
                                    </label>
                                    <label>
                                        工作流归档输入名（可选）
                                        <input
                                            v-model.trim="step.dependencyInput"
                                            :disabled="
                                                !!step.autoToolchain ||
                                                !!step.dependencyArchiveSha256
                                            "
                                            maxlength="32"
                                            pattern="[a-zA-Z][a-zA-Z0-9_-]{0,31}"
                                        />
                                    </label>
                                    <p
                                        v-if="
                                            step.executor === 'buildkit-shell'
                                        "
                                        class="muted"
                                    >
                                        固定镜像需包含 Bash、Git、Docker CLI 和
                                        Buildx。脚本可调用 docker buildx
                                        build，产物写入配置的归档路径。
                                    </p>
                                    <p
                                        v-if="step.executor === 'python-script'"
                                        class="muted"
                                    >
                                        固定镜像须包含 Bash 和 Python 3。
                                    </p>
                                </div>
                            </details>
                        </div>
                        <div v-else class="recipe-inspector-fields">
                            <label v-if="producesArtifact(step)"
                                >归档产物路径
                                <input
                                    v-model.trim="step.artifactPath"
                                    maxlength="512"
                                    required
                                />
                            </label>
                            <button
                                v-if="
                                    producesArtifact(step) &&
                                    step.artifactPath?.trim()
                                "
                                type="button"
                                class="secondary"
                                @click="usePackageOutput(step)"
                            >
                                {{
                                    draft.packageStep === step.stepKey
                                        ? "查看应用产物绑定"
                                        : "用作打包应用产物"
                                }}
                            </button>
                            <p
                                v-if="
                                    step.executor === 'compose' &&
                                    step.inputSteps.length
                                "
                                class="muted"
                            >
                                要归档前序步骤生成的 Compose 文件，可填写
                                <code
                                    >input:{{
                                        step.inputSteps[0]
                                    }}/compose.yaml</code
                                >， 路径相对于该步骤的归档根目录。
                            </p>
                            <fieldset
                                v-if="earlierArtifactSteps(index).length"
                                class="build-fields"
                            >
                                <legend>读取前序产物</legend>
                                <label
                                    v-for="source in earlierArtifactSteps(
                                        index,
                                    )"
                                    :key="source.stepKey"
                                    class="input-reference"
                                >
                                    <input
                                        type="checkbox"
                                        v-model="step.inputSteps"
                                        :value="source.stepKey"
                                    />
                                    {{ source.name || source.stepKey }}
                                    <code
                                        >/stage-inputs/{{
                                            source.stepKey
                                        }}</code
                                    >
                                </label>
                            </fieldset>
                        </div>
                        <div class="action-row">
                            <button
                                type="button"
                                class="secondary"
                                :disabled="!canMoveStage(index, -1)"
                                @click="moveStage(index, -1)"
                            >
                                上移
                            </button>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="!canMoveStage(index, 1)"
                                @click="moveStage(index, 1)"
                            >
                                下移
                            </button>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="draft.stages.length === 1"
                                @click="removeStage(index)"
                            >
                                移除此步骤
                            </button>
                        </div>
                    </fieldset>
                </template>
                <fieldset
                    v-if="packagingSelected"
                    class="build-fields pipeline-step"
                >
                    <h3 v-if="!compact" class="recipe-inspector-heading">
                        {{ buildOnly ? "应用归档输出" : "生成 SPK" }}
                    </h3>
                    <div class="recipe-inspector-fields">
                        <div class="package-output">
                            <span class="recipe-field-label">应用产物</span>
                            <div
                                v-if="packageSource"
                                class="package-output-current"
                            >
                                <strong>{{
                                    stepName(packageSource.stepKey)
                                }}</strong>
                                <span>{{ packageSource.artifactPath }}</span>
                            </div>
                            <button
                                v-if="packageSource && !choosingPackageOutput"
                                type="button"
                                class="secondary"
                                @click="choosingPackageOutput = true"
                            >
                                更换产物
                            </button>
                            <label
                                v-if="choosingPackageOutput || !packageSource"
                            >
                                绑定步骤输出
                                <select
                                    v-model="draft.packageStep"
                                    aria-label="绑定步骤输出"
                                    required
                                    @change="changePackageOutput"
                                >
                                    <option value="" disabled>
                                        选择输出应用目录的步骤
                                    </option>
                                    <option
                                        v-for="step in artifactSteps"
                                        :key="step.stepKey"
                                        :value="step.stepKey"
                                    >
                                        {{
                                            step.name ||
                                            executorLabels[step.executor]
                                        }}
                                        →
                                        {{
                                            step.artifactPath ||
                                            "未填写归档路径"
                                        }}
                                    </option>
                                </select>
                            </label>
                            <small v-if="!packageSource"
                                >在构建步骤的「输入 /
                                输出」设置归档路径后，可将其用作打包应用产物。</small
                            >
                        </div>
                    </div>
                    <template v-if="!buildOnly">
                        <p v-if="packageSource?.executor === 'compose'">
                            项目需允许容器运行。产物路径填写 Compose 文件，INFO
                            声明
                            {{ composeDependency }}，可按项目提高最低构建号。DSM
                            管理容器启停，套件脚本负责应用准备和状态检查。
                        </p>
                        <BuildPackageMetadataFields
                            ref="metadata"
                            v-model="draft.packageInfo"
                            compact
                        />
                        <details class="package-runtime">
                            <summary>运行配置</summary>
                            <label>
                                打包产物中的图标（可选）
                                <input
                                    v-model.trim="draft.payloadIconPath"
                                    maxlength="512"
                                    placeholder="相对归档根目录，例如 public/logo.png"
                                />
                            </label>
                            <details
                                v-if="
                                    packageSource &&
                                    packageSource.executor !== 'compose'
                                "
                            >
                                <summary>按启动命令生成 DSM 启停脚本</summary>
                                <small v-if="nativeExport"
                                    >启动工作目录为套件内的
                                    sspks-native，数据目录通过 SPK_DATA_DIR
                                    提供。</small
                                >
                                <label>
                                    前台启动命令
                                    <input
                                        v-model="nativeStartCommand"
                                        placeholder='例如 ./bin/start --data "$SPK_DATA_DIR"'
                                        maxlength="2048"
                                    />
                                </label>
                                <label>
                                    持久化子目录（可选）
                                    <input
                                        v-model.trim="nativeDataDirectory"
                                        placeholder="默认 data"
                                        maxlength="240"
                                    />
                                </label>
                                <label>
                                    就绪检查命令（可选）
                                    <input
                                        v-model="nativeReadinessCommand"
                                        placeholder="例如 ./bin/check-ready"
                                        maxlength="2048"
                                    />
                                </label>
                                <label v-if="nativeReadinessCommand.trim()">
                                    就绪超时（秒）
                                    <input
                                        v-model.number="nativeReadinessTimeout"
                                        type="number"
                                        min="1"
                                        max="600"
                                        step="1"
                                    />
                                </label>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="generateNativeServiceScript"
                                >
                                    生成启停脚本
                                </button>
                                <button
                                    v-if="!draft.upgradePolicy && !buildOnly"
                                    type="button"
                                    class="secondary"
                                    @click="generateProtectedService"
                                >
                                    生成启停脚本并保留升级前快照
                                </button>
                            </details>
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
                            <UpgradePolicyFields
                                v-model="draft.upgradePolicy"
                                v-model:cleanup="draft.cleanupAfterUpgrade"
                            />
                        </details>
                        <PackageInfoEditor
                            ref="attributes"
                            @locate-field="metadata?.focusField($event)"
                            :key="selected + revisionId"
                            v-model="draft.packageInfo"
                            :issues="infoIssues"
                            :disabled="busy"
                        />
                    </template>
                </fieldset>
                <div class="recipe-save">
                    <button
                        v-if="!packagingSelected && infoInvalid"
                        type="button"
                        class="secondary"
                        @click="selectPackaging"
                    >
                        检查套件 INFO
                    </button>
                    <button type="submit" :disabled="infoInvalid">
                        保存新草稿
                    </button>
                    <button
                        v-if="revision && !revision.approvedBy"
                        type="button"
                        @click="approveRevision"
                    >
                        {{ embedded ? "审批并应用到节点" : "审批所选修订" }}
                    </button>
                </div>
            </fieldset>
        </form>
    </section>
    <section v-if="mode === 'history'" class="card">
        <div class="section-head">
            <h2>构建任务记录</h2>
            <RefreshInterval v-model="interval" label="取消中自动刷新" />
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
        <p v-if="workerLoadError" role="alert">{{ workerLoadError }}</p>
        <p v-if="!buildHistory && busy" role="status">正在读取构建历史…</p>
        <div v-if="buildHistory" class="build-history-filters">
            <label>
                项目
                <select
                    v-model="historyProject"
                    :disabled="busy"
                    @change="filterHistory"
                >
                    <option value="">全部项目</option>
                    <option
                        v-for="project in buildHistory.projects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <label>
                状态
                <select
                    v-model="historyState"
                    :disabled="busy"
                    @change="filterHistory"
                >
                    <option value="">全部状态</option>
                    <option
                        v-for="(label, state) in states"
                        :key="state"
                        :value="state"
                    >
                        {{ label }}
                    </option>
                </select>
            </label>
        </div>
        <div v-if="buildHistory" class="build-table">
            <table aria-label="构建目标汇总">
                <thead>
                    <tr>
                        <th scope="col">构建目标</th>
                        <th
                            scope="col"
                            v-for="(label, state) in states"
                            :key="state"
                        >
                            {{ label }}
                        </th>
                        <th scope="col">全部任务</th>
                    </tr>
                </thead>
                <tbody>
                    <tr>
                        <th scope="row">
                            {{ defaultTarget?.model ?? "目标机型" }} ·
                            平台校验基线 DSM
                            {{ defaultTarget?.firmware ?? "未读取" }}
                        </th>
                        <td v-for="(_, state) in states" :key="state">
                            {{ historyStateCounts.get(state) ?? 0 }}
                        </td>
                        <td>{{ historyProjectTotal }}</td>
                    </tr>
                </tbody>
            </table>
        </div>
        <p v-if="buildHistory && !buildHistory.items.length" class="empty">
            没有符合筛选条件的构建任务。
        </p>
        <div v-if="buildHistory?.items.length" class="build-table">
            <table>
                <thead>
                    <tr>
                        <th>项目 / 来源</th>
                        <th>提交</th>
                        <th>状态</th>
                        <th>入队时间</th>
                        <th>操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="task in buildHistory.items" :key="task.id">
                        <td>
                            {{
                                historyProjectNames.get(task.projectId) ??
                                (task.repository || "独立流水线")
                            }}
                            <small v-if="task.repository"
                                >{{ task.repository }} ·
                                {{ task.refName }}</small
                            >
                            <small v-else>独立工作区 · 无 Git 绑定</small>
                        </td>
                        <td>
                            <code
                                v-if="task.repository"
                                :title="task.commitSha"
                                >{{ task.commitSha.slice(0, 12) }}</code
                            >
                            <span v-else>—</span>
                            <small
                                v-if="
                                    task.artifactVersion ?? task.packageVersion
                                "
                            >
                                SPK
                                {{
                                    task.artifactVersion ?? task.packageVersion
                                }}
                            </small>
                            <small
                                v-if="task.pipelineRevisionId"
                                :title="task.pipelineRevisionId"
                            >
                                {{
                                    isVerificationBuild(task)
                                        ? "自动验证"
                                        : "流水线"
                                }}
                                {{ task.pipelineRevisionId.slice(0, 8) }}
                            </small>
                        </td>
                        <td>
                            {{ states[task.state] }}
                            <small>{{
                                task.targetPlatform ?? "linux/amd64"
                            }}</small>
                            <small
                                v-if="
                                    task.state === 'QUEUED' &&
                                    onlineTargets &&
                                    !onlineTargets.has(
                                        task.targetPlatform ?? 'linux/amd64',
                                    )
                                "
                                >等待匹配架构的 Worker 上线</small
                            >
                            <small
                                v-if="
                                    task.state === 'RUNNING' && task.heartbeatAt
                                "
                            >
                                最近心跳
                                <PlatformDateTime :value="task.heartbeatAt" />
                            </small>
                            <small v-if="task.failureStage">
                                {{ phaseLabel(task.failureStage, task) }}失败
                            </small>
                        </td>
                        <td>
                            <time :datetime="task.queuedAt">{{
                                formatDateTime(task.queuedAt)
                            }}</time>
                        </td>
                        <td>
                            <div class="table-actions">
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="showPhases(task)"
                                >
                                    阶段时间线
                                </button>
                                <button
                                    v-if="task.artifactId"
                                    class="secondary"
                                    type="button"
                                    @click="
                                        emit('openArtifact', task.artifactId)
                                    "
                                >
                                    查看入库套件
                                </button>
                                <button
                                    v-if="
                                        task.state === 'QUEUED' ||
                                        task.state === 'RUNNING'
                                    "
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
                                <button
                                    v-if="
                                        !task.artifactId &&
                                        (retryable.has(task.state) ||
                                            task.state === 'SUCCEEDED')
                                    "
                                    type="button"
                                    class="secondary danger-action"
                                    :disabled="busy"
                                    @click="removeBuildTask(task)"
                                >
                                    删除记录
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <nav
            v-if="buildHistory && historyPageCount > 1"
            class="admin-pagination"
            aria-label="构建历史分页"
        >
            <button
                type="button"
                class="secondary"
                :disabled="busy || buildHistory.page <= 1"
                @click="moveHistoryPage(-1)"
            >
                上一页
            </button>
            <span class="admin-page-status" role="status">
                <strong
                    >第 {{ buildHistory.page }} /
                    {{ historyPageCount }} 页</strong
                >
                <span>共 {{ buildHistory.total }} 条</span>
            </span>
            <button
                type="button"
                class="secondary"
                :disabled="busy || buildHistory.page >= historyPageCount"
                @click="moveHistoryPage(1)"
            >
                下一页
            </button>
        </nav>
        <AdminFormDialog v-model="traceOpen" title="构建阶段时间线" wide>
            <WorkflowBuildMonitor
                v-if="selectedTrace"
                :key="selectedTrace.id"
                :build-id="selectedTrace.id"
                :initial-task="selectedTrace"
                :initial-attempt-id="
                    selectedTrace.id === initialTrace?.id
                        ? initialAttemptId
                        : undefined
                "
                :initial-keyword="
                    selectedTrace.id === initialTrace?.id
                        ? initialKeyword
                        : undefined
                "
                detailed
                @settled="refreshView"
            />
        </AdminFormDialog>
    </section>
</template>

<style scoped>
.locked-tools {
    display: grid;
    gap: 8px;
    padding: 12px;
    border: 1px solid #c9e3e0;
    border-radius: 8px;
    background: #f3faf9;
    overflow-wrap: anywhere;
}
.locked-tools button {
    justify-self: start;
}
.build-output {
    max-height: 24rem;
    overflow: auto;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}

.build-feedback {
    align-items: center;
    margin-block: 12px;
}
.build-candidate,
.build-versions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px 16px;
}
.build-candidate {
    justify-content: space-between;
    padding: 12px;
    margin-bottom: 14px;
    border-radius: 8px;
    background: #eef4f4;
}
.build-candidate p {
    margin: 4px 0 0;
}
.build-versions > label {
    flex: 1 1 12rem;
    min-width: 0;
}
.build-submit .build-fields {
    max-width: none;
}
.build-advanced label {
    margin-top: 10px;
}
.build-submit-actions {
    justify-content: flex-end;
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
.inline-recipe {
    display: grid;
    gap: 12px;
    min-width: 0;
}
.inline-recipe :is(h3, p) {
    margin-block: 0;
}
.recipe-revision {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px 14px;
}
.recipe-revision h3 {
    font-size: 0.95rem;
}
.inline-recipe > form {
    order: -1;
}
.recipe-administration,
.recipe-copy {
    border: 1px solid #d4dfeb;
    border-radius: 8px;
    padding: 10px 12px;
    background: #fff;
    color: #4e657b;
}
.recipe-administration > details,
.recipe-administration > .recipe-revision {
    padding: 10px 0;
}
.recipe-copy {
    margin: 14px 0 0;
}
.inline-recipe form {
    display: flex;
    flex-direction: column;
    gap: 10px;
}
.inline-recipe .build-recipe-editor {
    order: -1;
}
.build-recipe-editor {
    max-width: none;
    grid-template-columns: minmax(0, 2.05fr) minmax(272px, 1fr);
    align-items: stretch;
    gap: 0 18px;
    min-width: 0;
    border: 0;
    padding: 0;
    margin: 0;
}
.recipe-save {
    grid-column: 2;
    display: flex;
    flex-wrap: wrap;
    gap: 7px;
    padding: 14px 18px;
    background: #fff;
    border: 1px solid #d1ddea;
    border-top: 0;
    border-radius: 0 0 10px 10px;
}
.recipe-graph-panel {
    border: 1px solid #d1ddea;
    border-radius: 10px;
    background: #f5f7fa;
    min-width: 0;
    overflow: hidden;
    grid-row: span 2;
}
.recipe-graph-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
    padding: 15px 18px;
    border-bottom: 1px solid #d1ddea;
}
.recipe-graph-header > div {
    display: flex;
    align-items: baseline;
    gap: 16px;
}
.recipe-graph-header h3 {
    font-size: 1.14rem;
    font-weight: 520;
    color: #1d3044;
}
.recipe-graph-header span,
.recipe-package-action span {
    color: #4d647d;
    font-size: 0.84rem;
}
.recipe-graph-input {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    padding: 12px 18px 0;
    color: #536980;
    font-size: 0.84rem;
}
.recipe-graph-input strong {
    color: #087e73;
    font-weight: 500;
}
.recipe-graph {
    display: flex;
    flex-direction: column;
    height: clamp(300px, 49vh, 570px);
    min-width: 0;
}
.recipe-graph :deep(.graph-shell) {
    flex: 1;
    min-height: 0;
}
.recipe-package-action {
    margin: 0 16px 16px;
    width: calc(100% - 32px);
    display: grid;
    justify-items: start;
    gap: 4px;
    text-align: left;
    background: #e9f4f1;
    color: #087e73;
    border-color: #c8e2db;
}
.recipe-package-action[aria-pressed="true"] {
    border-color: #087e73;
}
.recipe-package-action strong {
    font-weight: 520;
}
.package-runtime,
.recipe-technical {
    padding: 8px 0;
    color: #37536c;
}
.package-runtime > label {
    margin: 12px 0;
}
.package-runtime {
    padding: 0;
    border-top: 1px solid #dce8ea;
    font-size: 14px;
    min-width: 0;
}
.package-runtime > summary {
    padding: 10px 0;
    color: #1c3d47;
    font-weight: 600;
    cursor: pointer;
}
.recipe-technical > .recipe-inspector-fields {
    margin-block-start: 12px;
}
.build-recipe-editor .pipeline-step {
    max-height: clamp(450px, 64vh, 690px);
    overflow: auto;
    margin: 0;
    padding: 18px;
    background: #fff;
    border: 1px solid #d1ddea;
    border-radius: 10px 10px 0 0;
}
.recipe-inspector-heading h3,
h3.recipe-inspector-heading {
    font-size: 1.18rem;
    font-weight: 520;
}
.recipe-tabs {
    display: flex;
    gap: 14px;
    margin-top: 10px;
    border-bottom: 1px solid #d4deea;
}
.recipe-tabs button.secondary {
    border: 0;
    border-bottom: 2px solid transparent;
    border-radius: 0;
    background: transparent;
    color: #536980;
}
.recipe-tabs button[aria-pressed="true"] {
    color: #087e73;
    border-bottom-color: #087e73;
}
.recipe-inspector-fields,
.package-output {
    display: grid;
    gap: 12px;
}
.recipe-field-label {
    color: #536980;
}
.package-output-current {
    display: grid;
    gap: 3px;
    padding: 9px 10px;
    border: 1px solid #d4e4eb;
    border-radius: 6px;
    background: #edf7f4;
    color: #087e73;
    overflow-wrap: anywhere;
}
.package-output-current strong {
    font-weight: 520;
}
.package-output-current span {
    color: #4e657b;
    font-size: 0.8rem;
}
.compact-recipe .build-recipe-editor {
    grid-template-columns: minmax(0, 1fr);
}
.compact-recipe .build-recipe-editor .pipeline-step,
.compact-recipe .recipe-save {
    padding: 0;
    border: 0;
    max-height: none;
}
.compact-recipe .recipe-save {
    grid-column: 1;
    padding-top: 8px;
}
.compact-recipe .recipe-save > button {
    width: auto;
}
@container (max-width: 820px) {
    .build-recipe-editor {
        grid-template-columns: minmax(0, 1fr);
        gap: 10px;
    }
    .build-recipe-editor .recipe-save {
        grid-column: 1;
    }
    .build-recipe-editor .pipeline-step {
        max-height: none;
    }
}
.pipeline-step {
    max-height: 64vh;
    overflow: auto;
    background: #fff;
}
@media (max-width: 820px) {
    .build-recipe-editor {
        grid-template-columns: minmax(0, 1fr);
    }
    .build-recipe-editor > button[type="submit"] {
        grid-column: 1;
    }
    .build-recipe-editor .pipeline-step {
        max-height: none;
    }
}
.pipeline-step {
    min-inline-size: 0;
    border: 1px solid var(--line, #d8e4e6);
    border-radius: 8px;
    padding: 12px 14px;
}
.pipeline-step legend {
    padding-inline: 5px;
}
.build-fields .input-reference {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px 10px;
}
.action-row {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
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
