<script setup lang="ts">
import { modelArchitecture } from "../utils/dsmTarget";
import { isNativeExport } from "../utils/containerRecipes";
import { useTargetProfile } from "../utils/targetProfile";
import { confirmAdmin } from "../utils/adminConfirmation";
import WorkflowEvents from "../components/WorkflowEvents.vue";
import WorkflowNodeList from "../components/WorkflowNodeList.vue";
import { nodeFailureHint, traceNodeId } from "../utils/workflowTrace";
import { formatDateTime } from "../utils/dateTime";
import PlatformDateTime from "../components/PlatformDateTime.vue";
import { computed, nextTick, onMounted, ref, watch } from "vue";
import RefreshInterval from "../components/RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import WorkflowPackageVersionFields from "../components/WorkflowPackageVersionFields.vue";
import WorkflowChangelogFields from "../components/WorkflowChangelogFields.vue";
import WorkflowChildRuns from "../components/WorkflowChildRuns.vue";
import WorkflowHttpFields from "../components/WorkflowHttpFields.vue";
import WorkflowCallFields from "../components/WorkflowCallFields.vue";
import WorkflowEntryFields from "../components/WorkflowEntryFields.vue";
import BuildAutomationPanel from "../components/BuildAutomationPanel.vue";
import WorkflowCalendarPicker from "../components/WorkflowCalendarPicker.vue";
import {
    calendarError,
    calendarLabel,
    defaultCalendar,
} from "../utils/workflowCalendar";
import WorkflowDecisionFields from "../components/WorkflowDecisionFields.vue";
import WorkflowGraph from "../components/WorkflowGraph.vue";
import WorkflowRunHistory from "../components/WorkflowRunHistory.vue";
import WorkflowRunMonitor from "../components/WorkflowRunMonitor.vue";
import WorkflowBuildMonitor from "../components/WorkflowBuildMonitor.vue";
import TraceCode from "../components/TraceCode.vue";
import WorkflowFailureNotifications from "../components/WorkflowFailureNotifications.vue";
import WorkflowNotificationDeliveryLog from "../components/WorkflowNotificationDeliveryLog.vue";
import WorkflowLinkFields from "../components/WorkflowLinkFields.vue";
import WorkflowLoopFields, {
    type LoopMode,
} from "../components/WorkflowLoopFields.vue";
import {
    groupLoop,
    inlineLoop,
    loopBounds,
    makeLoopDraft,
    ungroupLoop,
    workflowDependsOn as dependsOn,
} from "../utils/workflowLoop";
import WorkflowNodeLibrary from "../components/WorkflowNodeLibrary.vue";
import AdminFormDialog from "../components/AdminFormDialog.vue";
import AdminPagination from "../components/AdminPagination.vue";
import { requestPage, useAdminPage } from "../utils/adminPage";
import { loadLibraryDraft } from "../api/workflowLibrary";
import { safeDraft } from "../utils/workflowLibrary";
import AiDraftDialog from "../components/AiDraftDialog.vue";
import BuildTaskPanel from "../components/BuildTaskPanel.vue";
import WorkflowPackageFields from "../components/WorkflowPackageFields.vue";
import WorkflowScriptFields from "../components/WorkflowScriptFields.vue";
import WorkflowOnboardingFields from "../components/WorkflowOnboardingFields.vue";
import WorkflowScriptFiles from "../components/WorkflowScriptFiles.vue";
import WorkflowScriptValues from "../components/WorkflowScriptValues.vue";
import WorkflowPortBindings from "../components/WorkflowPortBindings.vue";
import WorkflowWebhookDialog from "../components/WorkflowWebhookDialog.vue";
import WorkflowCatalogFields from "../components/WorkflowCatalogFields.vue";
import WorkflowSpkInput from "../components/WorkflowSpkInput.vue";
import WorkflowResourceFields from "../components/WorkflowResourceFields.vue";
import WorkflowEnvironmentFields from "../components/WorkflowEnvironmentFields.vue";
import WorkflowApprovalFields from "../components/WorkflowApprovalFields.vue";
import WorkflowAcceptanceFields from "../components/WorkflowAcceptanceFields.vue";
import WorkflowMatrixResults from "../components/WorkflowMatrixResults.vue";
import { matrixError } from "../utils/spkMatrix";
import AdminAcceptancePage from "./AdminAcceptancePage.vue";
import {
    acceptanceError,
    defaultPolicy,
    isSpkMatrix,
    matrixArchitectures,
    simpleApproval,
} from "../utils/acceptance";
import WorkflowNotificationFields from "../components/WorkflowNotificationFields.vue";
import {
    configurableOutputs,
    detectsGit,
    followsResource,
    pythonResourceDefaults,
} from "../utils/workflowResources";
import {
    deleteBuildProject,
    getBuildProgress,
    listBuildProjects,
    listProjectRecipes,
    type BuildProject,
    type BuildTask,
    type PipelineRevision,
} from "../api/buildTasks";
import {
    createIndependentWorkflow,
    createProjectVerification,
    defaultChangelogMode,
    deleteWorkflowConfiguration,
    cancelWorkflowRun,
    deleteWorkflowRun,
    deleteWorkflowNodeTemplate,
    listWorkflowNodeTemplates,
    readWorkflow,
    readWorkflowTemplate,
    readWorkflowRun,
    decideWorkflowNode,
    workflowOutputs,
    workflowValueTypeLabels,
    listWorkflowNodePorts,
    type WorkflowNodePorts,
    type WorkflowValuePort,
    retryWorkflow,
    saveWorkflow,
    previewAdaptation,
    saveWorkflowNodeTemplate,
    startAutoVerification,
    startWorkflow,
    startWorkflowWithApplication,
    type WorkflowBranch,
    type WorkflowConfiguration,
    type WorkflowCall,
    type WorkflowDecision,
    type WorkflowEntry,
    type WorkflowKind,
    type WorkflowOutcome,
    type OnboardingRule,
    type WorkflowNodeContract,
    type WorkflowNodeTemplate,
    type WorkflowPosition,
    type WorkflowRun,
    type WorkflowRunSummary,
    type WorkflowScript,
    type WorkflowScriptFiles as ScriptFilePorts,
    type WorkflowScriptValues as ScriptValuePorts,
    type WorkflowStep,
} from "../api/upstreamWorkflow";

const defaultTarget = useTargetProfile();
const legacyModel = computed(
    () => defaultTarget.value?.legacyModel ?? "旧版目标",
);
const legacyArch = computed(() => defaultTarget.value?.legacyTarget?.arch);
const props = defineProps<{
    initialProjectId?: string;
    initialDraftId?: string;
    initialEntryId?: string;
    initialRunId?: string;
    returnLabel?: string;
    initialNodeId?: string;
    initialKeyword?: string;
    actor?: string;
}>();
const emit = defineEmits<{
    openProject: [projectId: string];
    openLibrary: [projectId: string];
    openAcceptance: [projectId: string];
    openArtifact: [artifactId: string];
    openBuild: [task: BuildTask];
    editorState: [active: boolean];
    returnToHistory: [];
}>();

const nodeTypes: Record<
    WorkflowKind,
    { name: string; input: string; output: string; color: string }
> = {
    RESOURCE: {
        name: "资源来源",
        input: "来源类型及版本条件",
        output: "源码、归档或成品 SPK",
        color: "purple",
    },
    ENVIRONMENT: {
        name: "环境依赖",
        input: "一个或多个具名依赖",
        output: "按名称绑定的依赖归档",
        color: "teal",
    },
    DETECT: {
        name: "检测版本",
        input: "项目版本规则",
        output: "固定的版本与提交",
        color: "purple",
    },
    RESOLVE_RELEASE: {
        name: "解析指定发行版",
        input: "仓库地址和发行标签",
        output: "固定的发行版和附件清单",
        color: "purple",
    },
    RELEASE_ARCHIVE: {
        name: "获取发行版依赖",
        input: "发行版与附件名称",
        output: "已校验的依赖归档",
        color: "teal",
    },
    FETCH_ARCHIVE: {
        name: "获取镜像依赖",
        input: "归档地址和预期 SHA-256",
        output: "已校验的依赖归档",
        color: "teal",
    },
    READ_SOURCE_VALUE: {
        name: "读取源码字段",
        input: "固定源码、文件格式和字段",
        output: "可绑定的字段文本",
        color: "blue",
    },
    PREPARE_NPM: {
        name: "准备 npm 依赖",
        input: "固定源码与 package-lock.json 路径",
        output: "npm 离线缓存归档",
        color: "teal",
    },
    PREPARE_UV: {
        name: "准备 Python 依赖",
        input: "固定源码、uv.lock 路径、架构和 CPython 版本",
        output: "Python 离线 wheel 归档",
        color: "teal",
    },
    PREPARE_SOURCE: {
        name: "准备固定源码",
        input: "公开 GitHub 仓库与固定提交",
        output: "构建可用的源码归档",
        color: "purple",
    },
    DOWNLOAD_SPK: {
        name: "下载发行附件",
        input: "固定版本的 SPK 附件",
        output: "暂存的 SPK 文件",
        color: "purple",
    },
    USE_SPK: {
        name: "上传或选择 SPK",
        input: "本地上传或已入库的安装包",
        output: "固定的 SPK 版本与摘要",
        color: "purple",
    },
    DISCOVER_SPK: {
        name: "官网下载页",
        input: "HTML 页面地址与附件文件名后缀",
        output: "页面中唯一匹配的 SPK 下载链接",
        color: "purple",
    },
    FETCH_SPK: {
        name: "下载直链 SPK",
        input: "允许访问的 HTTPS 地址与预期 SHA-256",
        output: "已检查摘要的 SPK 草稿",
        color: "purple",
    },
    CATALOG_SPK: {
        name: "第三方套件源",
        input: "已配置套件源、套件标识与 DSM 目标",
        output: "来源目录中最新匹配的 SPK 草稿",
        color: "purple",
    },
    BUILD_SPK: {
        name: "构建与打包（兼容）",
        input: "固定提交与已审批构建配方",
        output: "构建与测试 → SPK 草稿",
        color: "teal",
    },
    BUILD_APPLICATION: {
        name: "构建与测试",
        input: "源码与已审批构建步骤",
        output: "应用归档",
        color: "teal",
    },
    PACKAGE_SPK: {
        name: "生成 SPK",
        input: "应用归档与套件配置",
        output: "SPK 草稿",
        color: "teal",
    },
    VERIFY_SPK: {
        name: "校验套件",
        input: "下载或构建的 SPK",
        output: "摘要、DSM 兼容性及自动验收结果",
        color: "blue",
    },
    DEVICE_ACCEPTANCE: {
        name: "实机验收",
        input: "已入库并通过套件校验的单个 SPK",
        output: "测试设备安装或升级验收通过的 SPK",
        color: "amber",
    },
    IMPORT_SPK: {
        name: "草稿入库",
        input: "已校验的 SPK",
        output: "保留上游来源的安装包草稿",
        color: "teal",
    },
    APPROVAL: {
        name: "审批",
        input: "待审草稿",
        output: "已通过审批的安装包",
        color: "amber",
    },
    PUBLISH: {
        name: "发布套件",
        input: "已审批的 SPK",
        output: "可在套件目录发现的版本",
        color: "teal",
    },
    GATE: {
        name: "人工审批",
        input: "管理员审批决定",
        output: "通过 / 拒绝",
        color: "amber",
    },
    HTTP: {
        name: "HTTP 请求",
        input: "连接与请求正文",
        output: "HTTP 状态与响应",
        color: "blue",
    },
    NOTIFY: {
        name: "通知",
        input: "消息正文与连接",
        output: "投递状态与响应",
        color: "teal",
    },
    MERGE: {
        name: "分支汇合",
        input: "多个前置分支",
        output: "汇合后继续执行",
        color: "amber",
    },
    FOR_EACH: {
        name: "遍历列表",
        input: "JSON 数组",
        output: "有序汇总 results",
        color: "teal",
    },
    REPEAT: {
        name: "循环执行",
        input: "初始值与循环次数",
        output: "历次结果 results",
        color: "teal",
    },
    CALL: {
        name: "调用子流水线",
        input: "可配置参数",
        output: "子流程结果 result",
        color: "blue",
    },
    IF: {
        name: "条件判断",
        input: "前置脚本的输出值",
        output: "成立 / 不成立",
        color: "amber",
    },
    SCRIPT: {
        name: "Worker 脚本",
        input: "固定 Git 提交与构建镜像",
        output: "退出状态和执行日志",
        color: "blue",
    },
    CHECK_PACKAGE: {
        name: "核对套件标识",
        input: "已下载或构建的 SPK",
        output: "包内标识匹配结果",
        color: "blue",
    },
};
const labels: Record<WorkflowRun["state"], string> = {
    QUEUED: "排队中",
    RUNNING: "执行中",
    WAITING: "等待中",
    FAILED: "失败",
    CANCELLING: "取消中",
    CANCELLED: "已取消",
    SUCCEEDED: "完成",
};
const projects = ref<BuildProject[]>([]);
const projectId = ref("");
const approvedRevisions = ref<PipelineRevision[]>([]);
const verificationRecipes = ref(new Set<string>());
const nodePorts = ref<WorkflowNodePorts[]>([]);
const configuration = ref<WorkflowConfiguration>();
const editingDraftId = ref("");
const aiCanvasOpen = ref(false);

function applyCanvas(configurationDraft: WorkflowConfiguration) {
    const current = configuration.value;
    configuration.value = {
        ...configurationDraft,
        revision: current?.revision ?? null,
    };
    selectNode(configurationDraft.steps[0]?.id ?? "");
    notice.value = "AI 草稿已应用到画布，请预览后保存。";
}
const stored = ref("");
const scheduleEditorKey = ref(0);
const selectedId = ref("");
type Link = { from: string; to: string };
const selectedLink = ref<Link | null>(null);
const loopDraft = ref<{
    entry: WorkflowStep;
    exit: WorkflowStep;
    body: WorkflowStep[];
    ids: Set<string>;
}>();
const loopPreviewOpen = ref(false);
const triggerSelected = ref(false);
const entryId = ref("");
const selectedEntry = computed(() =>
    configuration.value?.entries?.find((entry) => entry.id === entryId.value),
);
const entryRoots = computed(() =>
    (configuration.value?.steps ?? [])
        .filter((step) => !step.after.length)
        .map((step) => ({
            id: step.id,
            title: step.name || nodeTypes[step.kind].name,
        })),
);
const childRun = ref<WorkflowRun>();
const genericKinds = new Set<WorkflowKind>([
    "ENVIRONMENT",
    "DISCOVER_SPK",
    "SCRIPT",
    "RESOLVE_RELEASE",
    "RELEASE_ARCHIVE",
    "FETCH_ARCHIVE",
    "READ_SOURCE_VALUE",
    "PREPARE_NPM",
    "PREPARE_UV",
    "PREPARE_SOURCE",
    "IF",
    "MERGE",
    "FOR_EACH",
    "REPEAT",
    "CALL",
    "GATE",
    "HTTP",
    "NOTIFY",
]);
const nodeGroups: Record<WorkflowKind, string> = {
    RESOURCE: "source",
    ENVIRONMENT: "dependencies",
    DETECT: "source",
    RESOLVE_RELEASE: "source",
    READ_SOURCE_VALUE: "source",
    PREPARE_SOURCE: "source",
    PREPARE_NPM: "dependencies",
    PREPARE_UV: "dependencies",
    RELEASE_ARCHIVE: "dependencies",
    FETCH_ARCHIVE: "dependencies",
    SCRIPT: "execution",
    HTTP: "execution",
    NOTIFY: "execution",
    IF: "control",
    MERGE: "control",
    FOR_EACH: "control",
    REPEAT: "control",
    CALL: "control",
    GATE: "control",
    DOWNLOAD_SPK: "source",
    DISCOVER_SPK: "source",
    USE_SPK: "source",
    FETCH_SPK: "source",
    CATALOG_SPK: "source",
    BUILD_SPK: "build",
    BUILD_APPLICATION: "build",
    PACKAGE_SPK: "build",
    VERIFY_SPK: "spk",
    DEVICE_ACCEPTANCE: "spk",
    IMPORT_SPK: "spk",
    APPROVAL: "spk",
    PUBLISH: "spk",
    CHECK_PACKAGE: "spk",
};
const sourceFileKinds = new Set<WorkflowKind>([
    "READ_SOURCE_VALUE",
    "PREPARE_NPM",
    "PREPARE_UV",
    "PREPARE_SOURCE",
]);
const sourcePortLabels = {
    repository: "Git 仓库",
    commit: "固定提交 SHA",
    path: "源码内文件路径",
    format: "读取格式",
    selector: "字段名称或路径",
    platform: "目标架构",
    python: "CPython ABI",
    sourceMode: "无匹配 wheel 时",
    sourceArchive: "已准备源码（可选）",
    application: "应用归档",
    url: "SPK 下载地址",
    sha256: "预期 SHA-256",
};
const sourceFormatChoices = {
    format: [
        { label: "键值赋值", value: "ASSIGNMENT" },
        { label: "JSON（Pointer）", value: "JSON" },
        { label: "TOML（点分键）", value: "TOML" },
    ],
};
const websitePortLabels = { url: "官网下载页地址", suffix: "附件文件名后缀" };
const pythonPortChoices = {
    platform: [
        { label: "Linux x86_64", value: "linux-x86_64" },
        { label: "Linux aarch64", value: "linux-aarch64" },
    ],
    sourceMode: [
        { label: "仅收录 wheel", value: "wheels" },
        { label: "收录锁定的源码归档", value: "fallback" },
    ],
};
const serviceKinds = new Set<WorkflowKind>(["HTTP", "NOTIFY"]);
const approvalNote = ref("");
const failureNotificationsOpen = ref(false);
const assignedApprover = computed(
    () =>
        selectedNodeRun.value?.approver ??
        selectedStep.value?.settings?.approval?.approver,
);
const callKinds = new Set<WorkflowKind>(["FOR_EACH", "REPEAT", "CALL"]);
const valuesDialog = ref(false);
const graph = ref<InstanceType<typeof WorkflowGraph>>();
const acceptingNode = ref(false);
const nodeTemplates = ref<WorkflowNodeTemplate[]>([]);
const nodeDialog = ref(false);
const workspaceDialog = ref(false);
const workspaceParent = ref<BuildProject>();
const workspaceName = ref("");
const workspaceError = ref("");
const verificationDialog = ref(false);
const verificationRepository = ref("");
const verificationDetails =
    "每次重新拉取源码，自动识别入口、准备依赖、编译构建并组装 SPK，再在隔离环境中运行包内应用。验证包不安装、不发布。";
const scriptDialog = ref(false);
const webhookDialog = ref(false);
const scriptDraft = ref<WorkflowScript>();
const libraryBusy = ref(false);
const libraryError = ref("");
const templateDraft = ref<
    Omit<WorkflowNodeTemplate, "contract"> & {
        values?: ScriptValuePorts | null;
        files?: ScriptFilePorts | null;
        onboarding?: OnboardingRule | null;
    }
>();
const templateHasPorts = computed(() => {
    const { values, files } = templateDraft.value ?? {};
    return Boolean(
        values?.inputs.length ||
        values?.outputs.length ||
        files?.inputs.length ||
        files?.output,
    );
});
const templatePortsDialog = ref(false);
const artifactTemplates = {
    uploaded: "UPLOAD",
    direct: "DIRECT",
    catalog: "CATALOG",
    website: "WEBSITE",
} as const;
const templateKind = ref<
    | keyof typeof artifactTemplates
    | "release"
    | "build"
    | "local-application"
    | "matrix"
    | "empty"
    | ""
>("");
const recipeOpen = ref(false);
const packageInspector = ref(false);
const recipeInspectorTarget = ref<HTMLElement>();
const controlsMenu = ref<HTMLDetailsElement>();
const templatesMenu = ref<HTMLDetailsElement>();
const activePackageInspector = computed(
    () =>
        packageInspector.value &&
        !recipeOpen.value &&
        !selectedRun.value &&
        selectedStep.value?.id === recipeNodeId.value,
);

const recipeView = ref<"steps" | "package">("steps");
const recipeNodeId = ref("");
const recipeNode = computed(() =>
    configuration.value?.steps.find((step) => step.id === recipeNodeId.value),
);
const recipeParents = computed(
    () =>
        configuration.value?.steps.filter((step) =>
            recipeNode.value?.after.includes(step.id),
        ) ?? [],
);
const recipeSuccessors = computed(
    () =>
        configuration.value?.steps.filter((step) =>
            step.after.includes(recipeNodeId.value),
        ) ?? [],
);
const propertyTab = ref<"details" | "ports">("details");
const manualOpen = ref(false);
const busy = ref(false);
const projectKeyword = ref("");
const projectKind = ref("");
const {
    data: projectPage,
    busy: loadingProjects,
    error: projectsError,
    page: projectPageNumber,
    pageSize: projectPageSize,
    pageCount: projectPageCount,
    total: projectTotal,
    load: loadProjectPage,
    search: searchProjects,
} = useAdminPage(
    (page, filters) =>
        requestPage<BuildProject>(
            "/api/admin/upstream/projects/page",
            page,
            filters,
        ),
    () => ({ keyword: projectKeyword.value, kind: projectKind.value }),
);
const error = ref("");
const historyError = ref("");
const notice = ref("");
const historyChanged = ref(0);
const listHistoryOpen = ref(false);
const applicationRunOpen = ref(false);
const applicationFile = ref<File>();
const applicationVersion = ref("");
const applicationSha256 = ref("");
const historyProject = ref<BuildProject>();
const runId = ref("");
const selectedRun = computed(() =>
    childRun.value?.id === runId.value ? childRun.value : undefined,
);
const inspectorWidth = ref<number>();
let inspectorDrag: { pointer: number; x: number; width: number } | undefined;

function setInspectorWidth(handle: HTMLElement, width: number) {
    const layout = handle.parentElement;
    if (!layout) return;
    const available = layout.clientWidth * (selectedRun.value ? 0.64 : 0.55);
    inspectorWidth.value = Math.round(
        Math.min(Math.max(width, 260), 840, available),
    );
}

function startInspectorResize(event: PointerEvent) {
    const handle = event.currentTarget as HTMLElement;
    const panel = handle.nextElementSibling;
    if (event.button !== 0 || !panel) return;
    inspectorDrag = {
        pointer: event.pointerId,
        x: event.clientX,
        width: panel.getBoundingClientRect().width,
    };
    handle.setPointerCapture(event.pointerId);
}

function moveInspectorResize(event: PointerEvent) {
    if (!inspectorDrag || event.pointerId !== inspectorDrag.pointer) return;
    setInspectorWidth(
        event.currentTarget as HTMLElement,
        inspectorDrag.width + inspectorDrag.x - event.clientX,
    );
}

function endInspectorResize(event: PointerEvent) {
    if (inspectorDrag?.pointer === event.pointerId) inspectorDrag = undefined;
}

function resizeInspectorByKey(event: KeyboardEvent) {
    const handle = event.currentTarget as HTMLElement;
    const width = handle.nextElementSibling?.getBoundingClientRect().width;
    if (width === undefined) return;
    if (event.key === "ArrowLeft") setInspectorWidth(handle, width + 24);
    else if (event.key === "ArrowRight") setInspectorWidth(handle, width - 24);
    else if (event.key === "Home") setInspectorWidth(handle, 260);
    else if (event.key === "End") setInspectorWidth(handle, 840);
    else return;
    event.preventDefault();
}
const selectedProject = computed(() =>
    projects.value.find((project) => project.id === projectId.value),
);
const independent = computed(
    () => selectedProject.value?.source === "WORKSPACE",
);
const taggedSource = computed(() =>
    ["RELEASE", "TAG", "LATEST_TAG"].includes(
        selectedProject.value?.source ?? "",
    ),
);
const dirty = computed(
    () => JSON.stringify(configuration.value) !== stored.value,
);
function publicGitHubRepository(repository?: string) {
    return /^https:\/\/github\.com\/[A-Za-z0-9-]{1,39}\/(?!\.{1,2}\/?$)[A-Za-z0-9_.-]{1,100}\/?$/.test(
        repository ?? "",
    );
}
const canCreateVerification = computed(() => {
    const project = selectedProject.value;
    return (
        project &&
        publicGitHubRepository(project.repository) &&
        (project.source === "BRANCH" || project.source === "TAG") &&
        !project.credentialId &&
        !project.githubCredentialId &&
        configuration.value &&
        !configuration.value.revision &&
        !editingDraftId.value &&
        !selectedRun.value &&
        !recipeOpen.value
    );
});
const verificationFlow = computed(() =>
    configuration.value?.steps.some(
        (step) =>
            step.kind === "BUILD_SPK" &&
            verificationRecipes.value.has(step.value),
    ),
);
const completionLabel = computed(() => {
    if (
        !configuration.value?.monitorOnly ||
        !configuration.value.revision ||
        !selectedProject.value ||
        independent.value ||
        selectedRun.value ||
        recipeOpen.value
    )
        return "";
    return selectedProject.value.releaseAssetSuffix
        ? "补全成品 SPK 流程"
        : "补全源码构建流程";
});
const visibleSteps = computed(
    () => selectedRun.value?.steps ?? configuration.value?.steps ?? [],
);
const selectedRunIndex = computed(() =>
    visibleSteps.value.findIndex((step) => step.id === selectedId.value),
);
const selectedStep = computed(() => visibleSteps.value[selectedRunIndex.value]);
const legacyVerificationIds = ref(new Set<string>());
const verificationTarget = computed({
    get() {
        const step = selectedStep.value;
        if (step?.settings?.checks?.targetModel != null) return "model";
        const arch = step?.targetArchitecture;
        if (
            arch != null &&
            ![legacyArch.value, "x86_64", "armv8"].includes(arch)
        )
            return "chip";
        return arch ?? null;
    },
    set(value: string | null) {
        const step = selectedStep.value;
        if (step?.kind !== "VERIFY_SPK") return;
        const profile = defaultTarget.value?.profiles?.find(
            (item) => value === item.model + "@" + item.firmware,
        );
        if (value?.includes("@") && !profile) return;
        if (profile) step.value = profile.firmware;
        step.targetArchitecture =
            profile?.arch ??
            (value === "model" || value === "chip" ? "" : value);
        step.settings = {
            ...step.settings,
            checks: {
                ...step.settings?.checks,
                targetModel: profile?.model ?? (value === "model" ? "" : null),
            },
        };
    },
});
function editTargetModel(event: Event) {
    const step = selectedStep.value;
    if (step?.kind !== "VERIFY_SPK") return;
    const targetModel = (event.target as HTMLInputElement).value.trim();
    step.settings = {
        ...step.settings,
        checks: { ...step.settings?.checks, targetModel },
    };
    step.targetArchitecture = modelArchitecture(targetModel) ?? "";
}
const approvedPackageProfiles = computed(() =>
    approvedRevisions.value.filter((revision) => revision.packageInfo),
);
const activePackageProfile = computed(() =>
    approvedPackageProfiles.value.find(
        (revision) => revision.id === selectedStep.value?.value,
    ),
);
const activeLink = computed(() => {
    const link = selectedLink.value;
    const from = visibleSteps.value.find((step) => step.id === link?.from);
    const to = visibleSteps.value.find((step) => step.id === link?.to);
    return from && to?.after.includes(from.id) ? { from, to } : null;
});
const selectedLoop = computed(() => {
    const link = selectedLink.value;
    const step = visibleSteps.value.find(
        (item) =>
            item.id === selectedId.value ||
            (link?.from === link?.to && item.id === link?.from),
    );
    return inlineLoop(step) && (!selectedRun.value || link?.from === step?.id)
        ? step
        : undefined;
});
const loopCall = computed<WorkflowCall | undefined>(() =>
    loopDraft.value
        ? {
              projectId: null,
              argument: [],
              steps: loopDraft.value.body,
          }
        : (selectedLoop.value?.call ?? undefined),
);
const loopMode = computed<LoopMode>(() =>
    selectedLoop.value?.kind === "FOR_EACH"
        ? "LIST"
        : selectedLoop.value?.call?.untilTrue
          ? "UNTIL"
          : "COUNT",
);
const loopPath = computed(() => {
    const scope = loopDraft.value;
    const bounds = loopBounds(loopCall.value?.steps ?? []);
    const entry = scope?.entry ?? bounds.entry;
    const exit = scope?.exit ?? bounds.exit;
    return entry && exit ? [nodeTitle(exit), nodeTitle(entry)] : [];
});
const loopPorts = computed(() => workflowPorts(loopCall.value?.steps ?? []));
const loopInputs = computed(() => {
    const entry = loopDraft.value?.entry ?? selectedLoop.value;
    return workflowPorts(
        visibleSteps.value.filter(
            (step) =>
                entry?.after.includes(step.id) && readsOutputs(entry, step),
        ),
    );
});
const loopReturnLink = computed(() => {
    const { entry, exit } = loopBounds(loopCall.value?.steps ?? []);
    return entry && exit ? { from: exit.id, to: entry.id } : null;
});
const runningNodeIds = computed(() =>
    selectedRun.value?.state === "RUNNING"
        ? selectedRun.value.nodes
              .filter((node) => node.state === "RUNNING")
              .map((node) => node.id)
        : [],
);
const traversedLinks = computed(() =>
    selectedRun.value?.nodes.flatMap((node) =>
        (node.incoming ?? []).map((id) => id + "/" + node.id),
    ),
);
const linkRunStatus = computed(() => {
    const link = activeLink.value;
    if (!link || !selectedRun.value) return "";
    const target = selectedRun.value.nodes.find(
        (node) => node.id === link.to.id,
    );
    if (target?.incoming?.includes(link.from.id)) return "本次运行已经过";
    if (target?.incoming != null || target?.state === "SKIPPED")
        return "本次运行未经过";
    return "尚未流转";
});

const selectedNodeRun = computed(() =>
    selectedRun.value?.nodes.find((node) => node.id === selectedId.value),
);
const buildMonitor = ref<InstanceType<typeof WorkflowBuildMonitor>>();
const failureHint = computed(() =>
    nodeFailureHint(
        selectedStep.value?.kind,
        selectedNodeRun.value,
        buildMonitor.value?.task,
    ),
);
const inspector = ref<HTMLElement>();
watch(
    [runId, selectedId],
    () => {
        if (selectedRun.value && inspector.value) inspector.value.scrollTop = 0;
    },
    { flush: "post" },
);
const tracingGraph = ref(false);
const autoFollow = ref(false);
const eventQuery = computed(() =>
    runId.value === props.initialRunId &&
    props.initialNodeId === selectedId.value
        ? props.initialKeyword
        : undefined,
);
function setTraceView(graphView: boolean) {
    tracingGraph.value = graphView;
    if (!graphView && !selectedId.value && selectedRun.value)
        selectNode(traceNodeId(selectedRun.value));
}
function followNode() {
    autoFollow.value = !autoFollow.value;
    if (autoFollow.value && selectedRun.value)
        selectNode(traceNodeId(selectedRun.value));
}
function inspectNode(id: string) {
    if (selectedRun.value) autoFollow.value = false;
    selectNode(id);
}
function runNodeTitle(id: string) {
    const step = selectedRun.value?.steps.find((item) => item.id === id);
    return step?.name || (step && nodeTypes[step.kind].name) || id;
}

function outputsFor(step: WorkflowStep) {
    if (
        inlineLoop(step) &&
        step.call?.steps?.some((item) => item.kind === "VERIFY_SPK")
    ) {
        return [
            { name: "results", type: "JSON" },
            { name: "artifactIds", type: "JSON" },
        ] satisfies WorkflowValuePort[];
    }
    if (step.kind === "APPROVAL" && step.value === "WORKFLOW") {
        return [
            { name: "approved", type: "BOOLEAN" },
            { name: "note", type: "STRING" },
        ] satisfies WorkflowValuePort[];
    }
    return (
        configurableOutputs(step) ??
        workflowOutputs(
            step,
            nodePorts.value.find((entry) => entry.kind === step.kind),
        )
    );
}

function requiresGitCheckout(step: WorkflowStep) {
    if (step.kind !== "BUILD_SPK" && step.kind !== "BUILD_APPLICATION")
        return false;
    const variants = step.settings?.variants ?? [];
    const revisions = new Set(
        variants.length ? variants.map((item) => item.revision) : [step.value],
    );
    if (step.settings?.fallbackRevision)
        revisions.add(step.settings.fallbackRevision);
    return approvedRevisions.value.some(
        (item) =>
            revisions.has(item.id) &&
            item.stages.some((stage) => stage.executor === "buildkit-shell"),
    );
}

function hasSourceArchive(step: WorkflowStep) {
    return step.values?.inputs.some((input) => input.name === "sourceArchive");
}

function unbindSourceArchive(step: WorkflowStep) {
    if (step.values)
        step.values.inputs = step.values.inputs.filter(
            (input) => input.name !== "sourceArchive",
        );
}

function inputsFor(step: WorkflowStep): WorkflowValuePort[] {
    if (step.kind === "BUILD_SPK" || step.kind === "BUILD_APPLICATION") {
        const revision = approvedRevisions.value.find(
            (item) => item.id === step.value,
        );
        const names =
            revision?.stages?.flatMap((stage) =>
                stage.dependencyInput ? [stage.dependencyInput] : [],
            ) ?? [];
        const sourceInputs: WorkflowValuePort[] =
            independent.value || requiresGitCheckout(step)
                ? []
                : [
                      {
                          name: "sourceArchive",
                          type: "SOURCE_ARCHIVE",
                          optional: true,
                      },
                  ];
        return [
            ...sourceInputs,
            ...[...new Set(names)].map((name): WorkflowValuePort => ({
                name,
                type: "ARCHIVE",
            })),
        ];
    }
    return (
        nodePorts.value.find((entry) => entry.kind === step.kind)?.inputs ?? []
    );
}
const fixedInputs = computed(() =>
    selectedStep.value ? inputsFor(selectedStep.value) : [],
);
const replacedKinds = new Set<WorkflowKind>([
    "BUILD_SPK",
    "IF",
    "MERGE",
    "FOR_EACH",
    "REPEAT",
    "DETECT",
    "DOWNLOAD_SPK",
    "DISCOVER_SPK",
    "USE_SPK",
    "FETCH_SPK",
    "CATALOG_SPK",
    "PREPARE_SOURCE",
    "PREPARE_NPM",
    "PREPARE_UV",
    "RELEASE_ARCHIVE",
    "FETCH_ARCHIVE",
    "IMPORT_SPK",
    "GATE",
    "CHECK_PACKAGE",
]);
const addable = computed(() =>
    (Object.keys(nodeTypes) as WorkflowKind[]).filter(
        (kind) => !replacedKinds.has(kind),
    ),
);
const libraryItems = computed(() => [
    ...addable.value.map((kind) => ({
        key: kind,
        title: nodeTypes[kind].name,
        description: nodeTypes[kind].output,
        color: nodeTypes[kind].color,
        group: nodeGroups[kind],
    })),
    ...nodeTemplates.value.map((item) => ({
        key: "custom:" + item.id,
        title: item.name,
        color: "amber",
        custom: true,
        group: "custom",
        description: item.contract?.onboarding
            ? `接入规则 · ${item.contract.onboarding.architecture} · ${item.contract.onboarding.matchFiles.length} 个文件`
            : item.contract
              ? "输入 " +
                (item.contract.inputs.length +
                    item.contract.fileInputs.length) +
                " 个 · 输出 " +
                (item.contract.outputs.length +
                    Number(item.contract.fileOutput)) +
                " 个"
              : undefined,
    })),
]);
const inputChoices = computed(() => {
    const selected = selectedStep.value;
    const steps = configuration.value?.steps ?? [];
    return steps.filter(
        (step) =>
            selected &&
            !["DETECT", "SCRIPT", "BUILD_APPLICATION"].includes(step.kind) &&
            dependsOn(selected, step.id, steps),
    );
});
const fileSources = computed(() => {
    const step = selectedStep.value;
    if (!step) return [];
    return (configuration.value?.steps ?? [])
        .filter(
            (item) =>
                item.kind === "SCRIPT" &&
                item.files?.output &&
                step.after.includes(item.id) &&
                (step.conditions?.[item.id] ?? "SUCCEEDED") === "SUCCEEDED",
        )
        .map((item) => ({
            id: item.id,
            label: item.name || nodeTypes.SCRIPT.name,
        }));
});
const fileOutputUsed = computed(() =>
    (configuration.value?.steps ?? []).some((step) =>
        step.files?.inputs.some((input) => input.stepId === selectedId.value),
    ),
);
const valueSources = computed(() => {
    const step = selectedStep.value;
    if (!step) return [];
    return (configuration.value?.steps ?? [])
        .filter(
            (item) => step.after.includes(item.id) && readsOutputs(step, item),
        )
        .flatMap((item) =>
            outputsFor(item).map((port) => ({
                stepId: item.id,
                name: port.name,
                type: port.type,
                label:
                    (item.name || nodeTypes[item.kind].name) +
                    " → " +
                    port.name,
            })),
        );
});
const portSources = computed(() => {
    const step = selectedStep.value;
    const steps = configuration.value?.steps ?? [];
    if (!step) return [];
    return steps
        .filter(
            (item) => step.after.includes(item.id) && readsOutputs(step, item),
        )
        .flatMap((item) =>
            outputsFor(item).map((port) => ({
                ...port,
                stepId: item.id,
                label:
                    (item.name || nodeTypes[item.kind].name) +
                    " → " +
                    port.name,
            })),
        );
});

const fallbackOptions = computed(() => {
    const step = selectedStep.value;
    const current = approvedRevisions.value.find(
        (item) => item.id === step?.value,
    );
    return current
        ? approvedRevisions.value.filter(
              (item) =>
                  item.id !== current.id &&
                  item.template === current.template &&
                  item.artifactPath === current.artifactPath &&
                  (step?.kind === "BUILD_APPLICATION"
                      ? item.schemaVersion >= 4
                      : item.packageInfo === current.packageInfo),
          )
        : [];
});
function changeFallback(event: Event) {
    const step = selectedStep.value;
    if (!step) return;
    step.settings = {
        ...step.settings,
        fallbackRevision: (event.target as HTMLSelectElement).value || null,
    };
    if (requiresGitCheckout(step)) unbindSourceArchive(step);
}
function changeBuildRecipe() {
    if (selectedStep.value?.settings)
        delete selectedStep.value.settings.fallbackRevision;
    const step = selectedStep.value;
    if (!step?.values) return;
    const names = new Set(fixedInputs.value.map(({ name }) => name));
    step.values.inputs = step.values.inputs.filter((input) =>
        names.has(input.name),
    );
}

function readsOutputs(target: WorkflowStep, source: WorkflowStep) {
    const outcome = target.conditions?.[source.id] ?? "SUCCEEDED";
    return (
        outcome === "SUCCEEDED" ||
        (["GATE", "APPROVAL"].includes(source.kind) &&
            (outcome === "TRUE" || outcome === "FALSE")) ||
        (serviceKinds.has(source.kind) && outcome === "FAILED")
    );
}
const usedOutputs = computed(() =>
    (configuration.value?.steps ?? []).flatMap((step) => [
        ...(step.values?.inputs ?? []).flatMap(({ binding }) =>
            binding?.stepId === selectedId.value ? [binding.output] : [],
        ),
        ...(step.action?.input?.stepId === selectedId.value
            ? [step.action.input.output]
            : []),
        ...(step.call?.input?.stepId === selectedId.value
            ? [step.call.input.output]
            : []),
        ...(step.decision?.source.stepId === selectedId.value
            ? [step.decision.source.output]
            : []),
    ]),
);
const triggerDetails = computed(() => {
    if (selectedRun.value) return selectedRun.value.ref;
    if (!configuration.value?.scheduled) return "手动或 Webhook";
    return calendarLabel(
        configuration.value.calendar,
        configuration.value.intervalMinutes,
    );
});
function revisionArchitecture(revision: PipelineRevision) {
    return (
        /^arch=(?:"([^"]+)"|'([^']+)'|([^\s]+))/m
            .exec(revision.packageInfo)
            ?.slice(1)
            .find(Boolean) ?? "未声明架构"
    );
}

function defaultValue(kind: WorkflowKind) {
    switch (kind) {
        case "RESOURCE":
            return independent.value || visibleSteps.value.some(detectsGit)
                ? "UPLOAD"
                : "GIT";
        case "VERIFY_SPK":
            return defaultTarget.value?.firmware ?? "";
        case "DEVICE_ACCEPTANCE":
            return JSON.stringify(defaultPolicy());
        case "BUILD_APPLICATION":
            return (
                approvedRevisions.value.find(
                    (item) =>
                        item.schemaVersion >= 4 && item.template !== "package",
                )?.id ?? ""
            );
        case "PACKAGE_SPK":
            return (
                approvedRevisions.value.find(
                    (item) => item.template === "package",
                )?.id ?? ""
            );
        case "BUILD_SPK":
            return (
                approvedRevisions.value.find(
                    (item) => item.template !== "package" && item.packageInfo,
                )?.id ?? ""
            );
        default:
            return "";
    }
}

function useConfiguration(value: WorkflowConfiguration) {
    scheduleEditorKey.value++;
    value.tagOnly ??= !independent.value;
    for (const entry of value.entries ?? []) {
        if (entry.mode === "CRON") entry.newVersionOnly ??= !independent.value;
    }
    // 停用后重新启用时，固定间隔会从保存时重新起算。
    if (!value.scheduled && value.calendar?.frequency === "INTERVAL") {
        value.calendar.nextCheckAt = null;
    }
    legacyVerificationIds.value = new Set(
        value.revision
            ? value.steps
                  .filter(
                      (step) =>
                          step.kind === "VERIFY_SPK" &&
                          !step.targetArchitecture,
                  )
                  .map((step) => step.id)
            : [],
    );
    configuration.value = value;
    stored.value = JSON.stringify(value);
    if (
        !triggerSelected.value &&
        !value.steps.some((step) => step.id === selectedId.value)
    ) {
        selectedId.value = value.steps[0]?.id ?? "";
    }
}

function selectTrigger(id = "") {
    if (selectedRun.value) autoFollow.value = false;
    selectLink(null);
    entryId.value = id;
    triggerSelected.value = true;
    selectedId.value = "";
}

function addEntry() {
    const current = configuration.value;
    if (!current || (current.entries?.length ?? 0) >= 24) return;
    const id = crypto.randomUUID();
    current.entries ??= [];
    current.entries.push({
        id,
        name: "定时触发",
        mode: "CRON",
        enabled: true,
        roots: entryRoots.value.length === 1 ? [entryRoots.value[0].id] : [],
        calendar: defaultCalendar(),
        newVersionOnly: !independent.value,
    });
    selectTrigger(id);
}

function updateEntry(value: WorkflowEntry) {
    const entries = configuration.value?.entries;
    const index = entries?.findIndex((entry) => entry.id === value.id) ?? -1;
    if (entries && index >= 0) entries[index] = value;
}

function removeEntry() {
    if (!configuration.value) return;
    configuration.value.entries = configuration.value.entries?.filter(
        (entry) => entry.id !== entryId.value,
    );
    selectTrigger();
}

function entryDetail(entry: WorkflowEntry) {
    if (!entry.enabled) return "已停用";
    if (entry.mode === "CRON") return calendarLabel(entry.calendar);
    return entry.mode === "WEBHOOK" ? "Webhook" : "手动触发";
}

function changeScheduled(event: Event) {
    if (!configuration.value) return;
    configuration.value.scheduled = (event.target as HTMLInputElement).checked;
    if (
        configuration.value.scheduled &&
        !configuration.value.revision &&
        !configuration.value.calendar &&
        !configuration.value.intervalMinutes
    ) {
        configuration.value.calendar = defaultCalendar();
    }
}

watch(selectedId, (id) => {
    approvalNote.value = "";
    if (id) triggerSelected.value = false;
});

function selectNode(id: string) {
    selectLink(null);
    if (selectedId.value !== id) propertyTab.value = "details";
    selectedId.value = id;
}

async function cancelSelectedRun() {
    const run = selectedRun.value;
    const project = projectId.value;
    if (!run || !project) return;
    if (
        !(await confirmAdmin({
            title: "取消本次运行",
            message:
                "本次运行及其未完成的子流程和构建任务将停止，已经生成的产物和日志会保留。" +
                (run.steps.some((step) => step.kind === "DEVICE_ACCEPTANCE")
                    ? "已经发出的设备安装或升级无法撤销，请核对设备状态。"
                    : ""),
            confirmLabel: "确认取消",
        }))
    )
        return;
    if (runId.value !== run.id || projectId.value !== project) return;
    await operation(async () => {
        await cancelWorkflowRun(project, run.id);
        historyChanged.value++;
        await refreshRun(project);
    });
}

async function deleteFinishedRun(run: WorkflowRunSummary) {
    if (
        !(await confirmAdmin({
            title: "删除运行记录",
            message: `永久删除 ${formatDateTime(run.createdAt)} 这次运行及其子流程记录？生成的安装包可在安装包列表单独删除。`,
            confirmLabel: "删除记录",
        }))
    )
        return;
    return operation(async () => {
        await deleteWorkflowRun(projectId.value, run.id);
        historyChanged.value++;
        if (runId.value === run.id) backToEditor();
        await refreshRun(projectId.value);
        notice.value = "运行记录已删除。";
    });
}

const pythonDefaults = computed(() => {
    const architectures: string[] = [];
    const locks: string[] = [];
    for (const step of configuration.value?.steps ?? []) {
        if (step.targetArchitecture)
            architectures.push(step.targetArchitecture);
        architectures.push(...matrixArchitectures(step));
        if (
            !["BUILD_APPLICATION", "BUILD_SPK", "PACKAGE_SPK"].includes(
                step.kind,
            )
        )
            continue;
        const revision = approvedRevisions.value.find(
            (item) => item.id === step.value,
        );
        if (!revision) continue;
        const architecture = revisionArchitecture(revision);
        if (architecture !== "未声明架构") architectures.push(architecture);
        for (const stage of revision.stages) {
            if (stage.toolchainLock) locks.push(stage.toolchainLock);
        }
    }
    return pythonResourceDefaults(architectures, locks);
});

function newNode(
    kind: WorkflowKind,
    after: WorkflowStep[],
    matrix = false,
): WorkflowStep {
    const profiles = defaultTarget.value?.profiles;
    const profile =
        kind === "VERIFY_SPK" && !matrix && profiles?.length === 1
            ? profiles[0]
            : undefined;
    const defaults: Record<string, string> =
        kind === "PREPARE_UV"
            ? pythonDefaults.value
            : kind === "PREPARE_NPM"
              ? { path: "package-lock.json" }
              : {};
    return {
        id: crypto.randomUUID(),
        kind,
        name: null,
        after: after.map((step) => step.id),
        value: profile?.firmware ?? defaultValue(kind),
        targetArchitecture: profile?.arch,
        values: sourceFileKinds.has(kind)
            ? {
                  inputs: Object.entries(defaults).map(([name, literal]) => ({
                      name,
                      literal,
                      type: "STRING",
                  })),
                  outputs: [],
              }
            : undefined,
        versionFromTag: ["BUILD_SPK", "PACKAGE_SPK"].includes(kind)
            ? taggedSource.value
            : null,
        settings: profile
            ? { checks: { targetModel: profile.model } }
            : kind === "PACKAGE_SPK"
              ? { changelogMode: defaultChangelogMode }
              : undefined,
        script:
            kind === "SCRIPT"
                ? { image: "", workDirectory: ".", command: "" }
                : null,
    };
}

function preservePositions() {
    const positions = graph.value?.snapshot();
    if (!positions || !configuration.value) return;
    for (const step of configuration.value.steps) {
        step.position ??= positions[step.id];
    }
}

function addNode(key: string, position?: WorkflowPosition) {
    if (
        busy.value ||
        !configuration.value ||
        configuration.value.steps.length >= 24
    )
        return;
    const template = nodeTemplates.value.find(
        (item) => "custom:" + item.id === key,
    );
    const kind = template
        ? "SCRIPT"
        : addable.value.find((item) => item === key);
    if (!kind) return;
    const step = newNode(kind, []);
    if (template) {
        step.name = template.name;
        step.script = { ...template.script };
        Object.assign(step, templatePorts(template.contract));
    }
    preservePositions();
    step.position = position ?? graph.value?.suggestedPosition();
    configuration.value.steps.push(step);
    selectedId.value = step.id;
    if (!position) void nextTick(() => graph.value?.reveal(step.id));
}

function addApprovalNotification(approval: WorkflowStep) {
    const steps = configuration.value?.steps ?? [];
    const existing = steps.find(
        (step) =>
            step.kind === "NOTIFY" &&
            step.conditions?.[approval.id] === "WAITING_APPROVAL",
    );
    if (existing) {
        selectNode(existing.id);
        void nextTick(() => graph.value?.reveal(existing.id));
        return;
    }
    if (steps.length >= 24) {
        error.value = "流水线最多包含 24 个节点。";
        return;
    }
    preservePositions();
    const notification = newNode("NOTIFY", [approval]);
    notification.name = "待审批通知";
    notification.conditions = { [approval.id]: "WAITING_APPROVAL" };
    notification.position = graph.value?.suggestedPosition();
    steps.push(notification);
    selectNode(notification.id);
    void nextTick(() => graph.value?.reveal(notification.id));
    notice.value = "请选择通知渠道和接收人，再保存流水线。";
}

const followingApproval = computed(() =>
    simpleApproval(
        configuration.value?.steps ?? [],
        selectedLoop.value ?? selectedStep.value,
    ),
);
function insertAcceptance() {
    const steps = configuration.value?.steps;
    const verified = selectedLoop.value ?? selectedStep.value;
    const approval = followingApproval.value;
    if (!steps || !verified || !approval || busy.value || selectedRun.value)
        return;
    const matrix = isSpkMatrix(verified);
    if (matrix) {
        const issue = matrixError(verified, steps);
        if (issue) {
            error.value = issue;
            return;
        }
    }
    const architectures = matrix ? matrixArchitectures(verified) : [null];
    const gates = architectures.map((architecture) => {
        const acceptance = newNode("DEVICE_ACCEPTANCE", [verified]);
        acceptance.input = verified.id;
        if (architecture) {
            acceptance.name = "实机验收 · " + architecture;
            acceptance.targetArchitecture = architecture;
        }
        return acceptance;
    });
    if (steps.some((step) => step.position)) {
        preservePositions();
        const position = graph.value?.suggestedPosition();
        if (position)
            gates.forEach((gate, index) => {
                gate.position = { x: position.x, y: position.y + 130 * index };
            });
    }
    if (matrix) {
        // 逐个等待验收，审批输入仍引用矩阵整组制品。
        approval.after = [verified.id, ...gates.map((node) => node.id)];
        approval.input = verified.id;
    } else {
        approval.after = [gates[0].id];
        if (approval.input === verified.id) approval.input = gates[0].id;
    }
    steps.splice(steps.indexOf(approval), 0, ...gates);
    selectNode(gates[0].id);
    notice.value = matrix
        ? "已按架构插入 " +
          gates.length +
          " 个验收节点，请分别选择测试设备与验收方式。整组通过后才能审批。"
        : "已在审批前插入实机验收，请选择测试设备和验收方式后保存。";
    void nextTick(() => graph.value?.reveal(gates[0].id));
}

function dropNode(key: string, clientX: number, clientY: number) {
    const position = graph.value?.dropPosition(clientX, clientY);
    if (position) addNode(key, position);
}

function moveNode(id: string, position: WorkflowPosition) {
    const step = configuration.value?.steps.find((item) => item.id === id);
    if (step) step.position = position;
}

function moveLink(link: Link, position: WorkflowPosition) {
    const step = configuration.value?.steps.find((item) => item.id === link.to);
    if (!step?.after.includes(link.from)) return;
    step.routing = {
        ...step.routing,
        waypoints: { ...step.routing?.waypoints, [link.from]: position },
    };
}

function resetLayout() {
    for (const step of configuration.value?.steps ?? []) {
        step.position = null;
        if (step.routing) delete step.routing.waypoints;
    }
    void nextTick(() => graph.value?.fitView());
}

function clearInvalidInputs(steps: WorkflowStep[]) {
    for (const step of steps) {
        if (
            step.input &&
            (!dependsOn(step, step.input, steps) ||
                (step.kind === "DEVICE_ACCEPTANCE" &&
                    !step.after.includes(step.input)))
        ) {
            step.input = null;
            if (step.kind === "DEVICE_ACCEPTANCE")
                step.targetArchitecture = null;
        }
    }
}

function connectNodes(
    from: string,
    to: string,
    branch?: WorkflowBranch,
    inspect = false,
) {
    const steps = configuration.value?.steps ?? [];
    const source = steps.find((step) => step.id === from);
    const target = steps.find((step) => step.id === to);
    if (!source || !target) return;
    if (target.after.includes(from)) {
        if (inspect) selectLink({ from, to });
        return;
    }
    notice.value = "";
    if (detectsGit(target) || from === to || dependsOn(source, to, steps)) {
        error.value = detectsGit(target)
            ? "项目 Git 来源是起点，请从它的输出端连接后续节点。"
            : "这条连线会形成循环依赖。";
        return;
    }
    error.value = "";
    preservePositions();
    target.after.push(from);
    if (
        target.kind === "DEVICE_ACCEPTANCE" &&
        (source.kind === "VERIFY_SPK" || isSpkMatrix(source)) &&
        !target.input
    ) {
        target.input = from;
        target.targetArchitecture = null;
    }
    if (target.kind === "PACKAGE_SPK" && !target.values?.inputs.length) {
        bindApplicationArchive(source, target);
    }
    for (const entry of configuration.value?.entries ?? []) {
        entry.roots = entry.roots.filter((id) => id !== to);
    }
    if (
        source.kind === "IF" ||
        source.kind === "GATE" ||
        source.kind === "APPROVAL"
    ) {
        target.conditions ??= {};
        target.conditions[from] = branch ?? "TRUE";
    }
    if (inspect) selectLink({ from, to });
}

function connectFromCanvas(from: string, to: string, branch?: WorkflowBranch) {
    const steps = configuration.value?.steps ?? [];
    const exit = steps.find((item) => item.id === from);
    const entry = steps.find((item) => item.id === to);
    if (entry && exit && (from === to || dependsOn(exit, to, steps))) {
        if (inlineLoop(entry) && from === to) {
            selectLink({ from, to });
            return;
        }
        try {
            const scope = makeLoopDraft(
                steps,
                entry,
                exit,
                (kind) =>
                    (genericKinds.has(kind) && !callKinds.has(kind)) ||
                    ["BUILD_APPLICATION", "PACKAGE_SPK", "VERIFY_SPK"].includes(
                        kind,
                    ),
                hasInputBinding,
            );
            selectNode("");
            triggerSelected.value = false;
            loopDraft.value = { entry, exit, body: scope.body, ids: scope.ids };
            error.value = "";
        } catch (failure) {
            error.value =
                failure instanceof Error
                    ? failure.message
                    : "无法设置循环范围。";
        }
        return;
    }
    connectNodes(from, to, branch, true);
}

function selectLink(link: Link | null) {
    loopDraft.value = undefined;
    loopPreviewOpen.value = false;
    selectedLink.value = link;
    if (link) {
        if (selectedRun.value) autoFollow.value = false;
        selectedId.value = "";
        triggerSelected.value = false;
    }
}

function nodeTitle(step: WorkflowStep) {
    return step.name || nodeTypes[step.kind].name;
}

function editVerification(key: "packageId" | "sha256", event: Event) {
    if (!selectedStep.value) return;
    const value = (event.target as HTMLInputElement).value.trim();
    selectedStep.value.settings = {
        ...selectedStep.value.settings,
        checks: {
            ...selectedStep.value.settings?.checks,
            [key]: value || null,
        },
    };
}

function changeResourceMode(mode: string) {
    const current = selectedStep.value;
    if (!current || current.kind !== "RESOURCE" || current.value === mode)
        return;
    const previous = outputsFor(current);
    current.value = mode;
    current.values = null;
    current.settings = null;
    const next = outputsFor(current);
    for (const port of previous) {
        if (
            !next.some(
                (item) => item.name === port.name && item.type === port.type,
            )
        ) {
            changeNamedOutput(port.name);
        }
    }
}

function changeNamedOutput(from: string, to?: string) {
    const source = selectedStep.value;
    if (!source || !configuration.value) return;
    for (const downstream of configuration.value.steps) {
        const uses = (binding?: { stepId: string; output: string } | null) =>
            binding?.stepId === source.id && binding.output === from;
        if (downstream.values) {
            downstream.values.inputs = downstream.values.inputs.filter(
                (input) => {
                    if (!uses(input.binding)) return true;
                    if (!to) return false;
                    input.binding!.output = to;
                    return true;
                },
            );
        }
        const predicate = downstream.routing?.predicates?.[source.id];
        if (predicate && uses(predicate.source)) {
            if (to) predicate.source.output = to;
            else delete downstream.routing?.predicates?.[source.id];
        }
        if (downstream.decision && uses(downstream.decision.source)) {
            if (to) downstream.decision.source.output = to;
            else downstream.decision = null;
        }
        if (downstream.call && uses(downstream.call.input)) {
            if (to) downstream.call.input!.output = to;
            else downstream.call.input = null;
        }
        if (downstream.action && uses(downstream.action.input)) {
            if (to) downstream.action.input!.output = to;
            else downstream.action.input = null;
        }
    }
}

function workflowPorts(steps: WorkflowStep[]) {
    return steps.flatMap((step) =>
        outputsFor(step).map((port) => ({
            ...port,
            stepId: step.id,
            label: nodeTitle(step) + " · " + port.name,
        })),
    );
}

function applyLoop(mode: LoopMode, call: WorkflowCall, matrix = false) {
    const current = configuration.value;
    if (!current || selectedRun.value) return;
    const scope = loopDraft.value;
    if (scope) {
        preservePositions();
        current.steps = groupLoop(
            current.steps,
            scope.entry,
            scope.exit,
            mode,
            call,
            scope.ids,
            matrix,
        );
        selectLink({ from: scope.entry.id, to: scope.entry.id });
        notice.value = "已创建循环，请保存流水线。";
    } else if (selectedLoop.value) {
        if (matrix || isSpkMatrix(selectedLoop.value))
            selectedLoop.value.value = matrix ? "SPK_MATRIX" : "";
        selectedLoop.value.kind = mode === "LIST" ? "FOR_EACH" : "REPEAT";
        selectedLoop.value.call = call;
        notice.value = "已更新循环，请保存流水线。";
    }
}

function cancelLoop() {
    if (loopDraft.value) {
        selectNode(loopDraft.value.exit.id);
        return;
    }
    const current = configuration.value;
    const loop = selectedLoop.value;
    if (!current || !loop || selectedRun.value) return;
    if (
        current.steps.some(
            (step) =>
                step.id !== loop.id &&
                (hasInputBinding(step, loop.id) ||
                    step.routing?.predicates?.[loop.id]),
        )
    ) {
        error.value = "请先解除下游对循环输出的绑定和判定，再取消循环。";
        return;
    }
    current.steps = ungroupLoop(current.steps, loop);
    selectNode(loop.id);
}

function bindApplicationArchive(source: WorkflowStep, target: WorkflowStep) {
    const archive = outputsFor(source).find((port) => port.type === "ARCHIVE");
    if (!archive) return;
    target.values = {
        inputs: [
            {
                name: "application",
                type: "ARCHIVE",
                binding: {
                    stepId: source.id,
                    output: archive.name,
                },
            },
        ],
        outputs: [],
    };
}

function splitBuildNode() {
    const steps = configuration.value?.steps;
    const build = selectedStep.value;
    const revision = approvedRevisions.value.find(
        (item) => item.id === build?.value,
    );
    if (
        !steps ||
        !build ||
        build.kind !== "BUILD_SPK" ||
        !revision ||
        revision.schemaVersion < 4
    )
        return;
    if (
        steps.length >= 24 ||
        steps.some(
            (step) =>
                step.after.includes(build.id) &&
                (step.conditions?.[build.id] ?? "SUCCEEDED") !== "SUCCEEDED",
        )
    ) {
        error.value = "请先为新节点腾出位置并检查依赖旧节点失败结果的分支。";
        return;
    }
    const pack = newNode("PACKAGE_SPK", [build]);
    pack.value = build.value;
    pack.versionFromTag = build.versionFromTag;
    if (build.settings?.incrementRevision) {
        pack.settings = { ...pack.settings, incrementRevision: true };
        delete build.settings.incrementRevision;
    }
    build.kind = "BUILD_APPLICATION";
    build.versionFromTag = null;
    bindApplicationArchive(build, pack);
    const downstream = steps.filter((step) => dependsOn(step, build.id, steps));
    for (const step of downstream) {
        step.after = step.after.map((id) => (id === build.id ? pack.id : id));
        if (step.input === build.id) step.input = pack.id;
        const bindings = [
            ...(step.values?.inputs.map((input) => input.binding) ?? []),
            step.decision?.source,
            step.call?.input,
            step.action?.input,
        ];
        for (const binding of bindings) {
            if (binding?.stepId === build.id) binding.stepId = pack.id;
        }
    }
    steps.splice(steps.indexOf(build) + 1, 0, pack);
    selectNode(pack.id);
    notice.value =
        "已拆分为「构建与测试」和「生成 SPK」。请核对连线后保存流水线。";
}

function disconnectNodes(from: string, to: string) {
    const steps = configuration.value?.steps ?? [];
    const target = steps.find((step) => step.id === to);
    if (!target) return;
    preservePositions();
    target.after = target.after.filter((id) => id !== from);
    removeLinkRules(target, from);
    removeInputBindings(target, from);
    if (selectedLink.value?.from === from && selectedLink.value.to === to)
        selectNode(to);
    clearInvalidInputs(steps);
}

function reconnectLink(from: string, to: string) {
    const previous = activeLink.value;
    const steps = configuration.value?.steps ?? [];
    const source = steps.find((step) => step.id === from);
    const target = steps.find((step) => step.id === to);
    if (!previous || !source || !target || selectedRun.value || busy.value)
        return;
    if (target.after.includes(from)) {
        error.value = "这两个节点之间已有连线。";
        return;
    }
    const withoutPrevious = steps.map((step) =>
        step.id === previous.to.id
            ? {
                  ...step,
                  after: step.after.filter((id) => id !== previous.from.id),
              }
            : step,
    );
    const nextSource = withoutPrevious[steps.indexOf(source)];
    if (
        detectsGit(target) ||
        from === to ||
        dependsOn(nextSource, to, withoutPrevious)
    ) {
        error.value = detectsGit(target)
            ? "Git 来源节点只能作为起点。"
            : "改接后会形成循环。请在画布上连接回线来配置循环。";
        return;
    }
    const previousRule = previous.to.conditions?.[previous.from.id];
    disconnectNodes(previous.from.id, previous.to.id);
    connectNodes(
        from,
        to,
        previous.from.id === from && previousRule === "FALSE"
            ? "FALSE"
            : undefined,
        true,
    );
    if (
        previous.from.id === from &&
        previousRule === "WAITING_APPROVAL" &&
        target.kind === "NOTIFY"
    ) {
        target.conditions ??= {};
        target.conditions[from] = previousRule;
    }
    notice.value = "已改接连线。请核对流转规则和输入绑定，再保存流水线。";
}

function applyLinkRule(
    outcome: WorkflowOutcome | "PREDICATE",
    predicate: WorkflowDecision | null,
    join: "ALL" | "ANY" | null,
) {
    const link = activeLink.value;
    if (!link) return;
    const { from, to } = link;
    to.conditions ??= {};
    if (outcome === "SUCCEEDED" || outcome === "PREDICATE")
        delete to.conditions[from.id];
    else to.conditions[from.id] = outcome;
    const predicates = { ...to.routing?.predicates };
    if (predicate) predicates[from.id] = predicate;
    else delete predicates[from.id];
    to.routing =
        Object.keys(predicates).length || join || to.routing?.waypoints
            ? { ...to.routing, predicates, join }
            : null;
    notice.value = "连线属性已应用到画布，请保存流水线。";
}

function removeLinkRules(step: WorkflowStep, from: string) {
    delete step.conditions?.[from];
    if (!step.routing) return;
    delete step.routing.predicates?.[from];
    delete step.routing.waypoints?.[from];
    if (step.after.length < 2) step.routing.join = null;
    if (
        !step.routing.join &&
        !Object.keys(step.routing.predicates ?? {}).length &&
        !Object.keys(step.routing.waypoints ?? {}).length
    ) {
        step.routing = null;
    }
}

function linkData(source: WorkflowStep, target: WorkflowStep) {
    return [
        ...(target.values?.inputs ?? [])
            .filter(({ binding }) => binding?.stepId === source.id)
            .map(({ name }) => name),
        ...(target.files?.inputs ?? [])
            .filter(({ stepId }) => stepId === source.id)
            .map(({ name }) => name),
        ...[target.decision?.source, target.call?.input, target.action?.input]
            .filter((binding) => binding?.stepId === source.id)
            .map((binding) => binding!.output),
        ...(target.input === source.id ? ["套件产物"] : []),
    ];
}

function supportsAnyJoin(target: WorkflowStep) {
    return (
        genericKinds.has(target.kind) &&
        !target.after.some((id) => hasInputBinding(target, id))
    );
}

function removeInputBindings(step: WorkflowStep, predecessor: string) {
    if (step.decision?.source.stepId === predecessor) step.decision = null;
    if (step.call?.input?.stepId === predecessor) step.call.input = null;
    if (step.action?.input?.stepId === predecessor) step.action.input = null;
    if (step.files) {
        step.files.inputs = step.files.inputs.map((input) =>
            input.stepId === predecessor ? { ...input, stepId: "" } : input,
        );
    }
    if (step.values) {
        step.values.inputs =
            step.kind === "SCRIPT"
                ? step.values.inputs.map((input) =>
                      input.binding?.stepId === predecessor
                          ? { name: input.name, type: input.type }
                          : input,
                  )
                : step.values.inputs.filter(
                      (input) => input.binding?.stepId !== predecessor,
                  );
        if (!step.values.inputs.length && !step.values.outputs.length)
            step.values = null;
    }
}

function hasInputBinding(step: WorkflowStep, predecessor: string): boolean {
    return Boolean(
        (step.kind === "DEVICE_ACCEPTANCE" && step.input === predecessor) ||
        step.decision?.source.stepId === predecessor ||
        step.call?.input?.stepId === predecessor ||
        step.action?.input?.stepId === predecessor ||
        step.files?.inputs.some((input) => input.stepId === predecessor) ||
        step.values?.inputs.some(
            (input) => input.binding?.stepId === predecessor,
        ),
    );
}

function removeNode(id: string) {
    if (!configuration.value) return;
    preservePositions();
    const steps = configuration.value.steps.filter((step) => step.id !== id);
    for (const step of steps) {
        step.after = step.after.filter((item) => item !== id);
        removeLinkRules(step, id);
        removeInputBindings(step, id);
    }
    clearInvalidInputs(steps);
    configuration.value.steps = steps;
    for (const entry of configuration.value.entries ?? []) {
        entry.roots = entry.roots.filter((root) => root !== id);
    }
    if (selectedId.value === id) selectedId.value = steps[0]?.id ?? "";
}

function duplicateNode(id: string) {
    const steps = configuration.value?.steps;
    const source = steps?.find((step) => step.id === id);
    if (!source || inlineLoop(source) || !steps || steps.length >= 24) return;
    const copy: WorkflowStep = JSON.parse(JSON.stringify(source));
    copy.id = crypto.randomUUID();
    copy.name =
        (source.name || nodeTypes[source.kind].name).slice(0, 75) + " 副本";
    preservePositions();
    copy.position = graph.value?.suggestedPosition();
    steps.push(copy);
    selectNode(copy.id);
    void nextTick(() => graph.value?.reveal(copy.id));
}

function openScriptEditor() {
    if (!selectedStep.value?.script) return;
    scriptDraft.value = { ...selectedStep.value.script };
    scriptDialog.value = true;
}

function applyScript() {
    if (!selectedStep.value || !scriptDraft.value) return;
    selectedStep.value.script = { ...scriptDraft.value };
    scriptDialog.value = false;
}

function templatePorts(contract?: WorkflowNodeContract | null) {
    if (!contract) return {};
    return {
        values: {
            inputs: contract.inputs.map((port) =>
                Object.hasOwn(contract.defaults, port.name)
                    ? { ...port, literal: contract.defaults[port.name] }
                    : { ...port },
            ),
            outputs: contract.outputs.map((port) => ({ ...port })),
        },
        files: {
            output: contract.fileOutput,
            inputs: contract.fileInputs.map((name) => ({ name, stepId: "" })),
        },
    };
}

function portableContract(
    values?: ScriptValuePorts | null,
    files?: ScriptFilePorts | null,
): WorkflowNodeContract {
    return {
        inputs: (values?.inputs ?? []).map(({ name, type }) => ({
            name,
            type,
        })),
        outputs: values?.outputs ?? [],
        defaults: Object.fromEntries(
            (values?.inputs ?? []).flatMap(({ name, binding, literal }) =>
                !binding && literal !== undefined ? [[name, literal]] : [],
            ),
        ),
        fileInputs: (files?.inputs ?? []).map(({ name }) => name),
        fileOutput: files?.output ?? false,
    };
}

function openNodeDialog(key?: string) {
    const template = nodeTemplates.value.find(
        (item) => "custom:" + item.id === key,
    );
    const rule = template?.contract?.onboarding;
    templatePortsDialog.value = false;
    templateDraft.value = template
        ? {
              id: template.id,
              name: template.name,
              script: { ...template.script },
              ...templatePorts(template.contract),
              onboarding: rule
                  ? { ...rule, matchFiles: [...rule.matchFiles] }
                  : rule,
          }
        : {
              id: null,
              name: "",
              script: { image: "", workDirectory: ".", command: "" },
          };
    libraryError.value = "";
    nodeDialog.value = true;
}

function saveScriptToLibrary() {
    const step = selectedStep.value;
    if (!step?.script) return;
    openNodeDialog();
    templateDraft.value = {
        id: null,
        name: step.name ?? "",
        script: { ...step.script },
        ...templatePorts(portableContract(step.values, step.files)),
    };
}

async function changeNodeLibrary(remove: boolean) {
    const template = templateDraft.value;
    if (libraryBusy.value || !template) return;
    libraryBusy.value = true;
    libraryError.value = "";
    try {
        if (remove && template.id) {
            await deleteWorkflowNodeTemplate(template.id);
            nodeTemplates.value = nodeTemplates.value.filter(
                (item) => item.id !== template.id,
            );
        } else {
            const rule = template.onboarding;
            if (rule && templateHasPorts.value)
                throw new Error("接入规则不能使用值端口或文件交接。");
            if (
                rule &&
                new Set(rule.matchFiles).size !== rule.matchFiles.length
            )
                throw new Error("匹配文件不能重复，请移除重复的路径。");
            const saved = await saveWorkflowNodeTemplate({
                id: template.id,
                name: template.name,
                script: template.script,
                contract: {
                    ...portableContract(template.values, template.files),
                    onboarding: rule,
                },
            });
            if (saved) {
                nodeTemplates.value = [
                    ...nodeTemplates.value.filter(
                        (item) => item.id !== saved.id,
                    ),
                    saved,
                ].sort((left, right) =>
                    left.name.localeCompare(right.name, "zh-CN"),
                );
            }
        }
        nodeDialog.value = false;
    } catch (failure) {
        libraryError.value =
            failure instanceof Error ? failure.message : "无法保存节点库。";
    } finally {
        libraryBusy.value = false;
    }
}

function completeWorkflow() {
    const current = configuration.value;
    if (!completionLabel.value || !current?.revision || dirty.value) return;
    const id = projectId.value;
    const revision = current.revision;
    return operation(async () => {
        const draft = await readWorkflowTemplate(id);
        if (projectId.value !== id || configuration.value !== current) return;
        if (dirty.value)
            throw new Error("加载期间有未保存的更改，已保留当前画布。");
        if (!draft || draft.monitorOnly || draft.steps.length < 2)
            throw new Error("未取得完整流程草稿，请重新打开项目。");
        if (draft.revision !== revision)
            throw new Error("流水线修订已变化，请重新打开项目后再补全。");

        // 保留已保存的单节点快照，手动保存前仍按原流程调度。
        draft.tagOnly ??= current.tagOnly ?? !independent.value;
        configuration.value = draft;
        const build = draft.steps.find(
            (step) => step.kind === "BUILD_APPLICATION",
        );
        triggerSelected.value = false;
        propertyTab.value = "details";
        selectNode(build?.id ?? draft.steps[0].id);
        notice.value =
            "已加载草稿，保留原定时设置和版本筛选。" +
            (build
                ? "请配置构建和组包配方，检查人工审批后手动保存。"
                : "请核对附件规则、套件校验和人工审批后手动保存。");
    });
}

function applyTemplate() {
    if (!configuration.value || !templateKind.value) return;
    if (templateKind.value === "empty") {
        configuration.value.steps = [];
        selectedId.value = "";
        return;
    }
    const key = templateKind.value;
    if (key === "local-application" && independent.value) {
        const source = {
            ...newNode("RESOURCE", []),
            value: "LOCAL_APPLICATION",
        };
        const pack = newNode("PACKAGE_SPK", [source]);
        bindApplicationArchive(source, pack);
        configuration.value.steps = [
            source,
            pack,
            newNode("VERIFY_SPK", [pack]),
        ];
        selectNode(pack.id);
        return;
    }
    if (
        key === "uploaded" ||
        key === "direct" ||
        key === "catalog" ||
        key === "website" ||
        key === "release"
    ) {
        const source = newNode("RESOURCE", []);
        source.value =
            key === "release"
                ? selectedProject.value?.source === "RELEASE"
                    ? "PROJECT_RELEASE"
                    : "RELEASE"
                : artifactTemplates[key];
        if (
            source.value === "PROJECT_RELEASE" &&
            selectedProject.value?.releaseAssetSuffix
        ) {
            source.values = {
                inputs: [
                    {
                        name: "suffix",
                        type: "STRING",
                        literal: selectedProject.value.releaseAssetSuffix,
                    },
                ],
                outputs: [],
            };
        }
        const verify = newNode("VERIFY_SPK", [source]);
        const approval = newNode("APPROVAL", [verify]);
        configuration.value.steps = [
            source,
            verify,
            approval,
            newNode("PUBLISH", [approval]),
        ];
        selectNode(source.id);
        return;
    }
    const detect = independent.value
        ? null
        : { ...newNode("RESOURCE", []), value: "GIT" };
    const build = newNode("BUILD_APPLICATION", []);
    const pack = newNode("PACKAGE_SPK", [build]);
    bindApplicationArchive(build, pack);
    const verify = newNode(
        "VERIFY_SPK",
        [pack],
        templateKind.value === "matrix",
    );
    const steps =
        templateKind.value === "matrix"
            ? (() => {
                  const loop = newNode("FOR_EACH", detect ? [detect] : []);
                  loop.name = "按架构构建与校验";
                  loop.value = "SPK_MATRIX";
                  loop.call = {
                      projectId: null,
                      argument: [],
                      concurrency: 2,
                      steps: [build, pack, verify],
                  };
                  return [loop];
              })()
            : [build, pack, verify];
    if (detect && templateKind.value !== "matrix") build.after.push(detect.id);
    const approval = newNode("APPROVAL", [steps[steps.length - 1]]);
    configuration.value.steps = [
        ...(detect ? [detect] : []),
        ...steps,
        approval,
        newNode("PUBLISH", [approval]),
    ];
    selectNode(steps[0].id);
}

function stepStatus(index: number) {
    if (
        !selectedRun.value &&
        verificationFlow.value &&
        visibleSteps.value[index]?.kind === "BUILD_SPK"
    )
        return "验证包 · 仅隔离运行";
    const node = selectedRun.value?.nodes.find(
        (item) => item.id === visibleSteps.value[index]?.id,
    );
    if (!node) return "";
    if (node.state === "PENDING") return "待执行";
    if (node.state === "STALE") return "待重新下载";
    if (
        visibleSteps.value[index]?.kind === "DEVICE_ACCEPTANCE" &&
        node.state === "WAITING"
    )
        return "等待设备验收";
    if (node.state === "SKIPPED") return "已跳过";
    if (
        ["GATE", "APPROVAL"].includes(visibleSteps.value[index]?.kind) &&
        node.state === "SUCCEEDED"
    ) {
        if (typeof node.outputs?.approved === "boolean")
            return node.outputs.approved ? "审批通过" : "审批拒绝";
    }
    return labels[node.state];
}

async function operation(action: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        await action();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法操作流水线。";
    } finally {
        busy.value = false;
    }
}

async function refreshRun(id: string) {
    const active = runId.value;
    if (!active) return;
    const refreshed = await readWorkflowRun(id, active);
    if (refreshed && projectId.value === id && runId.value === active) {
        childRun.value = refreshed;
        if (autoFollow.value && traceNodeId(refreshed) !== selectedId.value)
            selectNode(traceNodeId(refreshed));
        historyError.value = "";
    }
}

function openWorkspaceDialog(parent?: BuildProject) {
    workspaceParent.value = parent;
    workspaceName.value = "";
    workspaceError.value = "";
    workspaceDialog.value = true;
}

async function createWorkspace() {
    if (busy.value || !workspaceName.value) return;
    let id: string | undefined;
    workspaceError.value = "";
    await operation(async () => {
        try {
            const saved = await createIndependentWorkflow(
                workspaceName.value,
                workspaceParent.value?.id,
            );
            if (saved) {
                workspaceDialog.value = false;
                id = saved.id;
            }
        } catch (failure) {
            workspaceError.value =
                failure instanceof Error
                    ? failure.message
                    : "无法新建独立流水线。";
        }
    });
    if (id) await openProject(id);
}

function openProject(id: string) {
    return operation(() => loadEditor(id));
}

async function loadEditor(id: string) {
    editingDraftId.value = "";
    selectLink(null);
    recipeOpen.value = false;
    packageInspector.value = false;
    recipeNodeId.value = "";
    manualOpen.value = false;
    projectId.value = id;
    runId.value = "";
    historyError.value = "";
    configuration.value = undefined;
    stored.value = "";
    selectedId.value = "";
    triggerSelected.value = true;
    childRun.value = undefined;
    entryId.value =
        props.initialProjectId === id ? (props.initialEntryId ?? "") : "";
    templateKind.value = "";
    const [value, revisions, editorProjects] = await Promise.all([
        readWorkflow(id),
        listProjectRecipes(id),
        listBuildProjects(),
    ]);
    projects.value = editorProjects ?? [];
    verificationRecipes.value = new Set(
        (revisions ?? [])
            .filter((item) => item.template === "auto-verify")
            .map((item) => item.id),
    );
    approvedRevisions.value = (revisions ?? [])
        .filter((item) => item.template !== "auto-verify")
        .filter((item) => item.approvedBy);
    if (value) useConfiguration(value);
}

function openVerificationDialog() {
    error.value = "";
    verificationRepository.value = "";
    verificationDialog.value = true;
}

function createVerification() {
    const id = projectId.value;
    const repository = verificationRepository.value.replace(/\/$/, "");
    if (
        id
            ? !canCreateVerification.value || dirty.value
            : !verificationDialog.value || !publicGitHubRepository(repository)
    )
        return;
    return operation(async () => {
        const result = id
            ? { projectId: id, run: await startAutoVerification(id) }
            : await createProjectVerification(repository);
        if (!result?.projectId || !result.run)
            throw new Error("未收到运行记录，请刷新项目列表确认。");
        verificationDialog.value = false;
        notice.value = "自动验证已启动，可在执行记录中查看进度。";
        historyChanged.value++;
        await loadEditor(result.projectId);
        showRun(result.run);
    });
}

function openListHistory(project: BuildProject) {
    historyProject.value = project;
    listHistoryOpen.value = true;
}

async function trackListRun(run: WorkflowRunSummary) {
    const project = historyProject.value;
    if (!project) return;
    listHistoryOpen.value = false;
    if (projectId.value !== project.id) await openProject(project.id);
    if (configuration.value) await openRelatedRun(run.id);
}

async function removeConfiguration(project: BuildProject) {
    if (
        !(await confirmAdmin({
            title: "删除流水线",
            message: `删除「${project.name}」的当前编排并关闭调度和 Webhook？项目、执行记录和安装包将保留。`,
            confirmLabel: "删除流水线",
        }))
    )
        return;
    return operation(async () => {
        await deleteWorkflowConfiguration(project.id);
        notice.value = "流水线编排已清除。";
    });
}

async function removeWorkspace(project: BuildProject) {
    if (
        !(await confirmAdmin({
            title: "删除独立流水线",
            message: `删除「${project.name}」的流程、调度、运行记录、构建记录、配方和脚本？已生成的安装包可在安装包列表单独删除。`,
            confirmLabel: "删除流水线及历史",
        }))
    )
        return;
    return operation(async () => {
        await deleteBuildProject(project.id, true);
        await loadProjectPage();
    });
}

function backToProjects() {
    if (props.returnLabel) {
        emit("returnToHistory");
        return;
    }
    selectLink(null);
    recipeOpen.value = false;
    packageInspector.value = false;
    recipeNodeId.value = "";
    manualOpen.value = false;
    projectId.value = "";
    configuration.value = undefined;
    runId.value = "";
    error.value = "";
    notice.value = "";
    void loadProjectPage();
}

async function confirmAdaptation(id: string, draft: WorkflowConfiguration) {
    if (
        !draft.steps.some(
            (step) =>
                step.kind === "BUILD_APPLICATION" || step.kind === "BUILD_SPK",
        )
    )
        return true;
    const coverage = await previewAdaptation(id, draft);
    if (!coverage) throw new Error("未收到新提交适配范围，请重新预览。");
    const name = (key: string) =>
        draft.steps.find((step) => step.id === key)?.name || key;
    const labels = {
        FIXED: "保留原配方，工具与入口不随新提交自动改写",
        AUTO_VERIFY:
            "按当前提交重新识别入口、工具和依赖，组包后隔离验证，不发布",
        UNAVAILABLE: "缺少已审批修订，需重新绑定",
        MATRIX: "矩阵不自动改写容器入口",
        UNBOUND: "容器入口不自动改写，需绑定同一修订的应用归档和组包节点",
        TOOLCHAIN: "重读项目声明，按已授权范围重算工具和受支持的入口",
        CONTAINER: "重读容器声明，兼容时同步入口与组包",
    };
    const descriptions = coverage.map((item) => {
        const consumers = item.packages.map(name).join("、");
        return (
            name(item.stepId) +
            "（" +
            item.revision.slice(0, 10) +
            "）" +
            labels[item.strategy] +
            (consumers ? " → " + consumers : "") +
            "。"
        );
    });
    if (!descriptions.length) return true;
    return confirmAdmin({
        title: "新提交适配范围",
        message:
            descriptions.join(" ") +
            " 预览仅检查当前画布的构建节点。实际运行按入口和固定提交复核，保留已审批的原修订。",
        confirmLabel: "确认保存流水线",
    });
}

function saveConfiguration() {
    return operation(async () => {
        if (!configuration.value) return;
        if (
            editingDraftId.value &&
            !(await confirmAdmin({
                title: "应用导入草稿",
                message:
                    "这将以当前画布创建新的项目修订，替换已保存的流水线和触发设置。请确认已核对脚本、来源、审批与调度。",
                confirmLabel: "保存新修订",
            }))
        )
            return;
        // 停用时不提交已隐藏的时间草稿。服务端收到 null 会保留上次保存的计划。
        const calendar = configuration.value.scheduled
            ? configuration.value.calendar
            : null;
        const scheduleError = calendarError(calendar);
        if (scheduleError) {
            selectTrigger();
            throw new Error(scheduleError);
        }
        const invalid = configuration.value.steps.find(
            (step) =>
                step.kind === "IF" &&
                (!step.decision || step.decision.expected === null),
        );
        if (invalid) {
            selectedId.value = invalid.id;
            throw new Error("请为条件判断选择输出并填写比较值。");
        }
        for (const step of configuration.value.steps) {
            if (
                step.kind === "VERIFY_SPK" &&
                !step.targetArchitecture?.trim() &&
                !legacyVerificationIds.value.has(step.id)
            ) {
                selectNode(step.id);
                propertyTab.value = "details";
                throw new Error(
                    "请为「" +
                        nodeTitle(step) +
                        "」选择校验目标，指定群晖机型或通用架构。",
                );
            }
            if (hasSourceArchive(step) && requiresGitCheckout(step)) {
                selectNode(step.id);
                propertyTab.value = "details";
                throw new Error(
                    "「" +
                        nodeTitle(step) +
                        "」使用 BuildKit，请先解除源码归档绑定。",
                );
            }
            const matrixIssue = matrixError(step, configuration.value.steps);
            if (matrixIssue) {
                selectNode(step.id);
                throw new Error("「" + nodeTitle(step) + "」" + matrixIssue);
            }
            if (step.kind === "DEVICE_ACCEPTANCE") {
                const issue = acceptanceError(step, configuration.value.steps);
                if (issue) {
                    selectNode(step.id);
                    propertyTab.value = "details";
                    throw new Error(
                        "「" +
                            (step.name || nodeTypes.DEVICE_ACCEPTANCE.name) +
                            "」" +
                            issue,
                    );
                }
            }
            if (step.kind === "SCRIPT") {
                const unboundValue = step.values?.inputs.find(
                    (port) => !port.binding && port.literal === undefined,
                );
                const unboundFile = step.files?.inputs.find(
                    (port) => !port.stepId,
                );
                const missing = unboundValue || unboundFile;
                if (missing) {
                    selectNode(step.id);
                    throw new Error(
                        "请先配置「" +
                            (step.name || nodeTypes.SCRIPT.name) +
                            "」的输入端口 " +
                            missing.name +
                            "。",
                    );
                }
            }
            const missing = inputsFor(step).find(
                (port) =>
                    !port.optional &&
                    !step.values?.inputs.some(
                        (input) =>
                            input.name === port.name &&
                            input.type === port.type &&
                            (input.binding ||
                                (port.type === "STRING" &&
                                    typeof input.literal === "string" &&
                                    input.literal.trim())),
                    ),
            );
            if (missing) {
                selectedId.value = step.id;
                throw new Error(
                    "请先配置「" +
                        (step.name || nodeTypes[step.kind].name) +
                        "」的输入端口 " +
                        missing.name +
                        "。",
                );
            }
        }
        for (const entry of configuration.value.entries ?? []) {
            const message =
                entry.mode === "CRON" ? calendarError(entry.calendar) : "";
            if (!entry.name.trim() || !entry.roots.length || message) {
                selectTrigger(entry.id);
                throw new Error(
                    message || "请为触发节点填写名称并选择起始节点。",
                );
            }
        }
        const id = projectId.value;
        const body = JSON.stringify({ ...configuration.value, calendar });
        const draft: WorkflowConfiguration = JSON.parse(body);
        if (!(await confirmAdaptation(id, draft))) return;
        if (
            projectId.value !== id ||
            !configuration.value ||
            JSON.stringify({
                ...configuration.value,
                calendar: configuration.value.scheduled
                    ? configuration.value.calendar
                    : null,
            }) !== body
        ) {
            throw new Error("预览后画布已变更，请重新保存流水线。");
        }
        const saved = await saveWorkflow(id, draft);
        if (saved) useConfiguration(saved);
        editingDraftId.value = "";
        notice.value = "流水线已保存。";
    });
}

function runNow() {
    if (
        configuration.value?.steps.some(
            (step) =>
                step.kind === "RESOURCE" && step.value === "LOCAL_APPLICATION",
        )
    ) {
        applicationFile.value = undefined;
        applicationVersion.value = "";
        applicationSha256.value = "";
        applicationRunOpen.value = true;
        return;
    }
    return operation(async () => {
        const run = await startWorkflow(
            projectId.value,
            triggerSelected.value ? entryId.value : undefined,
        );
        await refreshRun(projectId.value);
        if (run) {
            showRun(run);
            historyChanged.value++;
        }
    });
}

function selectApplicationFile(event: Event) {
    applicationFile.value = (event.target as HTMLInputElement).files?.[0];
}

function runWithApplication() {
    const file = applicationFile.value;
    if (!file) return;
    return operation(async () => {
        const run = await startWorkflowWithApplication(
            projectId.value,
            file,
            applicationVersion.value.trim(),
            applicationSha256.value.trim().toLowerCase(),
        );
        if (run) {
            applicationRunOpen.value = false;
            showRun(run);
            historyChanged.value++;
        }
        await refreshRun(projectId.value);
    });
}

function submitDecision(approved: boolean) {
    return operation(async () => {
        const note = approvalNote.value.trim();
        const decided = await decideWorkflowNode(
            projectId.value,
            runId.value,
            selectedId.value,
            approved,
            note,
        );
        if (decided && childRun.value?.id === decided.id)
            childRun.value = decided;
        await refreshRun(projectId.value);
        approvalNote.value = "";
    });
}

function retryRun() {
    if (selectedStep.value?.kind === "DEVICE_ACCEPTANCE") return;
    return operation(async () => {
        await retryWorkflow(projectId.value, runId.value, selectedId.value);
        await refreshRun(projectId.value);
    });
}

function openRelatedRun(id: string) {
    return operation(async () => {
        const run = await readWorkflowRun(projectId.value, id);
        if (run) {
            childRun.value = run;
            showRun(run);
        }
    });
}

function backToEditor() {
    selectLink(null);
    runId.value = "";
    selectedId.value = configuration.value?.steps[0]?.id ?? "";
}

function showRun(run: WorkflowRun) {
    selectLink(null);
    childRun.value = run;
    runId.value = run.id;
    tracingGraph.value = false;
    autoFollow.value = ["QUEUED", "RUNNING", "WAITING"].includes(run.state);
    selectNode(traceNodeId(run));
}

function openRecipe(view: "steps" | "package", id = selectedStep.value?.id) {
    if (!id) return;
    packageInspector.value = false;
    selectNode(id);
    recipeNodeId.value = id;
    recipeView.value = view;
    recipeOpen.value = true;
}

function openBuildSteps(id: string) {
    openRecipe("steps", id);
}

function openBuildPackage(id = selectedStep.value?.id) {
    if (!id) return;
    selectNode(id);
    recipeNodeId.value = id;
    recipeView.value = "package";
    recipeOpen.value = false;
    packageInspector.value = true;
    propertyTab.value = "details";
}

function updateRecipeView(view: "steps" | "package") {
    if (view === "package") openBuildPackage(recipeNodeId.value);
    else recipeView.value = view;
}

function closePackageInspector() {
    packageInspector.value = false;
}

function applySelectedTemplate() {
    applyTemplate();
    if (templatesMenu.value) templatesMenu.value.open = false;
}

function closeControls(event: MouseEvent) {
    if (event.target instanceof HTMLButtonElement && controlsMenu.value) {
        controlsMenu.value.open = false;
    }
}

function closeRecipe() {
    recipeOpen.value = false;
}

function openManualBuild() {
    manualOpen.value = true;
}

function closeManualBuild() {
    manualOpen.value = false;
}

function openManualBuildHistory(task: BuildTask) {
    closeManualBuild();
    emit("openBuild", task);
}

function useApprovedRecipe(revision: PipelineRevision) {
    const node = recipeNode.value;
    const steps = configuration.value?.steps ?? [];
    const target = steps.find((step) => step.id === node?.id);
    if (!target || !["BUILD_SPK", "BUILD_APPLICATION"].includes(target.kind))
        return;
    approvedRevisions.value = [
        revision,
        ...approvedRevisions.value.filter((item) => item.id !== revision.id),
    ];
    target.value = revision.id;
    selectNode(target.id);
    changeBuildRecipe();
    recipeOpen.value = false;
    notice.value = "构建修订已应用到节点，请保存流水线。";
    if (
        target.kind === "BUILD_APPLICATION" &&
        (revision.template === "compose" ||
            isNativeExport(
                revision.stages.find(
                    (stage) => stage.stepKey === revision.packageStep,
                ),
            )) &&
        revision.packageInfo
    ) {
        const packs = steps.filter(
            (step) =>
                step.kind === "PACKAGE_SPK" && step.after.includes(target.id),
        );
        const pack = packs[0];
        if (packs.length === 1 && pack.after.length === 1 && !pack.value) {
            pack.value = revision.id;
            notice.value = "已绑定构建和生成 SPK 两个节点，请保存流水线。";
        } else {
            notice.value =
                "构建修订已应用。请在生成 SPK 节点选择相同的修订，现有打包配置保持不变。";
        }
    }
}

function applyPackageProfile(revision: PipelineRevision) {
    if (selectedStep.value?.kind !== "PACKAGE_SPK") return;
    approvedRevisions.value = [
        revision,
        ...approvedRevisions.value.filter((item) => item.id !== revision.id),
    ];
    selectedStep.value.value = revision.id;
    notice.value = "打包配置已应用，请保存流水线。";
}

function openProjectSettings() {
    emit("openProject", projectId.value);
}
function openAcceptance(id: string) {
    if (!busy.value && (!projectId.value || !dirty.value))
        emit("openAcceptance", id);
}
function openLibrary() {
    if (!busy.value && !dirty.value) emit("openLibrary", projectId.value);
}
function showLibraryDraft(id: string) {
    return operation(async () => {
        const current = configuration.value;
        if (!current || dirty.value) throw new Error("请先保存画布更改。");
        const draft = await loadLibraryDraft(id);
        if (!draft) throw new Error("没有找到导入草稿。");
        configuration.value = safeDraft(current, draft);
        editingDraftId.value = id;
        scheduleEditorKey.value++;
        selectNode(draft.steps[0]?.id ?? "");
        triggerSelected.value = !draft.steps.length;
        notice.value =
            "正在查看导入草稿。线上修订未变，核对无误后可保存流水线。";
    });
}

function openArtifact() {
    const id = selectedNodeRun.value?.artifactId;
    if (id) emit("openArtifact", id);
}

onMounted(() => {
    listWorkflowNodeTemplates()
        .then((items) => {
            nodeTemplates.value = items ?? [];
        })
        .catch(() => {
            libraryError.value = "无法读取自定义节点库。";
        });
});

onMounted(() => {
    void listWorkflowNodePorts()
        .then((contracts) => {
            nodePorts.value = contracts ?? [];
        })
        .catch(() => {
            error.value = "无法读取节点输入输出声明。";
        });
});

onMounted(async () => {
    if (!props.initialProjectId) {
        await loadProjectPage(1);
        return;
    }
    await openProject(props.initialProjectId);
    if (props.initialDraftId && configuration.value && !props.initialRunId) {
        await showLibraryDraft(props.initialDraftId);
        return;
    }
    if (props.initialRunId && configuration.value) {
        await openRelatedRun(props.initialRunId);
        if (
            props.initialNodeId &&
            selectedRun.value?.steps.some(
                (step) => step.id === props.initialNodeId,
            )
        )
            inspectNode(props.initialNodeId);
    }
});

watch(projectId, (id) => emit("editorState", Boolean(id)));

const interval = useRefreshInterval("workflow-runs", 8);
const refreshingRun = ref(false);
async function refreshSelectedRun() {
    const id = projectId.value;
    const currentRun = runId.value;
    if (!id || !currentRun || busy.value || refreshingRun.value) return;
    refreshingRun.value = true;
    try {
        await refreshRun(id);
    } catch {
        if (projectId.value === id && runId.value === currentRun)
            historyError.value = "刷新运行状态失败。";
    } finally {
        refreshingRun.value = false;
    }
}
function refreshRunView() {
    historyChanged.value++;
    void refreshSelectedRun();
}
usePolling(
    computed(() => (selectedRun.value ? interval.value : 0)),
    refreshSelectedRun,
);
</script>

<template>
    <AiDraftDialog
        v-model="aiCanvasOpen"
        mode="workflow"
        :project-id="projectId"
        @workflow="applyCanvas"
    />
    <BuildTaskPanel
        v-if="manualOpen"
        mode="submit"
        embedded
        manual
        :initial-project-id="projectId"
        @manual-closed="closeManualBuild"
        @open-history="openManualBuildHistory"
    />
    <p v-if="error && !verificationDialog" class="error" role="alert">
        {{ error }}
    </p>
    <AdminFormDialog v-model="applicationRunOpen" title="上传应用归档并运行">
        <form
            v-if="applicationRunOpen"
            class="form-stack"
            @submit.prevent="runWithApplication"
        >
            <label>
                应用归档
                <input
                    type="file"
                    accept=".tar.gz,.tgz,application/gzip"
                    required
                    :disabled="busy"
                    @change="selectApplicationFile"
                />
            </label>
            <label>
                SPK 版本
                <input
                    v-model="applicationVersion"
                    placeholder="1.2.3-10001"
                    pattern="[0-9]+([._\-][0-9]+)+"
                    maxlength="64"
                    required
                    :disabled="busy"
                />
            </label>
            <label>
                归档 SHA-256（可选）
                <input
                    v-model="applicationSha256"
                    pattern="[A-Fa-f0-9]{64}"
                    maxlength="64"
                    :disabled="busy"
                />
            </label>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <button type="submit" :disabled="busy || !applicationFile">
                {{ busy ? "正在校验并提交…" : "上传并运行" }}
            </button>
        </form>
    </AdminFormDialog>
    <AdminFormDialog
        v-model="listHistoryOpen"
        :title="(historyProject?.name ?? '') + ' · 执行记录'"
        wide
    >
        <RefreshInterval v-model="interval" />
        <WorkflowRunHistory
            v-if="listHistoryOpen && historyProject"
            :project-id="historyProject.id"
            :labels="labels"
            :refresh-seconds="interval"
            @track="trackListRun"
        />
    </AdminFormDialog>
    <section v-if="!projectId" class="card">
        <p v-if="notice" role="status" class="success">{{ notice }}</p>
        <div class="section-head">
            <h2>项目流水线</h2>
            <div class="workflow-actions">
                <button
                    type="button"
                    :disabled="busy"
                    @click="openVerificationDialog"
                >
                    新建自动验证流水线
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="openWorkspaceDialog()"
                >
                    新建独立流水线
                </button>
            </div>
        </div>
        <AdminFormDialog
            v-model="verificationDialog"
            title="新建自动验证流水线"
            :busy="busy"
        >
            <form
                class="node-template-form"
                @submit.prevent="createVerification"
            >
                <label>
                    公开 GitHub 仓库地址
                    <input
                        v-model.trim="verificationRepository"
                        type="url"
                        placeholder="https://github.com/owner/repo"
                        required
                        :disabled="busy"
                    />
                </label>
                <p class="node-template-note">
                    平台将为默认分支新建项目和流水线，并立即运行。{{
                        verificationDetails
                    }}
                </p>
                <p
                    v-if="
                        verificationRepository &&
                        !publicGitHubRepository(verificationRepository)
                    "
                    class="error"
                    role="alert"
                >
                    请填写公开仓库的 HTTPS 地址，不含凭证、分支或查询参数。
                </p>
                <p v-else-if="error" class="error" role="alert">{{ error }}</p>
                <div class="workflow-actions">
                    <button
                        type="submit"
                        :disabled="
                            busy ||
                            !publicGitHubRepository(verificationRepository)
                        "
                    >
                        {{ busy ? "正在创建…" : "创建并运行自动验证" }}
                    </button>
                </div>
            </form>
        </AdminFormDialog>
        <AdminFormDialog
            v-model="workspaceDialog"
            :title="
                workspaceParent
                    ? '为 ' + workspaceParent.name + ' 新建流水线'
                    : '新建独立流水线'
            "
            :busy="busy"
        >
            <form class="node-template-form" @submit.prevent="createWorkspace">
                <p v-if="workspaceError" class="error" role="alert">
                    {{ workspaceError }}
                </p>
                <label
                    >流水线名称
                    <input
                        v-model.trim="workspaceName"
                        required
                        maxlength="120"
                /></label>
                <p class="node-template-note">
                    可独立配置资源来源和构建步骤，无需绑定 Git 项目。
                </p>
                <div class="workflow-actions">
                    <button type="submit" :disabled="busy || !workspaceName">
                        创建并编排
                    </button>
                </div>
            </form>
        </AdminFormDialog>
        <form class="admin-list-filters" @submit.prevent="searchProjects">
            <label class="list-keyword">
                搜索流水线
                <input
                    v-model="projectKeyword"
                    type="search"
                    placeholder="流水线名称、仓库或引用"
                />
            </label>
            <label>
                项目来源
                <select v-model="projectKind">
                    <option value="">全部来源</option>
                    <option value="git">上游项目</option>
                    <option value="independent">独立流水线</option>
                </select>
            </label>
            <button type="submit" :disabled="loadingProjects">查询</button>
        </form>
        <p v-if="loadingProjects" role="status">正在读取项目…</p>
        <p v-else-if="projectsError" class="error" role="alert">
            {{ projectsError }}
        </p>
        <p v-else-if="!projectTotal && !error" class="empty">
            没有符合条件的流水线。
        </p>
        <div v-if="projectTotal" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">项目</th>
                        <th scope="col">项目来源</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="project in projectPage?.items" :key="project.id">
                        <th scope="row">
                            <small v-if="project.parentName"
                                >{{ project.parentName }} / </small
                            >{{ project.name }}
                        </th>
                        <td>
                            {{
                                project.source === "WORKSPACE"
                                    ? "独立流水线"
                                    : project.repository
                            }}
                        </td>
                        <td>
                            <div class="table-actions">
                                <button
                                    v-if="!project.parentId"
                                    type="button"
                                    class="secondary"
                                    @click="openWorkspaceDialog(project)"
                                >
                                    新增流水线
                                </button>
                                <button
                                    type="button"
                                    @click="openProject(project.id)"
                                >
                                    编排流水线
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="openListHistory(project)"
                                >
                                    执行记录
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="openAcceptance(project.id)"
                                >
                                    自动验收
                                </button>
                                <button
                                    v-if="project.source === 'WORKSPACE'"
                                    type="button"
                                    class="secondary danger-action"
                                    :disabled="busy"
                                    @click="removeWorkspace(project)"
                                >
                                    删除流水线
                                </button>
                                <button
                                    v-else
                                    type="button"
                                    class="secondary danger-action"
                                    :disabled="busy"
                                    @click="removeConfiguration(project)"
                                >
                                    删除流水线
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="流水线分页"
            :page="projectPageNumber"
            :page-count="projectPageCount"
            :page-size="projectPageSize"
            :total="projectTotal"
            :busy="loadingProjects || busy"
            @update:page="loadProjectPage"
        />
    </section>
    <section v-else class="workflow" :aria-busy="busy">
        <header class="workflow-header">
            <div class="workflow-title">
                <button
                    type="button"
                    class="secondary back"
                    :disabled="busy"
                    @click="backToProjects"
                >
                    {{ returnLabel || "返回项目列表" }}
                </button>
                <h2>{{ selectedProject?.name }}</h2>
            </div>
            <div v-if="configuration" class="workflow-actions">
                <template v-if="selectedRun">
                    <RefreshInterval v-model="interval" />
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy || refreshingRun"
                        @click="refreshRunView"
                    >
                        刷新运行
                    </button>
                </template>
                <button
                    v-if="
                        selectedRun &&
                        ['QUEUED', 'RUNNING', 'WAITING'].includes(
                            selectedRun.state,
                        )
                    "
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="cancelSelectedRun"
                >
                    取消本次运行
                </button>
                <button
                    v-if="selectedRun"
                    type="button"
                    class="secondary"
                    @click="backToEditor"
                >
                    {{ returnLabel ? "编辑流水线" : "返回编辑" }}
                </button>
                <template v-else>
                    <details
                        v-if="!recipeOpen"
                        ref="controlsMenu"
                        class="toolbar-menu"
                    >
                        <summary>更多操作</summary>
                        <div class="toolbar-options" @click="closeControls">
                            <button
                                v-if="configuration.revision"
                                type="button"
                                class="secondary"
                                @click="failureNotificationsOpen = true"
                            >
                                失败通知设置
                            </button>
                            <button
                                v-if="!verificationFlow"
                                type="button"
                                class="secondary"
                                :disabled="busy || dirty"
                                @click="openAcceptance(projectId)"
                            >
                                自动验收
                            </button>
                            <button
                                v-if="!verificationFlow"
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="aiCanvasOpen = true"
                            >
                                AI 生成流水线
                            </button>
                            <button
                                v-if="!verificationFlow"
                                type="button"
                                class="secondary"
                                :disabled="
                                    busy ||
                                    (configuration.entries?.length ?? 0) >= 24
                                "
                                @click="addEntry"
                            >
                                添加触发节点
                            </button>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy || !configuration.revision"
                                @click="webhookDialog = true"
                            >
                                Webhook
                            </button>
                            <button
                                v-if="!independent && !verificationFlow"
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="openManualBuild"
                            >
                                单次构建
                            </button>
                        </div>
                    </details>
                    <details
                        v-if="!recipeOpen && !verificationFlow"
                        ref="templatesMenu"
                        class="toolbar-menu"
                    >
                        <summary>使用模板</summary>
                        <div class="toolbar-options template-control">
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy || dirty"
                                @click="openLibrary"
                            >
                                模板市场与导入导出
                            </button>
                            <select
                                v-model="templateKind"
                                aria-label="选择流水线模板"
                                :disabled="busy"
                            >
                                <option value="" disabled>
                                    选择流水线模板
                                </option>
                                <option value="empty">空白画布</option>
                                <option value="uploaded">上传或选择 SPK</option>
                                <option
                                    v-if="independent"
                                    value="local-application"
                                >
                                    本地应用归档打包
                                </option>
                                <option value="direct">HTTPS 直链 SPK</option>
                                <option value="website">官网下载页 SPK</option>
                                <option value="catalog">第三方套件源</option>
                                <option
                                    v-if="!independent"
                                    value="release"
                                    :disabled="
                                        selectedProject?.source !== 'RELEASE'
                                    "
                                >
                                    下载现成 SPK
                                </option>
                                <option value="build">
                                    {{
                                        independent
                                            ? "从归档或脚本构建"
                                            : "从源码构建"
                                    }}
                                </option>
                                <option v-if="!independent" value="matrix">
                                    多架构构建与整批发布
                                </option>
                            </select>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy || !templateKind"
                                @click="applySelectedTemplate"
                            >
                                套用模板
                            </button>
                        </div>
                    </details>
                    <span v-if="dirty" class="muted">有未保存的更改</span>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy"
                        @click="saveConfiguration"
                    >
                        保存流水线
                    </button>
                    <button
                        type="button"
                        :disabled="
                            busy ||
                            !configuration.revision ||
                            dirty ||
                            !!editingDraftId
                        "
                        @click="runNow"
                    >
                        运行流水线
                    </button>
                </template>
            </div>
        </header>
        <div v-if="canCreateVerification" class="workflow-actions completion">
            <button
                type="button"
                :disabled="busy || dirty"
                @click="createVerification"
            >
                创建并运行自动验证
            </button>
            <span v-if="dirty"
                >请放弃或保存画布更改。自动验证仅可在尚未保存流水线的项目中初始化。</span
            >
            <span v-else
                >使用项目的公开分支或标签创建流水线。{{
                    verificationDetails
                }}</span
            >
        </div>
        <div
            v-else-if="verificationFlow && !selectedRun"
            class="workflow-actions completion"
        >
            <strong>自动验证流水线</strong>
            <span
                >节点和配方只读，点击触发节点可设置定时检测。{{
                    verificationDetails
                }}</span
            >
        </div>
        <div v-if="completionLabel" class="workflow-actions completion">
            <button
                type="button"
                :disabled="busy || dirty"
                @click="completeWorkflow"
            >
                {{ completionLabel }}
            </button>
            <span v-if="dirty">请先保存当前更改再补全流程。</span>
            <span v-else
                >当前流程只检查版本。补全将保留定时设置和版本筛选，只加载草稿，不保存或运行。</span
            >
        </div>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy && !configuration" role="status">正在读取流程…</p>
        <button
            v-else-if="error && !configuration"
            type="button"
            class="secondary"
            @click="openProject(projectId)"
        >
            重新加载流水线
        </button>
        <WorkflowRunMonitor
            v-if="selectedRun"
            :key="selectedRun.id"
            :run="selectedRun"
            :verification-recipes="verificationRecipes"
            :title="runNodeTitle"
            :status="stepStatus"
            :active="selectedId"
            :labels="labels"
            :follow="autoFollow"
            :graph="tracingGraph"
            @view="setTraceView"
            @follow="followNode"
            @select="inspectNode"
        />
        <div
            v-if="configuration"
            v-show="!recipeOpen"
            class="workflow-layout"
            :inert="busy && canCreateVerification"
            :class="{
                editing: !selectedRun && !verificationFlow,
                verifying: !selectedRun && verificationFlow,
                tracing: !!selectedRun,
                'trace-list': selectedRun && !tracingGraph,
            }"
            :style="
                inspectorWidth
                    ? { '--workflow-inspector-width': inspectorWidth + 'px' }
                    : undefined
            "
        >
            <WorkflowNodeLibrary
                v-if="!selectedRun && !verificationFlow"
                :items="libraryItems"
                :disabled="busy || libraryBusy"
                @add="addNode"
                @drop="dropNode"
                @dragging="acceptingNode = $event"
                @create="openNodeDialog()"
                @edit="openNodeDialog"
            >
                <p v-if="libraryError && !nodeDialog" role="alert">
                    {{ libraryError }}
                </p>
            </WorkflowNodeLibrary>
            <WorkflowNodeList
                v-if="selectedRun && !tracingGraph"
                :run="selectedRun"
                :active="selectedId"
                :title="runNodeTitle"
                :status="stepStatus"
                @select="inspectNode"
            />
            <div v-else class="workflow-canvas" aria-label="流水线流程图">
                <WorkflowGraph
                    :key="selectedRun?.id ?? projectId"
                    ref="graph"
                    :editable="!selectedRun && !busy && !verificationFlow"
                    :accepting="acceptingNode"
                    :steps="visibleSteps"
                    :active="selectedId"
                    :selected-link="selectedLink"
                    :traversed-links="traversedLinks"
                    :running-nodes="runningNodeIds"
                    :trigger="{
                        selected: triggerSelected && !entryId,
                        detail: triggerDetails,
                        title: selectedRun?.entryName || '默认触发',
                    }"
                    :entries="
                        selectedRun
                            ? []
                            : (configuration.entries ?? []).map((entry) => ({
                                  id: entry.id,
                                  title: entry.name,
                                  roots: entry.roots,
                                  detail: entryDetail(entry),
                                  selected:
                                      triggerSelected && entryId === entry.id,
                                  enabled: entry.enabled,
                              }))
                    "
                    :labels="nodeTypes"
                    :status="stepStatus"
                    @select="inspectNode"
                    @select-trigger="selectTrigger"
                    @move="moveNode"
                    @connect="connectFromCanvas"
                    @select-link="selectLink"
                    @disconnect="disconnectNodes"
                    @move-link="moveLink"
                    @reconnect="reconnectLink"
                    @remove="removeNode"
                    @duplicate="duplicateNode"
                    @layout="resetLayout"
                    @add-at="dropNode"
                    @expand-build="openBuildSteps"
                />
            </div>
            <div
                v-if="!selectedRun || tracingGraph"
                class="workflow-splitter"
                role="separator"
                tabindex="0"
                aria-label="调整画布与右侧面板宽度"
                aria-orientation="vertical"
                aria-controls="workflow-inspector"
                :aria-valuemin="260"
                :aria-valuemax="840"
                :aria-valuenow="inspectorWidth ?? (selectedRun ? 380 : 324)"
                @keydown="resizeInspectorByKey"
                @pointerdown="startInspectorResize"
                @pointermove="moveInspectorResize"
                @lostpointercapture="endInspectorResize"
            ></div>
            <div
                id="workflow-inspector"
                ref="inspector"
                class="workflow-properties"
            >
                <WorkflowLoopFields
                    v-if="loopCall"
                    :key="
                        selectedLoop?.id ??
                        loopDraft?.entry.id + '/' + loopDraft?.exit.id
                    "
                    :call="loopCall"
                    :mode="loopMode"
                    :path="loopPath"
                    :revisions="approvedRevisions"
                    :outputs="loopPorts"
                    :inputs="loopInputs"
                    :closed="Boolean(selectedLoop)"
                    :matrix="isSpkMatrix(selectedLoop)"
                    :can-insert="Boolean(followingApproval)"
                    :readonly="Boolean(selectedRun) || busy"
                    @apply="applyLoop"
                    @insert-acceptance="insertAcceptance"
                    @expand="loopPreviewOpen = true"
                    @cancel="cancelLoop"
                />
                <WorkflowLinkFields
                    v-else-if="activeLink"
                    :key="activeLink.from.id + '/' + activeLink.to.id"
                    :source="activeLink.from"
                    :target="activeLink.to"
                    :source-title="nodeTitle(activeLink.from)"
                    :target-title="nodeTitle(activeLink.to)"
                    :run-status="linkRunStatus"
                    :ports="outputsFor(activeLink.from)"
                    :carried="linkData(activeLink.from, activeLink.to)"
                    :consumes-source="
                        hasInputBinding(activeLink.to, activeLink.from.id)
                    "
                    :allows-recovery="genericKinds.has(activeLink.to.kind)"
                    :allows-any="supportsAnyJoin(activeLink.to)"
                    :readonly="Boolean(selectedRun) || busy || verificationFlow"
                    :endpoints="
                        visibleSteps.map((step) => ({
                            id: step.id,
                            label: nodeTitle(step),
                            acceptsInput: !detectsGit(step),
                        }))
                    "
                    @apply="applyLinkRule"
                    @reconnect="reconnectLink"
                    @remove="
                        disconnectNodes(activeLink.from.id, activeLink.to.id)
                    "
                />
                <template v-else-if="activePackageInspector">
                    <h3>生成 SPK</h3>
                    <div class="inspector-tabs" aria-label="节点面板">
                        <button
                            type="button"
                            class="secondary"
                            :aria-pressed="propertyTab === 'details'"
                            @click="propertyTab = 'details'"
                        >
                            配置
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            :aria-pressed="propertyTab === 'ports'"
                            @click="propertyTab = 'ports'"
                        >
                            输入 / 输出
                        </button>
                    </div>
                    <div
                        v-show="propertyTab === 'details'"
                        class="inspector-fields"
                    >
                        <div ref="recipeInspectorTarget"></div>
                        <WorkflowPackageVersionFields
                            v-if="selectedStep"
                            :step="selectedStep"
                            :source="selectedProject?.source"
                        />
                    </div>
                    <div
                        v-if="propertyTab === 'ports'"
                        class="inspector-fields"
                    >
                        <dl class="node-fields">
                            <dt>输入</dt>
                            <dd>构建与测试的应用产物</dd>
                            <dt>输出</dt>
                            <dd>SPK 草稿</dd>
                        </dl>
                        <WorkflowPortBindings
                            v-if="fixedInputs.length && selectedStep"
                            v-model="selectedStep.values"
                            :inputs="fixedInputs"
                            :sources="portSources"
                            :hints="sourcePortLabels"
                        />
                    </div>
                    <button
                        type="button"
                        class="secondary"
                        @click="closePackageInspector"
                    >
                        返回节点配置
                    </button>
                </template>
                <template v-else-if="triggerSelected">
                    <h3>{{ selectedEntry?.name || "触发节点" }}</h3>
                    <p v-if="selectedRun">{{ selectedRun.ref }}</p>
                    <WorkflowEntryFields
                        v-else-if="selectedEntry"
                        :key="scheduleEditorKey + selectedEntry.id"
                        :model-value="selectedEntry"
                        :roots="entryRoots"
                        :steps="configuration?.steps"
                        :workspace="independent"
                        :project-id="projectId"
                        :disabled="busy"
                        @update:model-value="updateEntry"
                        @remove="removeEntry"
                        @webhook="webhookDialog = true"
                    />
                    <template v-else>
                        <label class="schedule-switch">
                            <input
                                type="checkbox"
                                :checked="configuration.scheduled"
                                :disabled="busy"
                                @change="changeScheduled"
                            />
                            {{ independent ? "按周期运行" : "定期检测新版" }}
                        </label>
                        <WorkflowCalendarPicker
                            v-if="configuration.scheduled"
                            :key="scheduleEditorKey"
                            v-model="configuration.calendar"
                            :interval="configuration.intervalMinutes"
                            :disabled="busy"
                        />
                        <small v-else-if="configuration.calendar"
                            >停用后保留上次保存的时间，未保存的时间调整不会生效。</small
                        >
                        <small
                            v-if="
                                configuration.scheduled &&
                                !independent &&
                                followsResource(configuration.steps)
                            "
                            >定时检查时，跟随的资源有已核验的新版本，即使项目的提交或标签没变，也会触发一次运行。</small
                        >
                        <small
                            v-else-if="
                                configuration.scheduled &&
                                !independent &&
                                !taggedSource
                            "
                            >定时先检查上游提交。跳过同一入口已成功或正在构建的提交，手动运行可重新构建。</small
                        >
                        <details v-if="!independent && !configuration.revision">
                            <summary>旧版自动构建策略</summary>
                            <BuildAutomationPanel
                                :key="projectId"
                                :project-id="projectId"
                            />
                        </details>
                    </template>
                    <label
                        v-if="
                            !selectedRun &&
                            taggedSource &&
                            (selectedEntry
                                ? selectedEntry.mode === 'CRON' &&
                                  selectedEntry.newVersionOnly
                                : configuration.scheduled)
                        "
                    >
                        版本检测策略（整条流水线）
                        <select
                            v-model="configuration.tagOnly"
                            :disabled="busy"
                        >
                            <option :value="false">
                                新标签或同标签的源码、附件变化
                            </option>
                            <option :value="true">仅新标签</option>
                        </select>
                        <small
                            >{{
                                configuration.tagOnly
                                    ? "同一入口已有成功或进行中的版本时跳过。若同名标签的提交或附件变更，包含构建和验收的入口会重新构建。发布仍需通过本次运行验证和原有审批。"
                                    : "定时跟踪同名标签的提交和附件变动。发生变化后重新构建，建议启用 SPK 修订号递增。"
                            }}
                        </small>
                    </label>
                </template>
                <template v-else-if="selectedRun && selectedStep">
                    <div class="node-heading">
                        <h3>{{ nodeTitle(selectedStep) }}</h3>
                        <strong
                            :data-state="selectedNodeRun?.state"
                            :class="{
                                rejected:
                                    stepStatus(selectedRunIndex) === '审批拒绝',
                            }"
                            >{{ stepStatus(selectedRunIndex) }}</strong
                        >
                        <span>{{ nodeTypes[selectedStep.kind].name }}</span>
                        <span v-if="selectedNodeRun?.attempts"
                            >执行 {{ selectedNodeRun.attempts }} 次</span
                        >
                        <span v-if="selectedNodeRun?.completedAt"
                            >结束
                            <PlatformDateTime
                                :value="selectedNodeRun.completedAt"
                        /></span>
                        <button
                            v-if="
                                selectedNodeRun?.state === 'FAILED' &&
                                selectedStep.kind !== 'DEVICE_ACCEPTANCE'
                            "
                            :disabled="busy || selectedRun.state === 'RUNNING'"
                            type="button"
                            class="secondary"
                            @click="retryRun"
                        >
                            重试此节点
                        </button>
                    </div>
                    <p
                        v-if="selectedNodeRun?.message"
                        class="node-message"
                        :class="{ error: selectedNodeRun.state === 'FAILED' }"
                    >
                        {{ selectedNodeRun.message }}
                    </p>
                    <p v-if="failureHint" class="node-message">
                        {{ failureHint }}
                    </p>
                    <WorkflowMatrixResults
                        v-if="isSpkMatrix(selectedStep)"
                        :matrix="selectedStep"
                        :run="selectedRun"
                        @open="openRelatedRun"
                        @inspect="selectNode"
                    />
                    <p
                        v-if="
                            selectedStep.kind === 'DEVICE_ACCEPTANCE' &&
                            selectedStep.targetArchitecture
                        "
                    >
                        矩阵验收架构 · {{ selectedStep.targetArchitecture }}
                    </p>
                    <AdminAcceptancePage
                        v-if="selectedStep.kind === 'DEVICE_ACCEPTANCE'"
                        :key="selectedRun.id + '/' + selectedStep.id"
                        :run-id="selectedRun.id"
                        :node-id="selectedStep.id"
                    />
                    <WorkflowEvents
                        v-if="
                            selectedNodeRun &&
                            (!selectedNodeRun.buildId || eventQuery)
                        "
                        :key="selectedRun.id + selectedId"
                        :nodes="[selectedNodeRun]"
                        :initial-keyword="eventQuery"
                    />
                    <button
                        v-if="selectedRun.parentRunId"
                        type="button"
                        class="secondary"
                        @click="openRelatedRun(selectedRun.parentRunId)"
                    >
                        返回父流水线
                    </button>
                    <WorkflowChildRuns
                        v-if="selectedNodeRun?.children?.length"
                        :key="selectedRun.id + '/' + selectedNodeRun.id"
                        :project-id="projectId"
                        :run-id="selectedRun.id"
                        :node-id="selectedNodeRun.id"
                        :count="selectedNodeRun.children.length"
                        @open="openRelatedRun"
                    />
                    <fieldset
                        v-if="
                            ['GATE', 'APPROVAL'].includes(selectedStep.kind) &&
                            selectedNodeRun?.state === 'WAITING'
                        "
                        class="node-dependencies"
                    >
                        <legend>待审批</legend>
                        <p v-if="assignedApprover">
                            审批人 <strong>{{ assignedApprover }}</strong>
                        </p>
                        <p
                            v-if="
                                assignedApprover && actor !== assignedApprover
                            "
                        >
                            等待指定账号提交审批。
                        </p>
                        <p
                            v-if="
                                selectedStep.settings?.approval?.instructions ||
                                (selectedStep.kind === 'GATE' &&
                                    selectedStep.value)
                            "
                        >
                            {{
                                selectedStep.settings?.approval?.instructions ||
                                selectedStep.value
                            }}
                        </p>
                        <label>
                            审批说明
                            <input
                                v-model.trim="approvalNote"
                                maxlength="500"
                                :disabled="
                                    busy ||
                                    selectedRun.state === 'RUNNING' ||
                                    Boolean(
                                        assignedApprover &&
                                        actor !== assignedApprover,
                                    )
                                "
                            />
                        </label>
                        <div class="workflow-actions">
                            <button
                                type="button"
                                :disabled="
                                    busy ||
                                    selectedRun.state === 'RUNNING' ||
                                    Boolean(
                                        assignedApprover &&
                                        actor !== assignedApprover,
                                    )
                                "
                                @click="submitDecision(true)"
                            >
                                批准
                            </button>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="
                                    busy ||
                                    selectedRun.state === 'RUNNING' ||
                                    Boolean(
                                        assignedApprover &&
                                        actor !== assignedApprover,
                                    )
                                "
                                @click="submitDecision(false)"
                            >
                                拒绝
                            </button>
                        </div>
                    </fieldset>
                    <WorkflowBuildMonitor
                        v-if="selectedNodeRun?.buildId"
                        ref="buildMonitor"
                        :key="selectedNodeRun.buildId"
                        :build-id="selectedNodeRun.buildId"
                    />
                    <WorkflowEvents
                        v-if="
                            selectedNodeRun?.buildId &&
                            !eventQuery &&
                            selectedNodeRun.log.length
                        "
                        :key="selectedRun.id + selectedId"
                        :nodes="[selectedNodeRun]"
                    />
                    <details class="node-run-information">
                        <summary>节点信息与输出</summary>
                        <code>节点 ID {{ selectedId }}</code>
                        <details
                            v-if="selectedNodeRun?.outputs"
                            class="workflow-output-panel"
                        >
                            <summary>输出值</summary>
                            <TraceCode
                                class="workflow-output"
                                label="节点 JSON 输出值"
                                language="json"
                                :text="
                                    JSON.stringify(
                                        selectedNodeRun.outputs,
                                        null,
                                        2,
                                    )
                                "
                            />
                        </details>
                        <dl class="node-fields">
                            <template v-if="selectedStep.settings?.resource">
                                <dt>上游资源</dt>
                                <dd>
                                    {{ selectedStep.settings.resource.name }}
                                    · 第
                                    {{
                                        selectedStep.settings.resource.revision
                                    }}
                                    版
                                </dd>
                            </template>
                            <dt>节点状态</dt>
                            <dd>{{ stepStatus(selectedRunIndex) }}</dd>
                            <dt>执行次数</dt>
                            <dd>{{ selectedNodeRun?.attempts ?? 0 }}</dd>
                            <dt>结束时间</dt>
                            <dd>
                                <PlatformDateTime
                                    :value="selectedNodeRun?.completedAt"
                                />
                            </dd>
                            <dt v-if="selectedNodeRun?.incoming?.length">
                                实际前序
                            </dt>
                            <dd v-if="selectedNodeRun?.incoming?.length">
                                {{
                                    selectedNodeRun.incoming
                                        .map(
                                            (id) =>
                                                selectedRun?.steps.find(
                                                    (step) => step.id === id,
                                                )?.name || id,
                                        )
                                        .join("、")
                                }}
                            </dd>
                            <dt>输入</dt>
                            <dd>{{ nodeTypes[selectedStep.kind].input }}</dd>
                            <dt>输出</dt>
                            <dd>{{ nodeTypes[selectedStep.kind].output }}</dd>
                        </dl>
                    </details>
                    <button
                        v-if="selectedNodeRun?.artifactId"
                        type="button"
                        class="secondary"
                        @click="openArtifact"
                    >
                        查看安装包
                    </button>
                    <a
                        v-if="
                            selectedStep.files?.output &&
                            selectedNodeRun?.state === 'SUCCEEDED' &&
                            selectedNodeRun.buildId
                        "
                        class="button-link secondary"
                        :href="
                            '/api/admin/builds/' +
                            encodeURIComponent(selectedNodeRun.buildId) +
                            '/script-output'
                        "
                    >
                        下载输出文件
                    </a>
                    <a
                        v-if="
                            selectedStep.values?.outputs.length &&
                            selectedNodeRun?.state === 'SUCCEEDED' &&
                            selectedNodeRun.buildId
                        "
                        class="button-link secondary"
                        :href="
                            '/api/admin/builds/' +
                            encodeURIComponent(selectedNodeRun.buildId) +
                            '/script-values'
                        "
                        target="_blank"
                        rel="noopener"
                    >
                        查看输出值
                    </a>
                </template>
                <template v-else-if="selectedStep && verificationFlow">
                    <h3>{{ nodeTitle(selectedStep) }}</h3>
                    <template v-if="selectedStep.kind === 'BUILD_SPK'">
                        <strong>自动验证配方 · 只读</strong>
                        <code>{{ selectedStep.value }}</code>
                        <p>{{ verificationDetails }}</p>
                    </template>
                    <template v-else>
                        <strong>公开 Git 源码</strong>
                        <p>{{ selectedProject?.repository }}</p>
                        <p>本次运行锁定上游提交，后续构建只使用该提交。</p>
                    </template>
                </template>
                <template v-else-if="selectedStep">
                    <h3>
                        {{
                            selectedStep.name ||
                            nodeTypes[selectedStep.kind].name
                        }}
                    </h3>
                    <label>
                        节点名称
                        <input
                            v-model="selectedStep.name"
                            maxlength="80"
                            :placeholder="nodeTypes[selectedStep.kind].name"
                        />
                    </label>
                    <div class="inspector-tabs" aria-label="节点面板">
                        <button
                            type="button"
                            class="secondary"
                            :aria-pressed="propertyTab === 'details'"
                            @click="propertyTab = 'details'"
                        >
                            配置
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            :aria-pressed="propertyTab === 'ports'"
                            @click="propertyTab = 'ports'"
                        >
                            输入 / 输出
                        </button>
                    </div>
                    <div
                        v-show="propertyTab === 'ports'"
                        class="inspector-fields"
                    >
                        <label
                            v-if="
                                inputChoices.length &&
                                ![
                                    'DEVICE_ACCEPTANCE',
                                    'DETECT',
                                    'DOWNLOAD_SPK',
                                    'DISCOVER_SPK',
                                    'USE_SPK',
                                    'FETCH_SPK',
                                    'CATALOG_SPK',
                                    'BUILD_SPK',
                                    'BUILD_APPLICATION',
                                    'PACKAGE_SPK',
                                    'SCRIPT',
                                    'IF',
                                    'MERGE',
                                    'CALL',
                                    'FOR_EACH',
                                    'REPEAT',
                                    'GATE',
                                    'HTTP',
                                    'NOTIFY',
                                ].includes(selectedStep.kind)
                            "
                        >
                            产物来源节点
                            <select v-model="selectedStep.input">
                                <option :value="null">根据依赖推断</option>
                                <option
                                    v-for="step in inputChoices"
                                    :key="step.id"
                                    :value="step.id"
                                >
                                    {{ step.name || nodeTypes[step.kind].name }}
                                </option>
                            </select>
                        </label>
                        <dl class="node-fields">
                            <dt>输入</dt>
                            <dd>{{ nodeTypes[selectedStep.kind].input }}</dd>
                            <dt>输出</dt>
                            <dd>{{ nodeTypes[selectedStep.kind].output }}</dd>
                        </dl>
                        <p
                            v-if="selectedStep.kind === 'PREPARE_UV'"
                            class="muted"
                        >
                            新增时按所选流程架构和 Python
                            版本锁预填。请确认目标平台及 CPython
                            ABI，无法唯一确定时需手动指定或绑定输入。
                        </p>
                        <WorkflowPortBindings
                            v-if="
                                fixedInputs.length &&
                                selectedStep.kind !== 'CATALOG_SPK'
                            "
                            :key="selectedStep.id"
                            v-model="selectedStep.values"
                            :inputs="fixedInputs"
                            :sources="portSources"
                            :hints="
                                selectedStep.kind === 'DISCOVER_SPK'
                                    ? websitePortLabels
                                    : sourceFileKinds.has(selectedStep.kind) ||
                                        [
                                            'BUILD_SPK',
                                            'BUILD_APPLICATION',
                                            'PACKAGE_SPK',
                                        ].includes(selectedStep.kind) ||
                                        selectedStep.kind === 'FETCH_SPK'
                                      ? sourcePortLabels
                                      : undefined
                            "
                            :choices="
                                selectedStep.kind === 'PREPARE_UV'
                                    ? pythonPortChoices
                                    : selectedStep.kind === 'READ_SOURCE_VALUE'
                                      ? sourceFormatChoices
                                      : undefined
                            "
                        />
                        <dl
                            v-if="outputsFor(selectedStep).length"
                            class="workflow-io"
                        >
                            <dt>输出端口</dt>
                            <dd
                                v-for="port in outputsFor(selectedStep)"
                                :key="port.name"
                            >
                                {{ port.name }} ·
                                {{ workflowValueTypeLabels[port.type] }}
                            </dd>
                        </dl>
                    </div>
                    <div
                        v-show="propertyTab === 'details'"
                        class="inspector-fields"
                    >
                        <template v-if="selectedStep.kind === 'DETECT'">
                            <p class="source-line">
                                {{ selectedProject?.repository }}
                            </p>
                            <button
                                type="button"
                                class="secondary"
                                @click="openProjectSettings"
                            >
                                编辑仓库与版本规则
                            </button>
                        </template>
                        <template
                            v-else-if="
                                selectedStep.kind === 'DOWNLOAD_SPK' ||
                                ['BUILD_SPK', 'BUILD_APPLICATION'].includes(
                                    selectedStep.kind,
                                )
                            "
                        >
                            <label v-if="selectedStep.kind === 'DOWNLOAD_SPK'"
                                >附件文件名后缀（可选）
                                <input
                                    v-model.trim="selectedStep.value"
                                    maxlength="180"
                                    placeholder="沿用项目的附件筛选"
                                />
                            </label>
                            <template v-else>
                                <WorkflowPackageVersionFields
                                    :step="selectedStep"
                                    :source="selectedProject?.source"
                                />
                                <label
                                    >已审批构建配方
                                    <select
                                        v-model="selectedStep.value"
                                        @change="changeBuildRecipe"
                                    >
                                        <option value="">选择修订</option>
                                        <option
                                            v-for="revision in approvedRevisions.filter(
                                                (item) =>
                                                    item.template !==
                                                        'package' &&
                                                    (selectedStep?.kind ===
                                                    'BUILD_APPLICATION'
                                                        ? item.schemaVersion >=
                                                          4
                                                        : item.packageInfo),
                                            )"
                                            :key="revision.id"
                                            :value="revision.id"
                                        >
                                            {{ revision.template }} ·
                                            {{ revisionArchitecture(revision) }}
                                            ·
                                            {{ revision.id.slice(0, 8) }}
                                        </option>
                                    </select>
                                </label>
                                <label v-if="selectedStep.value"
                                    >失败后备用配方
                                    <select
                                        :value="
                                            selectedStep.settings
                                                ?.fallbackRevision ?? ''
                                        "
                                        @change="changeFallback"
                                    >
                                        <option value="">不切换</option>
                                        <option
                                            v-for="revision in fallbackOptions"
                                            :key="revision.id"
                                            :value="revision.id"
                                        >
                                            {{ revision.template }} ·
                                            {{ revision.id.slice(0, 8) }} ·
                                            {{ revision.image.split("@")[0] }}
                                        </option>
                                    </select>
                                    <small
                                        >镜像检查或构建步骤失败时切换一次。仅列出已审批、模板和产物路径一致的修订。</small
                                    >
                                </label>
                                <template
                                    v-if="requiresGitCheckout(selectedStep)"
                                >
                                    <small
                                        >BuildKit
                                        不支持源码归档，仍可绑定依赖归档。</small
                                    >
                                    <button
                                        v-if="hasSourceArchive(selectedStep)"
                                        type="button"
                                        class="secondary"
                                        @click="
                                            unbindSourceArchive(selectedStep)
                                        "
                                    >
                                        解除源码归档绑定
                                    </button>
                                </template>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="openRecipe('steps')"
                                >
                                    展开构建与测试
                                </button>
                                <button
                                    v-if="selectedStep.kind === 'BUILD_SPK'"
                                    type="button"
                                    class="secondary"
                                    @click="openBuildPackage()"
                                >
                                    配置生成 SPK
                                </button>
                                <button
                                    v-if="
                                        selectedStep.kind === 'BUILD_SPK' &&
                                        approvedRevisions.some(
                                            (item) =>
                                                item.id ===
                                                    selectedStep?.value &&
                                                item.schemaVersion >= 4,
                                        )
                                    "
                                    type="button"
                                    class="secondary"
                                    @click="splitBuildNode"
                                >
                                    拆分为两个节点
                                </button>
                            </template>
                        </template>
                        <template
                            v-else-if="selectedStep.kind === 'PACKAGE_SPK'"
                        >
                            <div class="package-profile-status">
                                <strong>{{
                                    activePackageProfile
                                        ? "已绑定打包配置"
                                        : "待配置打包规则"
                                }}</strong>
                                <span v-if="activePackageProfile"
                                    >{{
                                        revisionArchitecture(
                                            activePackageProfile,
                                        )
                                    }}
                                    · 修订
                                    {{
                                        activePackageProfile.id.slice(0, 8)
                                    }}</span
                                >
                                <small
                                    >修改打包内容后，请审批新修订并保存流水线。仅切换更新日志生成方式时，保存流水线即可。手动和定时运行共用此配置。</small
                                >
                            </div>
                            <details
                                v-if="
                                    approvedPackageProfiles.some(
                                        (item) =>
                                            item.id !== selectedStep?.value,
                                    )
                                "
                            >
                                <summary>从已审批修订中更换配置</summary>
                                <label>
                                    打包配置修订
                                    <select v-model="selectedStep.value">
                                        <option
                                            v-if="!activePackageProfile"
                                            value=""
                                        >
                                            选择修订
                                        </option>
                                        <option
                                            v-for="revision in approvedPackageProfiles"
                                            :key="revision.id"
                                            :value="revision.id"
                                        >
                                            {{
                                                revision.template === "compose"
                                                    ? "Compose · "
                                                    : ""
                                            }}{{
                                                revisionArchitecture(revision)
                                            }}
                                            · 修订 {{ revision.id.slice(0, 8) }}
                                        </option>
                                    </select>
                                </label>
                            </details>
                            <WorkflowPackageVersionFields
                                :step="selectedStep"
                                :source="selectedProject?.source"
                            />
                            <WorkflowChangelogFields :step="selectedStep" />
                            <p
                                v-if="
                                    activePackageProfile?.template === 'compose'
                                "
                            >
                                Compose
                                的套件信息和容器归档使用同一修订，请在「构建与测试」中修改后将两个节点绑定到新修订。
                            </p>
                            <WorkflowPackageFields
                                v-else
                                :key="selectedStep.id"
                                :project-id="projectId"
                                :revision="activePackageProfile"
                                :changelog-mode="
                                    selectedStep.settings?.changelogMode
                                "
                                :version-from-tag="
                                    Boolean(
                                        taggedSource &&
                                        selectedStep.versionFromTag,
                                    )
                                "
                                @approved="applyPackageProfile"
                            />
                        </template>
                        <WorkflowResourceFields
                            v-else-if="selectedStep.kind === 'RESOURCE'"
                            :key="selectedStep.id"
                            v-model="configuration.steps[selectedRunIndex]"
                            :sources="portSources"
                            :project-id="projectId"
                            :repository="selectedProject?.repository"
                            :project-mode="selectedProject?.source"
                            :has-git-source="
                                visibleSteps.some(
                                    (item) =>
                                        item.id !== selectedStep?.id &&
                                        detectsGit(item),
                                )
                            "
                            @mode="changeResourceMode"
                        />
                        <WorkflowEnvironmentFields
                            v-else-if="selectedStep.kind === 'ENVIRONMENT'"
                            :key="selectedStep.id"
                            v-model="configuration.steps[selectedRunIndex]"
                            :sources="portSources"
                            :python-defaults="pythonDefaults"
                            @remove-port="changeNamedOutput"
                            @rename-port="changeNamedOutput"
                        />
                        <WorkflowSpkInput
                            v-else-if="selectedStep.kind === 'USE_SPK'"
                            :key="selectedStep.id"
                            v-model="selectedStep.value"
                        />
                        <template
                            v-else-if="
                                selectedStep.kind === 'FETCH_SPK' ||
                                selectedStep.kind === 'CATALOG_SPK'
                            "
                        >
                            <WorkflowCatalogFields
                                v-if="selectedStep.kind === 'CATALOG_SPK'"
                                :key="selectedStep.id"
                                v-model="selectedStep.values"
                            />
                            <label class="schedule-switch">
                                <input
                                    v-model="selectedStep.value"
                                    type="checkbox"
                                    true-value="CONFIRMED"
                                    false-value=""
                                />
                                已确认该来源套件可再分发
                            </label>
                        </template>
                        <template
                            v-else-if="
                                selectedStep.kind === 'SCRIPT' &&
                                selectedStep.script
                            "
                        >
                            <p>
                                执行方式 ·
                                {{
                                    selectedStep.script.runtime === "python"
                                        ? "Python 3"
                                        : selectedStep.script.runtime === "npm"
                                          ? "npm"
                                          : "Bash / Shell"
                                }}
                            </p>
                            <button
                                type="button"
                                class="secondary"
                                @click="openScriptEditor"
                            >
                                编辑脚本
                            </button>
                            <button
                                type="button"
                                class="secondary"
                                @click="valuesDialog = true"
                            >
                                配置输入与输出值
                            </button>
                            <button
                                type="button"
                                class="secondary"
                                @click="saveScriptToLibrary"
                            >
                                将节点存到节点库
                            </button>
                            <WorkflowScriptValues
                                v-if="valuesDialog"
                                v-model:open="valuesDialog"
                                v-model="selectedStep.values"
                                :sources="valueSources"
                                :used-outputs="usedOutputs"
                            />
                            <WorkflowScriptFiles
                                v-model="selectedStep.files"
                                :sources="fileSources"
                                :output-locked="fileOutputUsed"
                            />
                        </template>
                        <WorkflowHttpFields
                            v-else-if="
                                selectedStep.kind === 'HTTP' ||
                                (selectedStep.kind === 'NOTIFY' &&
                                    selectedStep.action)
                            "
                            :key="selectedStep.id"
                            v-model="selectedStep.action"
                            :notification="selectedStep.kind === 'NOTIFY'"
                            :sources="valueSources"
                        />
                        <WorkflowNotificationFields
                            v-else-if="selectedStep.kind === 'NOTIFY'"
                            :key="selectedStep.id"
                            v-model="configuration.steps[selectedRunIndex]"
                        />
                        <WorkflowAcceptanceFields
                            v-else-if="
                                selectedStep.kind === 'DEVICE_ACCEPTANCE'
                            "
                            :key="selectedStep.id"
                            v-model="configuration.steps[selectedRunIndex]"
                            :steps="configuration.steps"
                        />
                        <template v-else-if="selectedStep.kind === 'APPROVAL'">
                            <WorkflowApprovalFields
                                :key="selectedStep.id"
                                v-model="configuration.steps[selectedRunIndex]"
                            />
                            <button
                                v-if="
                                    !selectedStep.settings?.approval ||
                                    selectedStep.settings.approval.mode ===
                                        'MANUAL'
                                "
                                type="button"
                                class="secondary"
                                @click="addApprovalNotification(selectedStep)"
                            >
                                添加待审批通知
                            </button>
                        </template>
                        <label v-else-if="selectedStep.kind === 'GATE'">
                            审批说明
                            <textarea
                                v-model.trim="selectedStep.value"
                                rows="3"
                                maxlength="500"
                                placeholder="填写审批人需要确认的内容"
                            />
                        </label>
                        <WorkflowCallFields
                            v-else-if="callKinds.has(selectedStep.kind)"
                            :key="selectedStep.id"
                            :kind="selectedStep.kind"
                            v-model="selectedStep.call"
                            :projects="
                                projects.filter(
                                    (item) =>
                                        item.source === 'WORKSPACE' &&
                                        item.id !== projectId,
                                )
                            "
                            :sources="valueSources"
                        />
                        <label v-else-if="selectedStep.kind === 'MERGE'">
                            汇合规则
                            <select v-model="selectedStep.value">
                                <option value="">
                                    等待各分支结束，至少一条匹配
                                </option>
                                <option value="ALL">全部分支匹配后继续</option>
                            </select>
                        </label>
                        <WorkflowDecisionFields
                            v-else-if="selectedStep.kind === 'IF'"
                            v-model="selectedStep.decision"
                            :sources="valueSources"
                        />
                        <template
                            v-else-if="selectedStep.kind === 'VERIFY_SPK'"
                        >
                            <p class="verification-hint">
                                检查 SPK 结构、摘要和 DSM
                                兼容性后，按项目策略执行自动验收。验收失败会阻止后续步骤，非必测项未覆盖时可继续。需要在群晖上安装测试时，请添加实机验收节点。
                            </p>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy || dirty"
                                @click="openAcceptance(projectId)"
                            >
                                查看自动验收策略与报告
                            </button>
                            <button
                                v-if="followingApproval"
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="insertAcceptance"
                            >
                                在审批前插入实机验收
                            </button>
                            <label
                                >校验目标
                                <select v-model="verificationTarget">
                                    <option :value="null">
                                        {{
                                            legacyVerificationIds.has(
                                                selectedStep.id,
                                            )
                                                ? "旧修订 · " + legacyModel
                                                : "请选择校验目标"
                                        }}
                                    </option>
                                    <option
                                        v-for="profile in defaultTarget?.profiles"
                                        :key="
                                            profile.model +
                                            '@' +
                                            profile.firmware
                                        "
                                        :value="
                                            profile.model +
                                            '@' +
                                            profile.firmware
                                        "
                                    >
                                        {{ profile.model }} · DSM
                                        {{ profile.firmware }}
                                    </option>
                                    <option value="model">指定群晖机型</option>
                                    <option value="chip">其他芯片或架构</option>
                                    <option
                                        v-if="legacyArch"
                                        :value="legacyArch"
                                    >
                                        {{ legacyModel }}（{{ legacyArch }}）
                                    </option>
                                    <option value="x86_64">通用 x86_64</option>
                                    <option value="armv8">通用 ARMv8</option>
                                </select>
                                <small class="verification-hint">
                                    <template
                                        v-if="verificationTarget === 'model'"
                                    >
                                        填写 DSM
                                        的完整机型标识（unique），同时检查机型限制和架构。选取已同步机型会填入当前清单值，保存后不会随心跳变动。
                                    </template>
                                    <template v-else-if="!verificationTarget">
                                        <span
                                            v-if="
                                                !defaultTarget?.profiles?.length
                                            "
                                            >暂无已同步的有效机型，请指定机型或架构。</span
                                        >
                                        <span
                                            v-else-if="
                                                defaultTarget.profiles.length >
                                                1
                                            "
                                            >有多个机型或 DSM
                                            版本，请选择目标。</span
                                        >
                                        <span
                                            v-if="
                                                legacyVerificationIds.has(
                                                    selectedStep.id,
                                                )
                                            "
                                            >旧修订未指定校验目标，继续按
                                            {{ legacyModel }} 校验。</span
                                        >
                                        <span v-else
                                            >新建独立校验节点必须选择目标。多架构循环沿用本轮架构。</span
                                        >
                                    </template>
                                    <template
                                        v-else-if="
                                            verificationTarget === legacyArch
                                        "
                                    >
                                        同时检查套件是否允许在
                                        {{ legacyModel }} 上安装。
                                    </template>
                                    <template v-else>
                                        检查架构和 DSM
                                        版本。套件有限定或排除机型时，请指定机型。
                                    </template>
                                </small>
                            </label>
                            <label v-if="verificationTarget === 'model'">
                                群晖机型标识
                                <input
                                    :value="
                                        selectedStep.settings?.checks
                                            ?.targetModel ?? ''
                                    "
                                    required
                                    maxlength="114"
                                    placeholder="例如 synology_r1000_923+"
                                    @input="editTargetModel"
                                />
                                <small
                                    v-if="selectedStep.targetArchitecture"
                                    class="verification-hint"
                                    >识别到的架构为
                                    {{ selectedStep.targetArchitecture }}</small
                                >
                                <small v-else class="verification-hint"
                                    >格式为 synology_芯片代号_型号。可在 DSM 的
                                    /etc.defaults/synoinfo.conf 中查看
                                    unique。</small
                                >
                            </label>
                            <label v-else-if="verificationTarget === 'chip'">
                                目标芯片或架构
                                <input
                                    v-model.trim="
                                        selectedStep.targetArchitecture
                                    "
                                    required
                                    maxlength="40"
                                    placeholder="例如 rtd1619b"
                                />
                            </label>
                            <label
                                >目标 DSM 版本
                                <input
                                    v-model.trim="selectedStep.value"
                                    placeholder="例如 7.4-90080"
                                />
                            </label>
                            <label
                                >预期套件 ID（可选）
                                <input
                                    :value="
                                        selectedStep.settings?.checks
                                            ?.packageId ?? ''
                                    "
                                    maxlength="128"
                                    @input="
                                        editVerification('packageId', $event)
                                    "
                                />
                            </label>
                            <label
                                >预期 SHA-256（可选）
                                <input
                                    :value="
                                        selectedStep.settings?.checks?.sha256 ??
                                        ''
                                    "
                                    maxlength="64"
                                    @input="editVerification('sha256', $event)"
                                />
                            </label>
                        </template>
                        <label
                            v-else-if="selectedStep.kind === 'CHECK_PACKAGE'"
                        >
                            预期套件标识
                            <input
                                v-model.trim="selectedStep.value"
                                maxlength="128"
                                placeholder="填写套件 ID"
                            />
                        </label>
                        <p v-else-if="selectedStep.kind === 'IMPORT_SPK'">
                            入库时关联发行版、Git 提交和附件 SHA-256。
                        </p>
                        <p v-else-if="selectedStep.kind === 'DISCOVER_SPK'">
                            解析页面里的普通下载链接。把输出 URL
                            绑定到「下载直链
                            SPK」节点，摘要由发行方清单或已核准的值提供。
                        </p>
                        <p v-else>审批通过后将此安装包发布到套件目录。</p>
                    </div>
                    <button
                        type="button"
                        class="secondary remove-node"
                        @click="removeNode(selectedStep.id)"
                    >
                        移除节点
                    </button>
                </template>
                <p v-else>选择画布上的节点以编辑参数。</p>
            </div>
        </div>
        <AdminFormDialog
            v-if="loopCall && loopPreviewOpen"
            v-model="loopPreviewOpen"
            title="循环执行路径"
            wide
        >
            <div class="loop-preview">
                <WorkflowGraph
                    nested
                    :editable="false"
                    :steps="loopCall.steps ?? []"
                    active=""
                    :return-link="loopReturnLink"
                    :labels="nodeTypes"
                    :status="() => ''"
                />
            </div>
        </AdminFormDialog>
        <section
            v-if="recipeNode"
            v-show="recipeOpen"
            class="recipe-workspace"
            aria-label="构建子画布"
        >
            <header class="recipe-path">
                <span class="recipe-path-label">主画布</span>
                <div class="recipe-path-flow">
                    <span v-if="recipeParents.length" class="recipe-path-step">
                        {{
                            recipeParents
                                .map(
                                    (step) =>
                                        step.name || nodeTypes[step.kind].name,
                                )
                                .join("、")
                        }}
                    </span>
                    <span
                        v-if="recipeParents.length"
                        aria-hidden="true"
                        class="recipe-path-arrow"
                        >⟶</span
                    >
                    <button
                        type="button"
                        class="secondary recipe-path-step"
                        :aria-pressed="recipeView === 'steps'"
                        @click="recipeView = 'steps'"
                    >
                        构建与测试
                    </button>
                    <span
                        v-if="recipeNode.kind === 'BUILD_SPK'"
                        aria-hidden="true"
                        class="recipe-path-arrow"
                        >⟶</span
                    >
                    <button
                        v-if="recipeNode.kind === 'BUILD_SPK'"
                        type="button"
                        class="secondary recipe-path-step"
                        :aria-pressed="recipeView === 'package'"
                        @click="openBuildPackage(recipeNode.id)"
                    >
                        生成 SPK
                    </button>
                    <span
                        v-if="recipeSuccessors.length"
                        aria-hidden="true"
                        class="recipe-path-arrow"
                        >⟶</span
                    >
                    <span
                        v-if="recipeSuccessors.length"
                        class="recipe-path-step"
                    >
                        {{
                            recipeSuccessors
                                .map(
                                    (step) =>
                                        step.name || nodeTypes[step.kind].name,
                                )
                                .join("、")
                        }}
                    </span>
                </div>
                <button type="button" class="secondary" @click="closeRecipe">
                    收起子流程
                </button>
            </header>
            <Teleport
                :to="recipeInspectorTarget || 'body'"
                :disabled="!activePackageInspector || !recipeInspectorTarget"
            >
                <BuildTaskPanel
                    :key="recipeNode.id"
                    mode="submit"
                    embedded
                    :compact="activePackageInspector"
                    :application-only="recipeNode.kind === 'BUILD_APPLICATION'"
                    :embedded-view="recipeView"
                    :initial-project-id="projectId"
                    :initial-revision-id="recipeNode.value"
                    @revision-approved="useApprovedRecipe"
                    @editor-view="updateRecipeView"
                />
            </Teleport>
        </section>
        <AdminFormDialog
            v-model="nodeDialog"
            wide
            :title="templateDraft?.id ? '编辑自定义节点' : '新建自定义节点'"
            :busy="libraryBusy"
        >
            <form
                v-if="templateDraft"
                class="node-template-form"
                @submit.prevent="changeNodeLibrary(false)"
            >
                <label
                    >节点名称
                    <input
                        v-model.trim="templateDraft.name"
                        required
                        maxlength="80"
                    />
                </label>
                <WorkflowScriptFields
                    v-model="templateDraft.script"
                    :disabled="libraryBusy"
                    :project-id="projectId"
                    :context="{ nodeName: templateDraft.name }"
                />
                <WorkflowOnboardingFields
                    v-model="templateDraft.onboarding"
                    :has-ports="templateHasPorts"
                    :work-directory="templateDraft.script.workDirectory"
                    :disabled="libraryBusy"
                />
                <template v-if="!templateDraft.onboarding">
                    <button
                        type="button"
                        class="secondary"
                        :disabled="libraryBusy"
                        @click="templatePortsDialog = true"
                    >
                        配置值端口
                        <span v-if="templateDraft.values">
                            · {{ templateDraft.values.inputs.length }} 入 /
                            {{ templateDraft.values.outputs.length }} 出
                        </span>
                    </button>
                    <WorkflowScriptFiles
                        v-model="templateDraft.files"
                        :sources="[]"
                        :output-locked="false"
                        template
                    />
                </template>
                <p class="node-template-note" v-if="templateDraft.id">
                    修改节点库的定义后，新拖入的节点会使用更新后的配置。
                </p>
                <p v-if="libraryError" class="error" role="alert">
                    {{ libraryError }}
                </p>
                <div class="workflow-actions">
                    <button type="submit" :disabled="libraryBusy">
                        保存到节点库
                    </button>
                    <button
                        v-if="templateDraft.id"
                        type="button"
                        class="secondary remove-node"
                        :disabled="libraryBusy"
                        @click="changeNodeLibrary(true)"
                    >
                        从节点库删除
                    </button>
                </div>
            </form>
        </AdminFormDialog>
        <WorkflowScriptValues
            v-if="nodeDialog && templatePortsDialog && templateDraft"
            v-model:open="templatePortsDialog"
            v-model="templateDraft.values"
            :sources="[]"
            :used-outputs="[]"
            template
        />
        <AdminFormDialog v-model="scriptDialog" title="编辑节点脚本" wide>
            <form
                v-if="scriptDraft"
                class="node-template-form"
                @submit.prevent="applyScript"
            >
                <WorkflowScriptFields
                    v-model="scriptDraft"
                    :project-id="projectId"
                    :context="{
                        nodeName: selectedStep?.name,
                        inputs: selectedStep?.values?.inputs.map(
                            ({ name, type }) => ({
                                name,
                                type,
                            }),
                        ),
                        outputs: selectedStep?.values?.outputs,
                        files: selectedStep?.files,
                    }"
                />
                <div class="workflow-actions">
                    <button type="submit">应用到节点</button>
                </div>
            </form>
        </AdminFormDialog>
        <AdminFormDialog
            v-model="failureNotificationsOpen"
            title="失败通知设置"
        >
            <WorkflowFailureNotifications
                v-if="failureNotificationsOpen"
                :project-id="projectId"
                @saved="
                    failureNotificationsOpen = false;
                    notice = '失败通知设置已保存。';
                "
            />
        </AdminFormDialog>
        <WorkflowWebhookDialog
            v-model="webhookDialog"
            :project-id="projectId"
        />
        <section
            v-if="configuration"
            v-show="!recipeOpen"
            class="workflow-history"
        >
            <div class="section-head">
                <h3>运行记录</h3>
                <RefreshInterval v-if="!selectedRun" v-model="interval" />
            </div>
            <WorkflowNotificationDeliveryLog
                v-if="selectedRun"
                :key="selectedRun.id"
                :project="projectId"
                :run="selectedRun.id"
                :state="selectedRun.state"
                :refresh-seconds="interval"
                :changed="historyChanged"
            />
            <p v-if="historyError" class="error" role="status">
                {{ historyError }}
            </p>
            <WorkflowRunHistory
                :key="projectId"
                :project-id="projectId"
                :labels="labels"
                :refresh-seconds="recipeOpen ? 0 : interval"
                :busy="busy"
                :changed="historyChanged"
                deletable
                @track="openRelatedRun($event.id)"
                @remove="deleteFinishedRun"
            />
        </section>
    </section>
</template>

<style scoped>
.workflow {
    container-type: inline-size;
}
.loop-preview {
    height: min(62vh, 540px);
    min-height: 260px;
}
.inspector-tabs {
    display: flex;
    gap: 16px;
    border-bottom: 1px solid #d4deea;
    margin-bottom: 8px;
}
.inspector-tabs .secondary {
    min-height: 36px;
    padding: 6px 8px 9px 0;
    border: 0;
    border-bottom: 2px solid transparent;
    border-radius: 0;
    background: transparent;
    color: #536980;
    font-weight: 500;
}
.inspector-tabs button[aria-pressed="true"] {
    border-bottom-color: #087e73;
    color: #087e73;
}
.inspector-fields {
    display: grid;
    gap: 12px;
}
.verification-hint {
    margin: 0;
    color: #526975;
    font-size: 13px;
    line-height: 1.5;
}
.recipe-workspace {
    display: grid;
    gap: 18px;
}
.recipe-path {
    justify-content: space-between;
    flex-wrap: wrap;
    align-items: center;
    gap: 12px 18px;
    padding: 16px 18px;
    border: 1px solid #d4deea;
    border-radius: 10px;
    background: #fff;
}
.recipe-path-label,
.recipe-path-arrow {
    color: #658493;
}
.recipe-path-flow {
    flex: 1 1 auto;
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    align-items: center;
}
.recipe-path-step {
    max-width: 32ch;
    padding: 12px 14px;
    border: 1px solid #d4deea;
    border-radius: 8px;
    background: #f5f7fa;
    color: #182b3d;
    font-size: 0.91rem;
    overflow-wrap: anywhere;
}
.recipe-path-step[aria-pressed="true"] {
    background: #e7f4f2;
    border-color: #087e73;
    color: #096d65;
}
.workflow-header h2 {
    color: #182b3d;
    font-size: clamp(1.4rem, 2.55vw, 2rem);
    font-weight: 520;
    line-height: 1.2;
}
.workflow-header,
.workflow-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px;
}
.workflow-header {
    justify-content: space-between;
    margin: 0 0 20px;
}
.completion {
    margin-bottom: 16px;
    color: #526675;
    font-size: 14px;
}
.workflow-title {
    display: grid;
    gap: 6px;
}
.workflow-header h2 {
    margin: 0;
}
.workflow-title .back {
    justify-self: start;
    min-height: 26px;
    padding: 2px 0;
    background: transparent;
    border: 0;
    color: #536980;
    font-size: 0.79rem;
}
.toolbar-menu {
    position: relative;
}
.toolbar-menu summary {
    display: flex;
    align-items: center;
    min-height: 38px;
    padding: 8px 12px;
    border: 1px solid #d4deea;
    border-radius: 8px;
    background: #fff;
    color: #203449;
    cursor: pointer;
    list-style: none;
}
.toolbar-menu summary::after {
    content: "▾";
    margin-inline-start: 8px;
    color: #678298;
}
.toolbar-options {
    position: absolute;
    z-index: 7;
    inset-inline-end: 0;
    top: calc(100% + 6px);
    display: grid;
    gap: 6px;
    min-width: 9.5rem;
    max-width: min(18rem, 78vw);
    padding: 8px;
    border: 1px solid #d4deea;
    border-radius: 8px;
    background: #fff;
    box-shadow: 0 8px 20px #182b3d24;
}
.toolbar-options button {
    justify-content: start;
    white-space: nowrap;
}
.template-control {
    width: 14rem;
}

.workflow-layout {
    --workflow-panel-height: clamp(438px, 76vh, 860px);
    --workflow-inspector-default: 380px;
    --workflow-inspector-max: min(840px, 64cqi);
    background: #fff;
    display: grid;
    grid-template-columns: minmax(0, 1fr) 10px clamp(
            260px,
            var(--workflow-inspector-width, var(--workflow-inspector-default)),
            var(--workflow-inspector-max)
        );
    border: 1px solid #d4deea;
    border-radius: 12px;
    overflow: hidden;
}
.workflow-layout.tracing {
    --workflow-inspector-default: clamp(380px, 54cqi, 840px);
}
.tracing .workflow-properties {
    padding: 14px;
    gap: 8px;
    grid-template-columns: minmax(0, 1fr);
}
.tracing .workflow-properties > h3 {
    font-size: 1rem;
    overflow-wrap: anywhere;
}
.workflow-layout.editing {
    --workflow-inspector-default: 324px;
    --workflow-inspector-max: min(840px, 55cqi);
    grid-template-columns: minmax(10rem, 16%) minmax(0, 1fr) 10px clamp(
            260px,
            var(--workflow-inspector-width, var(--workflow-inspector-default)),
            var(--workflow-inspector-max)
        );
}
.workflow-layout > :is(.node-library, .workflow-canvas, .workflow-properties) {
    box-sizing: border-box;
    height: var(--workflow-panel-height);
}
.workflow-canvas {
    min-width: 0;
}
.workflow-splitter {
    display: grid;
    place-items: center;
    cursor: col-resize;
    touch-action: none;
    background: #edf3f6;
    border-left: 1px solid #d4deea;
}
.workflow-splitter::after {
    content: "";
    width: 3px;
    height: 32px;
    border-radius: 4px;
    background: #8aabae;
}
.workflow-splitter:is(:hover, :focus-visible) {
    background: #d8edef;
    outline: 2px solid #187f7c;
    outline-offset: -2px;
}
.node-dependencies {
    min-inline-size: 0;
    margin: 0;
    padding: 8px 12px;
    border: 1px solid #c9dada;
    border-radius: 8px;
}
.dependency-row + .dependency-row {
    margin-top: 7px;
}
.dependency-row select {
    margin-top: 5px;
    font-size: 0.85rem;
}
.node-template-form,
.node-template-form label {
    display: grid;
    gap: 8px;
}
.node-template-form {
    gap: 14px;
}
.node-template-note {
    margin: 0;
    color: #506970;
}
.workflow-properties {
    display: grid;
    align-content: start;
    gap: 12px;
    min-width: 0;
    overflow: auto;
    padding: 20px;
}
.workflow-properties :is(h3, p) {
    margin: 0;
}
.workflow-properties > h3 {
    font-size: 1.24rem;
    line-height: 1.25;
    font-weight: 520;
    color: #1d3044;
}
.workflow-properties label {
    display: grid;
    gap: 6px;
}
.workflow-properties .schedule-switch {
    display: flex;
    align-items: center;
    gap: 8px;
}
div.node-run-information,
.node-run-information[open] {
    display: grid;
    min-width: 0;
    gap: 10px;
}
details.node-run-information {
    padding: 8px 10px;
    border: 1px solid #d4e3e7;
    border-radius: 7px;
    background: #f7fafb;
    font-size: 0.85rem;
}
details.node-run-information > summary {
    cursor: pointer;
    font-weight: 600;
}
.node-fields {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    gap: 6px 10px;
    margin: 0;
    font-size: 0.85rem;
}
.node-fields dd {
    margin: 0;
}
.source-line {
    overflow-wrap: anywhere;
}
.node-heading {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 7px 12px;
    color: #506879;
    font-size: 0.82rem;
}
.node-heading h3 {
    font-size: 1.03rem;
    overflow-wrap: anywhere;
    color: #193847;
}
.node-heading strong {
    padding: 3px 8px;
    border-radius: 5px;
    background: #e9eef1;
}
.node-heading [data-state="SUCCEEDED"] {
    color: #0a7047;
    background: #e2f6ec;
}
.node-heading [data-state="RUNNING"] {
    color: #13539f;
    background: #e3f0ff;
}
.node-heading [data-state="WAITING"],
.node-heading strong.rejected {
    color: #864804;
    background: #ffedce;
}
.node-heading [data-state="FAILED"] {
    color: #ad2638;
    background: #ffe3e6;
}
.node-heading button {
    margin-left: auto;
    padding: 5px 10px;
}
.node-message {
    overflow-wrap: anywhere;
    padding: 6px 10px;
    font-size: 0.87rem;
    background: #f0f5f8;
    color: #385368;
    border-left: 3px solid #8aabba;
}
.node-message.error {
    background: #fff1f2;
    color: #992334;
    border-left-color: #cf3a4a;
}
.node-run-information code {
    overflow-wrap: anywhere;
}
.workflow-output-panel {
    min-width: 0;
    border: 1px solid #a9cfd1;
    border-radius: 8px;
    background: #edf8f7;
}
.workflow-output-panel summary {
    cursor: pointer;
    padding: 10px 12px;
    color: #125955;
    font-weight: 700;
}
.workflow-output {
    --trace-height: 20rem;
    margin: 0 6px 6px;
}
.remove-node {
    color: #8d3636;
}
.package-profile-status {
    display: flex;
    align-items: baseline;
    flex-wrap: wrap;
    gap: 5px 12px;
    padding: 10px 12px;
    border: 1px solid #d4e5e5;
    border-radius: 8px;
    background: #f5faf9;
    font-size: 14px;
    color: #155f5d;
}
.package-profile-status span,
.package-profile-status small {
    font-size: 13px;
    line-height: 1.5;
    color: #526675;
}
.package-profile-status span {
    margin-left: auto;
}
.package-profile-status small {
    flex-basis: 100%;
}
.workflow-history {
    margin: 18px 0 0;
    padding: 14px 16px;
    background: #fff;
    border: 1px solid #d4deea;
    border-radius: 10px;
}
.workflow-history h3 {
    font-weight: 540;
}
.workflow-layout.trace-list {
    grid-template-columns: clamp(255px, 25cqi, 330px) minmax(0, 1fr);
}
.workflow-layout.trace-list > .workflow-properties {
    height: auto;
    overflow: visible;
    min-height: 24rem;
    gap: 12px;
    padding: 16px;
}
@container (max-width:850px) {
    .workflow-layout.trace-list {
        grid-template-columns: minmax(0, 1fr);
    }
    .workflow-layout.trace-list > .workflow-properties {
        padding: 12px;
    }
}
@container (max-width: 930px) {
    .workflow-layout.editing {
        grid-template-columns: minmax(8rem, 10rem) minmax(0, 1fr);
    }
    .workflow-layout.editing .workflow-splitter {
        display: none;
    }
    .workflow-layout.editing .workflow-properties {
        grid-column: 1 / -1;
        height: auto;
        border-left: 0;
        border-top: 1px solid #d4e0e1;
    }
}
@container (max-width: 930px) {
    .workflow-layout.tracing:not(.trace-list),
    .workflow-layout.verifying {
        grid-template-columns: minmax(0, 1fr);
    }
    .tracing .workflow-splitter,
    .verifying .workflow-splitter {
        display: none;
    }
    .tracing > .workflow-canvas,
    .verifying > .workflow-canvas {
        height: clamp(150px, 23vh, 230px);
    }
    .tracing > .workflow-properties,
    .verifying > .workflow-properties {
        height: auto;
        border-top: 1px solid #d4deea;
        border-left: 0;
    }
}
@container (max-width: 680px) {
    .workflow-layout,
    .workflow-layout.editing {
        grid-template-columns: 1fr;
    }
    .workflow-splitter {
        display: none;
    }
    .workflow-layout.editing .node-library :deep(ul) {
        grid-template-columns: repeat(auto-fit, minmax(8rem, 1fr));
    }
    .workflow-layout > .node-library {
        height: auto;
        max-height: 16rem;
    }
    .workflow-properties {
        height: auto;
        border-left: 0;
        border-top: 1px solid #d4e0e1;
    }
}
</style>
