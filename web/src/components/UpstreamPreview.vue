<script setup lang="ts">
import ContextActionMenu from "./ContextActionMenu.vue";
import ProjectAutomation from "./ProjectAutomation.vue";
import MonitorBatch from "./MonitorBatch.vue";
import OnboardingReview from "./OnboardingReview.vue";
import { onboardingReview, type ReviewSource } from "../utils/onboardingReview";
import UpstreamSpkPattern from "./UpstreamSpkPattern.vue";
import ContainerInsights from "./ContainerInsights.vue";
import type { ToolRequirement } from "../api/toolchainResolution";
import type { TargetArchitecture } from "../utils/targetProfile";
import type { ContainerInsight } from "../utils/containerRecipes";
import PlatformDateTime from "./PlatformDateTime.vue";
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatDateTime } from "../utils/dateTime";
import { upstreamVersionChanges } from "../utils/upstreamChanges";
import { computed, onMounted, ref, watch } from "vue";
import { request } from "../api/request";
import {
    GITHUB_API_ORIGIN,
    listGitCredentials,
    type GitCredential,
} from "../api/gitCredentials";
import {
    analyzeCommit,
    deleteBuildProject,
    type BuildCandidate as Candidate,
    type ReleaseAsset as Asset,
    type ProjectPackageMetadata as PackageMetadata,
    type UpstreamProject as Project,
} from "../api/buildTasks";
import AdminFormDialog from "./AdminFormDialog.vue";
import AdminPagination from "./AdminPagination.vue";
import { requestPage, useAdminPage } from "../utils/adminPage";

const props = defineProps<{ initialProjectId?: string }>();
const emit = defineEmits<{
    imported: [];
    openProjectSection: [
        section:
            | "schedules"
            | "workflow"
            | "workflow-library"
            | "resource-fetch"
            | "auto-acceptance",
        projectId: string,
    ];
}>();

interface RepositoryAnalysis extends ReviewSource {
    commitSha: string;
    evidence: string[];
    templates: string[];
    buildLocations?: {
        workDirectory: string;
        templates: string[];
        tools?: ToolRequirement[];
        dependencies?: string[];
        entries?: string[];
        outputs?: string[];
        checks?: string[];
    }[];
    containerBuildFiles: string[];
    composeFiles: string[];
    containers?: ContainerInsight[];
    existingRecipe: boolean;
    nodeDependencies?: string[];
    mavenDependencies?: string[];
    pythonDependencies?: string[];
    unknowns: string[];
}

interface SavedAnalysis {
    analysis: RepositoryAnalysis | null;
    analyzedAt: string | null;
    attemptedAt: number;
    errorCode: string | null;
    errorMessage: string | null;
}

interface CheckFailure {
    id: string;
    errorCode: string;
    message: string;
    occurredAt: string;
}

const setupProject = ref<Project>();
const quickUrl = ref("");
const quickBusy = ref(false);
const quick = ref(false);
const setupMinute = ref<number>();
type SetupMode = "auto" | "source" | "release";
type SourceArchitecture = "auto" | TargetArchitecture;
const quickMode = ref<SetupMode>("auto");
const setupMode = ref<SetupMode>("auto");
const quickArchitecture = ref<SourceArchitecture>("auto");
const setupArchitecture = ref<SourceArchitecture>("auto");
const sourceTrigger = ref<"LATEST_TAG" | "BRANCH" | "RELEASE">("LATEST_TAG");
const tagFilter = ref("");
const branchFilter = ref("");
const quickFallback = ref("");
const checkMinute = ref(0);

const forgePath = "/api/admin/upstream/forges";
const forgeLabels = {
    GITHUB: "GitHub",
    GITLAB: "GitLab",
    GITEE: "Gitee",
    FORGEJO: "Forgejo",
    GIT: "通用 Git",
} as const;
type Protocol = keyof typeof forgeLabels;
type Forge = { origin: string; provider: Protocol; revision: number };
const forges = ref<Forge[]>([]);
const draftProviders = ref<Record<string, Protocol>>({});
const forgeBusy = ref(false);
const forgeNotice = ref("");

async function loadForges() {
    forgeBusy.value = true;
    forgeNotice.value = "";
    try {
        forges.value = (await request<Forge[]>(forgePath)) ?? [];
        draftProviders.value = Object.fromEntries(
            forges.value.map((item) => [item.origin, item.provider]),
        );
    } catch (e) {
        forgeNotice.value = e instanceof Error ? e.message : "读取来源协议失败";
    } finally {
        forgeBusy.value = false;
    }
}

async function saveForge(item: Forge) {
    const provider = draftProviders.value[item.origin];
    if (forgeBusy.value || !provider || provider === item.provider) return;
    forgeBusy.value = true;
    forgeNotice.value = "";
    try {
        const saved = await request<Forge>(forgePath, {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ ...item, provider }),
        });
        if (!saved) throw new Error("未能保存来源协议");
        forges.value = forges.value.map((current) =>
            current.origin === saved.origin ? saved : current,
        );
        if (saved.origin === repositoryOrigin.value) candidate.value = null;
        forgeNotice.value =
            "已保存 " + saved.origin + " 的协议。请重新检测已有项目。";
    } catch (e) {
        forgeNotice.value = e instanceof Error ? e.message : "保存来源协议失败";
    } finally {
        forgeBusy.value = false;
    }
}

function protocolOf(origin: string) {
    return (
        forges.value.find((item) => item.origin === origin)?.provider ??
        (origin === "https://github.com" ? "GITHUB" : undefined)
    );
}

function repositoryUrl(url: string) {
    return url
        .trim()
        .replace(/^https:\/\/github\.com\//i, "https://github.com/")
        .replace(/\/+$/, "")
        .replace(/\.git$/i, "");
}

function openAutomation(
    project: Project,
    mode: SetupMode = "auto",
    architecture: SourceArchitecture = "auto",
) {
    setupMode.value = mode;
    setupArchitecture.value = architecture;
    quick.value = false;
    setupMinute.value = undefined;
    projectNotice.value = "";
    setupProject.value = project;
}

function editAcceptance() {
    if (!setupProject.value) return;
    const id = setupProject.value.id;
    closeAutomation();
    openProjectSection("auto-acceptance", id);
}

function editWorkflow() {
    if (!setupProject.value) return;
    const id = setupProject.value.id;
    closeAutomation();
    openProjectSection("workflow", id);
}

async function connectRepository() {
    if (quickBusy.value || setupProject.value) return;
    quickBusy.value = true;
    projectNotice.value = "";
    try {
        const identity = repositoryUrl(quickUrl.value);
        const repo = identity.startsWith("https://github.com/")
            ? identity
            : quickUrl.value.trim().replace(/\/+$/, "");
        const mode = quickMode.value;
        const architecture =
            mode === "release" ? "auto" : quickArchitecture.value;
        const match =
            /^https:\/\/[a-zA-Z0-9.-]+(?::[0-9]{1,5})?\/(?:(?:[a-zA-Z0-9_.-]+\/)*([a-zA-Z0-9_][a-zA-Z0-9_.-]*)\/)?([a-zA-Z0-9_][a-zA-Z0-9_.-]{0,109})$/.exec(
                identity,
            );
        if (!match) throw new Error("请填写公开 Git 仓库的完整 HTTPS 地址。");
        const origin = new URL(repo).origin;
        const generic = protocolOf(origin) === "GIT";
        if (!generic && !match[1])
            throw new Error(
                "请填写包含组织和仓库名的 HTTPS 地址。只有已授权的通用 Git 支持单层路径。",
            );
        if (mode === "release" && generic)
            throw new Error(
                "通用 Git 只提供标签和分支。如站点支持发行 API，请先选择对应的来源协议。",
            );
        const path = "/api/admin/upstream/projects";
        const saved = await request<Project[]>(path);
        if (!saved) throw new Error("读取已保存的项目失败。");
        const existing = saved.filter((p) =>
            origin === "https://github.com"
                ? repositoryUrl(p.repository).toLowerCase() ===
                  repo.toLowerCase()
                : repositoryUrl(p.repository) === identity,
        );
        if (existing.length > 1)
            throw new Error(
                "该仓库已关联多个项目，请在目标项目行点击「接入设置」。",
            );
        if (existing.length)
            return openAutomation(existing[0], mode, architecture);
        if (
            mode !== "auto" &&
            (!Number.isInteger(checkMinute.value) ||
                checkMinute.value < 0 ||
                checkMinute.value > 59)
        )
            throw new Error("请填写 0 到 59 之间的检查分钟数。");
        let source: string =
            mode === "source"
                ? sourceTrigger.value
                : generic
                  ? "LATEST_TAG"
                  : "RELEASE";
        const prefix = mode === "auto" ? "" : tagFilter.value.trim();
        let refName =
            source === "BRANCH"
                ? branchFilter.value.trim()
                : source === "LATEST_TAG"
                  ? prefix
                  : "";
        if (source === "BRANCH" && !refName)
            throw new Error("请指定要构建的分支。");
        const releaseTagPrefix = source === "RELEASE" ? prefix : "";
        async function probe(kind: string) {
            const params = new URLSearchParams({
                repository: repo,
                source: kind,
            });
            if (refName) params.set("ref", refName);
            if (releaseTagPrefix)
                params.set("releaseTagPrefix", releaseTagPrefix);
            return request<Candidate>(
                "/api/admin/upstream/preview?" + params.toString(),
            );
        }
        const first = await probe(source);
        if (source === "RELEASE" && first?.source === "TAG") {
            if (mode === "release")
                throw new Error(
                    "该来源只提供 Git 标签，无法获取 Release 成品。",
                );
            source = "LATEST_TAG";
            refName = prefix;
        }
        if (!first?.commitSha) {
            if (mode !== "auto")
                throw new Error("未发现符合条件的版本，请核对仓库和版本来源。");
            const tag =
                source === "LATEST_TAG" || first?.source === "TAG"
                    ? first
                    : await probe("LATEST_TAG");
            source = "LATEST_TAG";
            if (!tag?.commitSha) {
                let latest = await probe("DEFAULT_BRANCH");
                if (!latest?.commitSha || !latest.ref) {
                    refName = quickFallback.value.trim();
                    if (!refName)
                        throw new Error(
                            "未发现发行版、稳定标签或远端默认分支。请填写备用分支后重新接入。",
                        );
                    latest = await probe("BRANCH");
                    if (!latest?.commitSha || latest.ref !== refName)
                        throw new Error(
                            "未能确认备用分支，请核对分支名和访问权限。",
                        );
                }
                if (latest.source !== "BRANCH")
                    throw new Error("未能确认分支来源，请重新预览。");
                source = latest.source;
                refName = latest.ref;
            }
        }
        const project = await request<Project>(path, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                name: match[2],
                repository: repo,
                source,
                refName,
                releaseTagPrefix,
                releaseAssetSuffix: "",
                deploymentPolicy: "NATIVE_PREFERRED",
                packageMetadata: {
                    ...emptyPackageMetadata(),
                    developer: match[1] ?? "",
                    developerUrl: repo,
                },
            }),
        });
        if (!project?.id) throw new Error("项目创建失败。");
        quick.value = mode === "auto";
        setupMode.value = mode;
        setupArchitecture.value = architecture;
        setupMinute.value = mode === "auto" ? undefined : checkMinute.value;
        setupProject.value = project;
        quickUrl.value = "";
        quickArchitecture.value = "auto";
        tagFilter.value = "";
        branchFilter.value = "";
        quickFallback.value = "";
        await loadProjectPage();
    } catch (e) {
        projectNotice.value = e instanceof Error ? e.message : "接入失败";
    } finally {
        quickBusy.value = false;
    }
}
function closeAutomation() {
    setupProject.value = undefined;
    quick.value = false;
    setupMinute.value = undefined;
}
function automationSaved(manual: boolean) {
    projectNotice.value =
        setupProject.value?.name +
        (manual
            ? " 已启用定时检查和人工审批，首次运行已入队。"
            : " 已启用定时检查和自动发布，首次运行已入队。");
    closeAutomation();
}
const failures = ref<CheckFailure[]>([]);
const failureHistoryError = ref("");

const changeLabels: Record<string, string> = {
    ...upstreamVersionChanges,
    FIRST_SEEN: "首次发现",
    UNCHANGED: "提交未变",
    REFERENCE_CHANGED: "来源或引用已变",
    BRANCH_REWRITTEN: "分支历史已改写",
    VERSION_DECREASED: "上游候选版本退回",
    RELEASE_ASSETS_CHANGED: "发行附件已变更",
    COMMIT_CHANGED: "提交已变",
    NO_CANDIDATE: "未发现候选",
};

const projectKeyword = ref("");
const projectSource = ref("");
const projectPolicy = ref("");
const {
    data: projectPage,
    busy: projectsLoading,
    error: projectsError,
    page: projectPageNumber,
    pageSize: projectPageSize,
    pageCount: projectPageCount,
    total: projectTotal,
    load: loadProjectPage,
    search: searchProjects,
} = useAdminPage(
    (page, filters) =>
        requestPage<Project>(
            "/api/admin/upstream/projects/page",
            page,
            filters,
        ),
    () => ({
        keyword: projectKeyword.value,
        source: projectSource.value,
        policy: projectPolicy.value,
        kind: "git",
    }),
);
const deletingProject = ref(false);
const projectNotice = ref("");
const projectMenu = ref<{
    project: Project;
    trigger: HTMLButtonElement;
    position: { x: number; y: number };
}>();
const projectActions = computed(() => [
    { id: "edit", title: "编辑项目" },
    { id: "resource-fetch", title: "源码与依赖获取" },
    {
        id: "delete",
        title: "删除项目",
        danger: true,
        disabled: deletingProject.value,
    },
    {
        id: "purge",
        title: "删除项目及历史",
        danger: true,
        disabled: deletingProject.value,
    },
]);
function openProjectMenu(event: MouseEvent, project: Project) {
    if (projectMenu.value?.project.id === project.id)
        return closeProjectMenu(true);
    const trigger = event.currentTarget as HTMLButtonElement;
    const box = trigger.getBoundingClientRect();
    projectMenu.value = {
        project,
        trigger,
        position: { x: box.left, y: box.bottom + 4 },
    };
}
function closeProjectMenu(restoreFocus: boolean) {
    if (restoreFocus) projectMenu.value?.trigger.focus();
    projectMenu.value = undefined;
}
function selectProjectAction(id: string) {
    const project = projectMenu.value?.project;
    closeProjectMenu(true);
    if (!project) return;
    if (id === "edit") return openProject(project);
    if (id === "resource-fetch") return openProjectSection(id, project.id);
    if (id === "delete" || id === "purge")
        return removeProject(project, id === "purge");
}
watch(projectPage, () => closeProjectMenu(false));

const editorOpen = ref(false);
const versionLabels: Record<string, string> = {
    RELEASE: "正式 Release",
    TAG: "指定 Tag",
    LATEST_TAG: "最高稳定 Tag",
    BRANCH: "指定分支",
    FALLBACK: "Release → Tag → 分支",
};
const policyLabels: Record<string, string> = {
    NATIVE_PREFERRED: "原生优先",
    NATIVE_ONLY: "必须原生",
    CONTAINER_ALLOWED: "允许容器",
};
const selectedId = ref("");
const name = ref("");
const repository = ref("");
const source = ref("RELEASE");
const gitRef = ref("");
const releasePrefix = ref("");
const credentialChoice = ref("");
const githubCredentialId = computed(() =>
    credentialChoice.value.startsWith("api:")
        ? credentialChoice.value.slice(4)
        : "",
);
const credentialId = computed(() =>
    githubCredentialId.value ? "" : credentialChoice.value,
);
const credentials = ref<GitCredential[]>([]);
const credentialError = ref("");
const repositoryOrigin = computed(() => {
    try {
        const url = new URL(repository.value.trim());
        return url.protocol === "https:" ? url.origin : "";
    } catch {
        return "";
    }
});
const githubRepository = computed(
    () => repositoryOrigin.value === "https://github.com",
);
const defaultApi = computed(() =>
    credentials.value.find(
        (c) => c.origin === GITHUB_API_ORIGIN && c.githubApiBound,
    ),
);
const gitCredentials = computed(() =>
    credentials.value.filter((c) => c.origin !== GITHUB_API_ORIGIN),
);
const apiCredentials = computed(() =>
    credentials.value.filter((c) => c.origin === GITHUB_API_ORIGIN),
);
const selectedCredential = computed(() =>
    credentials.value.find(
        (credential) =>
            credential.id === (githubCredentialId.value || credentialId.value),
    ),
);
const invalidCredential = computed(
    () =>
        !!credentialChoice.value &&
        (!selectedCredential.value ||
            !selectedCredential.value.enabled ||
            (githubCredentialId.value
                ? !githubRepository.value ||
                  selectedCredential.value.origin !== GITHUB_API_ORIGIN
                : !!repositoryOrigin.value &&
                  selectedCredential.value.origin !== repositoryOrigin.value)),
);
const useGitHubRelease = computed(
    () =>
        !credentialId.value &&
        (!repository.value.trim() ||
            repository.value.trim().startsWith("https://github.com/")),
);

const nativeRelease = computed(() => {
    const protocol = protocolOf(repositoryOrigin.value);
    return (
        useGitHubRelease.value ||
        (!credentialId.value && !!protocol && protocol !== "GIT")
    );
});
const fallbackBranch = ref("");
const deploymentPolicy = ref("NATIVE_PREFERRED");
const includePrereleases = ref(false);
const releaseAssetSuffix = ref("");
const packageMetadata = ref<PackageMetadata>(emptyPackageMetadata());
const iconInput = ref<HTMLInputElement | null>(null);
const iconError = ref("");
const readingIcon = ref(false);
let iconRevision = 0;
const iconPreview = computed(() => {
    const upload = packageMetadata.value.iconUpload;
    if (!upload) return "";
    const mime = upload.startsWith("/9j/") ? "image/jpeg" : "image/png";
    return "data:" + mime + ";base64," + upload;
});

function emptyPackageMetadata(): PackageMetadata {
    return {
        developer: "",
        developerUrl: "",
        publisher: "",
        iconPath: "",
        iconUpload: "",
    };
}

function resetIconInput() {
    iconRevision++;
    readingIcon.value = false;
    iconError.value = "";
    if (iconInput.value) iconInput.value.value = "";
}

function removeIcon() {
    resetIconInput();
    packageMetadata.value.iconUpload = "";
}

async function uploadIcon(event: Event) {
    const input = event.currentTarget as HTMLInputElement;
    const file = input.files?.[0];
    resetIconInput();
    if (!file) return;
    if (
        file.size === 0 ||
        file.size > 256 * 1024 ||
        !["image/png", "image/jpeg"].includes(file.type)
    ) {
        iconError.value = "请选择不超过 256 KiB 的 PNG 或 JPEG 图标。";
        return;
    }
    const revision = iconRevision;
    readingIcon.value = true;
    try {
        const data = await new Promise<string>((resolve, reject) => {
            const reader = new FileReader();
            reader.onload = () => resolve(String(reader.result));
            reader.onerror = () => reject(reader.error);
            reader.readAsDataURL(file);
        });
        if (revision === iconRevision) {
            packageMetadata.value.iconUpload = data.slice(
                data.indexOf(",") + 1,
            );
        }
    } catch {
        if (revision === iconRevision) iconError.value = "无法读取图标文件。";
    } finally {
        if (revision === iconRevision) readingIcon.value = false;
    }
}
const supportsReleaseOptions = computed(
    () =>
        !!repositoryOrigin.value &&
        nativeRelease.value &&
        (source.value === "RELEASE" || source.value === "FALLBACK"),
);
const candidate = ref<Candidate | null>(null);
const analysis = ref<RepositoryAnalysis | null>(null);
const analysisError = ref("");
const savedAnalysis = ref<SavedAnalysis | null>();
let analysisGeneration = 0;
const detectedProjectId = ref("");
const importResult = ref("");
const releaseDependency = ref<{ name: string; sha256: string }>();
const busy = ref(false);
const error = ref("");

watch([selectedId, candidate], ([id, observed]) => {
    const generation = ++analysisGeneration;
    analysis.value = null;
    analysisError.value = "";
    savedAnalysis.value = null;
    releaseDependency.value = undefined;
    if (id && observed?.commitSha && observed.checkedAt) {
        void loadSavedAnalysis(id, observed.commitSha, generation);
    }
});

function analysisPath(id: string) {
    return (
        "/api/admin/upstream/projects/" + encodeURIComponent(id) + "/analysis"
    );
}

async function loadSavedAnalysis(
    id: string,
    commit: string,
    generation: number,
) {
    try {
        const query = new URLSearchParams({ commitSha: commit });
        const report = await request<SavedAnalysis>(
            analysisPath(id) + "?" + query,
        );
        if (generation !== analysisGeneration) return;
        savedAnalysis.value = report;
        if (report?.analysis) analysis.value = report.analysis;
        if (report?.errorMessage) {
            analysisError.value = report.errorMessage;
        }
    } catch (failure) {
        if (generation === analysisGeneration && !analysisError.value) {
            analysisError.value =
                failure instanceof Error
                    ? failure.message
                    : "无法读取已保存的分析。";
        }
    }
}

async function analyzeCandidate() {
    const id = selectedId.value;
    const commit = candidate.value?.commitSha;
    if (!id || !commit || busy.value) return;
    const generation = ++analysisGeneration;
    busy.value = true;
    analysisError.value = "";
    try {
        const report = await analyzeCommit<RepositoryAnalysis>(id, commit);
        if (generation === analysisGeneration) analysis.value = report;
    } catch (failure) {
        if (generation === analysisGeneration) {
            analysisError.value =
                failure instanceof Error ? failure.message : "无法分析此提交。";
        }
    } finally {
        await loadSavedAnalysis(id, commit, generation);
        busy.value = false;
    }
}

const releaseWithoutSpk = computed(() => {
    const result = candidate.value;
    return (
        result?.source === "RELEASE" &&
        result.commitSha &&
        (!result.checkedAt || result.change) &&
        !result.assets?.some((asset) =>
            asset.name.toLowerCase().endsWith(".spk"),
        )
    );
});

async function fetchCandidate(path: string, options?: RequestInit) {
    candidate.value = null;
    detectedProjectId.value = "";
    importResult.value = "";
    error.value = "";
    busy.value = true;
    try {
        candidate.value = await request<Candidate>(path, options);
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "查询失败";
    } finally {
        busy.value = false;
    }
}

function preview() {
    const params = new URLSearchParams({
        repository: repository.value.trim(),
        source: source.value,
        ref: source.value === "RELEASE" ? "" : gitRef.value.trim(),
        releaseTagPrefix:
            source.value === "RELEASE" ? releasePrefix.value.trim() : "",
        fallbackBranch:
            source.value === "FALLBACK" ? fallbackBranch.value.trim() : "",
    });
    if (supportsReleaseOptions.value && includePrereleases.value)
        params.set("includePrereleases", "true");
    if (supportsReleaseOptions.value)
        params.set("releaseAssetSuffix", releaseAssetSuffix.value.trim());
    if (credentialId.value) params.set("credentialId", credentialId.value);
    if (githubCredentialId.value)
        params.set("githubCredentialId", githubCredentialId.value);
    return fetchCandidate("/api/admin/upstream/preview?" + params.toString());
}

async function checkProject() {
    const id = selectedId.value;
    await fetchCandidate(
        "/api/admin/upstream/projects/" + encodeURIComponent(id) + "/candidate",
        { method: "POST" },
    );
    if (candidate.value?.source === "RELEASE" && selectedId.value === id) {
        detectedProjectId.value = id;
    }
    await loadFailures(id);
}

function canUseReleaseAsset(asset: Asset) {
    return (
        detectedProjectId.value === selectedId.value &&
        !!selectedId.value &&
        /^sha256:[a-f0-9]{64}$/i.test(asset.digest ?? "")
    );
}

function canImport(asset: Asset) {
    return (
        canUseReleaseAsset(asset) && asset.name.toLowerCase().endsWith(".spk")
    );
}

function canPrepareDependency(asset: Asset) {
    return (
        canUseReleaseAsset(asset) &&
        !asset.name.toLowerCase().endsWith(".spk") &&
        /^[A-Za-z0-9][A-Za-z0-9._+-]{0,199}$/.test(asset.name) &&
        asset.size > 0
    );
}

function requestReleaseAsset<T>(
    action: "import" | "release-dependency",
    asset: Asset,
) {
    return request<T>(
        "/api/admin/upstream/projects/" +
            encodeURIComponent(selectedId.value) +
            "/" +
            action,
        {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                commitSha: candidate.value?.commitSha,
                releaseTag:
                    action === "release-dependency"
                        ? candidate.value?.ref
                        : undefined,
                name: asset.name,
                digest: asset.digest,
            }),
        },
    );
}

async function importAsset(asset: Asset) {
    if (!canImport(asset) || !candidate.value?.commitSha) return;

    busy.value = true;
    error.value = "";
    importResult.value = "";
    try {
        const record = await requestReleaseAsset<{
            version: string;
            state: string;
        }>("import", asset);
        if (record) {
            importResult.value =
                record.state === "DRAFT"
                    ? `${asset.name} 可在安装包列表中审核发布。`
                    : `${asset.name} 已存在，版本 ${record.version}。`;
            emit("imported");
        }
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "导入失败";
    } finally {
        busy.value = false;
    }
}

async function prepareReleaseDependency(asset: Asset) {
    if (!canPrepareDependency(asset) || !candidate.value?.commitSha) return;
    busy.value = true;
    error.value = "";
    importResult.value = "";
    releaseDependency.value = undefined;
    try {
        const archive = await requestReleaseAsset<{ sha256: string }>(
            "release-dependency",
            asset,
        );
        if (archive) {
            releaseDependency.value = {
                name: asset.name,
                sha256: archive.sha256,
            };
        }
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "准备构建依赖失败";
    } finally {
        busy.value = false;
    }
}

async function loadFailures(id: string) {
    try {
        const records =
            (await request<CheckFailure[]>(
                "/api/admin/upstream/projects/" +
                    encodeURIComponent(id) +
                    "/failures",
            )) ?? [];
        if (id === selectedId.value) {
            failures.value = records;
            failureHistoryError.value = "";
        }
    } catch (failure) {
        if (id === selectedId.value)
            failureHistoryError.value = "无法读取检测失败历史";
    }
}

async function loadProjects() {
    await loadProjectPage(1);
    if (!props.initialProjectId) return;
    const initial =
        projectPage.value?.items.find(
            (project) => project.id === props.initialProjectId,
        ) ??
        (
            await requestPage<Project>("/api/admin/upstream/projects/page", 1, {
                keyword: props.initialProjectId,
                kind: "git",
            }).catch(() => null)
        )?.items.find((project) => project.id === props.initialProjectId);
    if (initial) await openProject(initial);
}

async function openProject(project?: Project) {
    selectedId.value = project?.id ?? "";
    projectNotice.value = "";
    editorOpen.value = true;
    await selectProject(project);
}

async function removeProject(project: Project, purgeHistory = false) {
    if (
        deletingProject.value ||
        !(await confirmAdmin({
            title: purgeHistory ? "删除项目及历史" : "删除上游项目",
            message: purgeHistory
                ? `删除「${project.name}」的配置、运行记录、构建记录、配方和脚本？已生成的安装包可在安装包列表单独删除。`
                : `删除「${project.name}」及其调度、流水线和运行记录？`,
            confirmLabel: purgeHistory ? "删除项目及历史" : "删除项目",
        }))
    )
        return;
    deletingProject.value = true;
    projectsError.value = "";
    try {
        await deleteBuildProject(project.id, purgeHistory);
        await loadProjectPage();
    } catch (failure) {
        projectsError.value =
            failure instanceof Error ? failure.message : "删除项目失败。";
    } finally {
        deletingProject.value = false;
    }
}

function startProject() {
    return openProject();
}

async function selectProject(selected?: Project) {
    name.value = selected?.name ?? "";
    repository.value = selected?.repository ?? "";
    source.value = selected?.source ?? "RELEASE";
    credentialChoice.value = selected?.githubCredentialId
        ? "api:" + selected.githubCredentialId
        : (selected?.credentialId ?? "");
    gitRef.value =
        selected?.source === "RELEASE" ? "" : (selected?.refName ?? "");
    releasePrefix.value = selected?.releaseTagPrefix ?? "";
    releaseAssetSuffix.value = selected?.releaseAssetSuffix ?? "";
    fallbackBranch.value = selected?.fallbackBranch ?? "";
    deploymentPolicy.value = selected?.deploymentPolicy ?? "NATIVE_PREFERRED";
    includePrereleases.value = selected?.includePrereleases ?? false;
    resetIconInput();
    packageMetadata.value = {
        ...emptyPackageMetadata(),
        ...selected?.packageMetadata,
    };
    candidate.value = null;
    error.value = "";
    failures.value = [];
    failureHistoryError.value = "";
    importResult.value = "";
    releaseDependency.value = undefined;
    if (selected) {
        await fetchCandidate(
            "/api/admin/upstream/projects/" +
                encodeURIComponent(selected.id) +
                "/candidate",
        );
        await loadFailures(selected.id);
    }
}

async function saveProject(useTemplate = false) {
    error.value = "";
    busy.value = true;
    try {
        const id = selectedId.value;
        const project = await request<Project>(
            "/api/admin/upstream/projects" +
                (id ? "/" + encodeURIComponent(id) : ""),
            {
                method: id ? "PUT" : "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    name: name.value,
                    repository: repository.value,
                    source: source.value,
                    refName: source.value === "RELEASE" ? "" : gitRef.value,
                    releaseTagPrefix:
                        source.value === "RELEASE" ? releasePrefix.value : "",
                    fallbackBranch: fallbackBranch.value,
                    credentialId: credentialId.value || null,
                    githubCredentialId: githubCredentialId.value || null,
                    deploymentPolicy: deploymentPolicy.value,
                    includePrereleases:
                        supportsReleaseOptions.value &&
                        includePrereleases.value,
                    releaseAssetSuffix: supportsReleaseOptions.value
                        ? releaseAssetSuffix.value.trim()
                        : "",
                    packageMetadata: packageMetadata.value,
                }),
            },
        );
        if (project) {
            if (useTemplate) {
                editorOpen.value = false;
                openProjectSection("workflow-library", project.id);
                return;
            }
            await loadProjectPage();
            projectNotice.value = `${project.name} 已保存。`;
            editorOpen.value = false;
        }
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "保存失败";
    } finally {
        busy.value = false;
    }
}

async function loadCredentials() {
    try {
        credentials.value = await listGitCredentials();
    } catch (failure) {
        credentialError.value =
            failure instanceof Error ? failure.message : "读取 Git 凭证失败";
    }
}

function openProjectSection(
    section:
        | "schedules"
        | "workflow"
        | "workflow-library"
        | "resource-fetch"
        | "auto-acceptance",
    projectId: string,
) {
    emit("openProjectSection", section, projectId);
}

onMounted(loadForges);
onMounted(loadProjects);
onMounted(loadCredentials);
</script>

<template>
    <section class="card git-setup" aria-labelledby="git-setup-title">
        <div class="section-head config-list-header">
            <h2 id="git-setup-title">接入 Git 项目</h2>
            <button
                type="button"
                class="secondary"
                :disabled="projectsLoading || quickBusy"
                @click="startProject"
            >
                手动新建
            </button>
        </div>
        <details class="git-help forge-settings">
            <summary>来源协议与附件能力</summary>
            <p>
                只列出部署授权的 HTTPS 来源。修改协议会影响该站点的所有公开
                Release 检测，已有项目需重新检测。GitHub 使用独立
                API，其他公开站点使用 Git 网络出口。
            </p>
            <p>
                通用 Git 和绑定 HTTPS Git
                凭据的仓库按稳定标签选版，不查询附件。公开发行附件须与仓库同源，需提供
                SHA-256 或同名 .sha256 文件，才可导入。
            </p>
            <div v-for="item in forges" :key="item.origin" class="git-fields">
                <label
                    >{{ item.origin }}
                    <select
                        v-model="draftProviders[item.origin]"
                        :disabled="forgeBusy || item.provider === 'GITHUB'"
                    >
                        <option
                            v-if="item.provider === 'GITHUB'"
                            value="GITHUB"
                        >
                            GitHub
                        </option>
                        <template v-else>
                            <option value="GIT">通用 Git</option>
                            <option value="GITLAB">GitLab</option>
                            <option value="GITEE">Gitee</option>
                            <option value="FORGEJO">Forgejo</option>
                        </template>
                    </select>
                </label>
                <span>{{
                    item.provider === "GIT"
                        ? "分支、标签"
                        : "分支、标签、Release、附件"
                }}</span>
                <button
                    v-if="item.provider !== 'GITHUB'"
                    type="button"
                    class="secondary"
                    :disabled="
                        forgeBusy ||
                        draftProviders[item.origin] === item.provider
                    "
                    @click="saveForge(item)"
                >
                    保存协议
                </button>
            </div>
            <button
                type="button"
                class="secondary"
                :disabled="forgeBusy"
                @click="loadForges"
            >
                刷新来源
            </button>
            <p role="status" v-if="forgeNotice">{{ forgeNotice }}</p>
        </details>
        <MonitorBatch @created="loadProjectPage()" />
        <form
            class="git-fields"
            :data-mode="quickMode"
            @submit.prevent="connectRepository"
        >
            <label>
                接入方式
                <select v-model="quickMode" :disabled="quickBusy">
                    <option value="auto">自动识别</option>
                    <option value="source">从源码构建 SPK</option>
                    <option value="release">获取 Release 成品 SPK</option>
                </select>
            </label>
            <label class="list-keyword"
                >HTTPS Git 仓库
                <input
                    type="url"
                    v-model.trim="quickUrl"
                    :disabled="quickBusy"
                    required
                    placeholder="https://github.com/owner/project"
                />
            </label>
            <label v-if="quickMode !== 'release'" class="target-architecture">
                源码目标架构
                <select v-model="quickArchitecture" :disabled="quickBusy">
                    <option value="auto">自动匹配已同步的群晖</option>
                    <option value="x86_64">x86_64 · Intel / AMD</option>
                    <option value="armv8">armv8 · ARM64</option>
                </select>
            </label>
            <label v-if="quickMode === 'source'">
                版本来源
                <select v-model="sourceTrigger" :disabled="quickBusy">
                    <option value="LATEST_TAG">最高稳定 Tag</option>
                    <option value="RELEASE">正式 Release</option>
                    <option value="BRANCH">指定分支</option>
                </select>
            </label>
            <label v-if="quickMode === 'auto'"
                >备用分支（可选）
                <input
                    v-model.trim="quickFallback"
                    :disabled="quickBusy"
                    placeholder="无默认分支时使用"
                />
            </label>
            <template v-if="quickMode !== 'auto'">
                <label
                    v-if="quickMode === 'source' && sourceTrigger === 'BRANCH'"
                    >分支
                    <input
                        v-model.trim="branchFilter"
                        required
                        :disabled="quickBusy"
                    />
                </label>
                <label v-else
                    >标签前缀（可选）
                    <input
                        v-model.trim="tagFilter"
                        :disabled="quickBusy"
                        maxlength="80"
                        placeholder="例如 v"
                    />
                </label>
                <label
                    >每小时检查（分）
                    <input
                        v-model.number="checkMinute"
                        type="number"
                        min="0"
                        max="59"
                        required
                        :disabled="quickBusy"
                    />
                </label>
            </template>
            <button type="submit" :disabled="quickBusy || !!setupProject">
                {{
                    quickBusy
                        ? "正在接入…"
                        : quickMode === "auto"
                          ? "自动接入"
                          : "接入并配置"
                }}
            </button>
        </form>
        <div class="git-help">
            <p v-if="quickMode === 'source'">
                从 Git 源码构建 SPK。下一步可核对构建环境、启动方式和调度时间。
            </p>
            <p v-else-if="quickMode === 'release'">
                使用上游发布的 SPK。下一步核对附件、架构、套件 ID 和再分发权限。
            </p>
            <p v-else>
                仅接入可信且有权再分发的公开仓库。原生优先，新项目匹配后立即构建，验收和自动审批通过后发布到套件源。
            </p>
            <details>
                <summary>自动接入会做什么？</summary>
                <p>
                    平台依次查找正式
                    Release、稳定标签和远端默认分支。若均无结果，仅尝试你填写的备用分支。根据源码和目标架构匹配构建工具、依赖和流水线。遇到成品
                    SPK、自定义脚本或多种可选方案时，先核对再启用。
                </p>
                <p>
                    已保存的项目沿用原版本来源和检查时间。点击「接入设置」查看方案，不会覆盖已有的构建流水线。
                </p>
                <p>
                    发布到套件源后，仍需在群晖上安装。原生服务升级前保留
                    SPK_DATA_DIR
                    的快照，其他目录、外部数据库和容器卷需单独配置。
                </p>
            </details>
        </div>
        <p v-if="projectNotice" role="status">{{ projectNotice }}</p>
    </section>
    <section class="card git-list" aria-labelledby="git-list-title">
        <div class="section-head config-list-header">
            <h2 id="git-list-title">已保存项目</h2>
            <span v-if="!projectsLoading">共 {{ projectTotal }} 个</span>
        </div>
        <form class="git-fields git-filters" @submit.prevent="searchProjects">
            <label class="list-keyword">
                搜索项目
                <input
                    v-model="projectKeyword"
                    type="search"
                    placeholder="项目名称、Git 仓库或引用"
                />
            </label>
            <label>
                版本来源
                <select v-model="projectSource">
                    <option value="">全部来源</option>
                    <option
                        v-for="(label, value) in versionLabels"
                        :key="value"
                        :value="value"
                    >
                        {{ label }}
                    </option>
                </select>
            </label>
            <label>
                部署策略
                <select v-model="projectPolicy">
                    <option value="">全部策略</option>
                    <option
                        v-for="(label, value) in policyLabels"
                        :key="value"
                        :value="value"
                    >
                        {{ label }}
                    </option>
                </select>
            </label>
            <button type="submit" :disabled="projectsLoading">查询</button>
        </form>
        <p v-if="projectsLoading" role="status">正在读取项目…</p>
        <p v-else-if="projectsError" class="error" role="alert">
            {{ projectsError }}
        </p>
        <p v-else-if="!projectTotal" class="empty">没有符合条件的上游项目。</p>
        <ProjectAutomation
            v-if="setupProject"
            :project="setupProject"
            :quick="quick"
            :mode="setupMode"
            :architecture="setupArchitecture"
            :minute="setupMinute"
            @configure="editWorkflow"
            @acceptance="editAcceptance"
            @close="closeAutomation"
            @saved="automationSaved"
        />
        <div
            v-if="projectTotal"
            class="config-table schedule-table git-table"
            @scroll="closeProjectMenu(false)"
        >
            <table>
                <thead>
                    <tr>
                        <th scope="col">项目名称</th>
                        <th scope="col">Git 仓库</th>
                        <th scope="col">版本来源</th>
                        <th scope="col">部署策略</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="project in projectPage?.items" :key="project.id">
                        <th scope="row">{{ project.name }}</th>
                        <td data-label="Git 仓库" :title="project.repository">
                            {{
                                project.repository.replace(
                                    /^https:\/\/github\.com\//i,
                                    "",
                                )
                            }}
                        </td>
                        <td data-label="版本来源">
                            {{
                                versionLabels[project.source] ?? project.source
                            }}
                        </td>
                        <td data-label="部署策略">
                            {{
                                policyLabels[
                                    project.deploymentPolicy ??
                                        "NATIVE_PREFERRED"
                                ]
                            }}
                        </td>
                        <td>
                            <div class="config-row-actions">
                                <button
                                    type="button"
                                    v-if="project.repository"
                                    class="secondary"
                                    :disabled="quickBusy"
                                    @click="openAutomation(project)"
                                >
                                    接入设置
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="
                                        openProjectSection(
                                            'schedules',
                                            project.id,
                                        )
                                    "
                                >
                                    配置调度
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="
                                        openProjectSection(
                                            'workflow',
                                            project.id,
                                        )
                                    "
                                >
                                    编排流水线
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :aria-label="project.name + ' · 更多操作'"
                                    aria-haspopup="menu"
                                    :aria-expanded="
                                        projectMenu?.project.id === project.id
                                    "
                                    @click="openProjectMenu($event, project)"
                                >
                                    更多 <span aria-hidden="true">▾</span>
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <ContextActionMenu
            label="项目操作"
            :trigger="projectMenu?.trigger"
            :position="projectMenu?.position"
            :actions="projectActions"
            @dismiss="closeProjectMenu"
            @select="selectProjectAction"
        />
        <AdminPagination
            label="上游项目分页"
            :page="projectPageNumber"
            :page-count="projectPageCount"
            :page-size="projectPageSize"
            :total="projectTotal"
            :busy="projectsLoading"
            @update:page="loadProjectPage"
        />
    </section>
    <AdminFormDialog
        v-model="editorOpen"
        :title="selectedId ? '编辑项目' : '新建项目'"
        :busy="busy"
        wide
    >
        <form class="preview-form" @submit.prevent="preview">
            <label>
                项目名称
                <input v-model="name" maxlength="120" />
            </label>
            <label>
                HTTPS Git 仓库
                <input
                    v-model="repository"
                    required
                    type="url"
                    placeholder="https://git.example.com/团队/仓库.git"
                />
            </label>
            <label>
                Git 凭证
                <select v-model="credentialChoice" :disabled="busy">
                    <option value="">
                        {{
                            githubRepository
                                ? "继承平台设置 · " +
                                  (defaultApi
                                      ? defaultApi.name +
                                        (defaultApi.enabled ? "" : "（已停用）")
                                      : "匿名查询")
                                : "公开仓库（无需凭证）"
                        }}
                    </option>
                    <optgroup
                        v-if="githubRepository || githubCredentialId"
                        label="GitHub API · 版本和发行附件"
                    >
                        <option
                            v-if="githubCredentialId && !selectedCredential"
                            :value="credentialChoice"
                            disabled
                        >
                            已选 API 凭证不可用
                        </option>
                        <option
                            v-for="credential in apiCredentials"
                            :key="credential.id"
                            :value="'api:' + credential.id"
                            :disabled="!credential.enabled || !githubRepository"
                        >
                            {{ credential.name }} · {{ credential.username
                            }}{{ credential.enabled ? "" : "（已停用）" }}
                        </option>
                    </optgroup>
                    <option
                        v-for="credential in gitCredentials"
                        :key="credential.id"
                        :value="credential.id"
                        :disabled="
                            !credential.enabled ||
                            (!!repositoryOrigin &&
                                credential.origin !== repositoryOrigin)
                        "
                    >
                        {{ credential.name }} · {{ credential.origin
                        }}{{
                            !credential.enabled
                                ? "（已停用）"
                                : repositoryOrigin &&
                                    credential.origin !== repositoryOrigin
                                  ? "（来源不匹配）"
                                  : ""
                        }}
                    </option>
                </select>
                <small v-if="githubRepository && !credentialId">
                    版本预览和流水线通过平台查询 GitHub。API 令牌不会传给 Git
                    或构建脚本。
                </small>
                <small v-else-if="nativeRelease">
                    {{ forgeLabels[protocolOf(repositoryOrigin) ?? "GIT"] }}
                    公开发行版通过同源 API 查询，只能导入有可核验摘要的附件。
                </small>
                <small v-else>
                    通用 Git 或私有仓库支持指定分支、Tag 和自动发现最高稳定
                    Tag。Release 按最高稳定 Tag 处理，不提供发行附件。
                </small>
                <small v-if="invalidCredential" role="status"
                    >请选择启用且与仓库来源匹配的凭证。</small
                >
                <small v-if="credentialError" role="alert">{{
                    credentialError
                }}</small>
            </label>
            <label>
                版本来源
                <select v-model="source">
                    <option value="RELEASE">
                        {{
                            nativeRelease
                                ? "正式 Release"
                                : "发行版（最高稳定 Tag）"
                        }}
                    </option>
                    <option value="TAG">指定 Tag</option>
                    <option value="LATEST_TAG">自动发现最高稳定 Tag</option>
                    <option value="BRANCH">指定分支</option>
                    <option value="FALLBACK">
                        {{
                            nativeRelease
                                ? "Release → Tag → 分支"
                                : "最高稳定 Tag → 指定 Tag → 分支"
                        }}
                    </option>
                </select>
            </label>
            <label v-if="source === 'RELEASE'">
                Release Tag 前缀（可选）
                <input
                    v-model="releasePrefix"
                    maxlength="80"
                    placeholder="例如 server-"
                />
            </label>
            <label v-else>
                {{
                    source === "BRANCH"
                        ? "分支名称"
                        : source === "LATEST_TAG"
                          ? "Tag 前缀（可选）"
                          : "Tag 名称"
                }}
                <input
                    v-model="gitRef"
                    :required="
                        source !== 'LATEST_TAG' &&
                        (source !== 'FALLBACK' || !fallbackBranch.trim())
                    "
                    maxlength="255"
                />
            </label>
            <label v-if="source === 'FALLBACK'">
                回退分支
                <input
                    v-model="fallbackBranch"
                    :required="!gitRef.trim()"
                    maxlength="255"
                />
            </label>
            <label v-if="supportsReleaseOptions">
                Release 范围
                <select v-model="includePrereleases">
                    <option :value="false">仅正式版</option>
                    <option :value="true">包含预发布版</option>
                </select>
            </label>
            <UpstreamSpkPattern
                v-if="supportsReleaseOptions"
                v-model="releaseAssetSuffix"
            />
            <label>
                部署策略
                <select v-model="deploymentPolicy">
                    <option value="NATIVE_PREFERRED">原生优先</option>
                    <option value="NATIVE_ONLY">必须原生</option>
                    <option value="CONTAINER_ALLOWED">允许容器运行</option>
                </select>
                <small>{{
                    deploymentPolicy === "CONTAINER_ALLOWED"
                        ? "可选择 Compose 套件。安装后由群晖 Container Manager 启动容器。"
                        : "可以使用 Docker 构建，安装后直接在 DSM 上运行。"
                }}</small>
            </label>
            <fieldset class="package-metadata">
                <legend>套件信息（可选）</legend>
                <label>
                    开发者
                    <input
                        v-model.trim="packageMetadata.developer"
                        maxlength="120"
                    />
                </label>
                <label>
                    开发者主页
                    <input
                        v-model.trim="packageMetadata.developerUrl"
                        type="url"
                        maxlength="2048"
                        placeholder="默认采用公开上游仓库地址"
                    />
                </label>
                <label>
                    发布人员
                    <input
                        v-model.trim="packageMetadata.publisher"
                        maxlength="120"
                        placeholder="默认采用平台发布者名称"
                    />
                </label>
                <label>
                    上游图标路径
                    <input
                        v-model.trim="packageMetadata.iconPath"
                        maxlength="512"
                        placeholder="例如 assets/icon.png"
                    />
                </label>
                <div class="package-icon">
                    <label>
                        上传 SPK 图标
                        <input
                            ref="iconInput"
                            type="file"
                            accept="image/png,image/jpeg"
                            :disabled="busy"
                            @change="uploadIcon"
                        />
                    </label>
                    <small
                        >PNG 或 JPEG，最大 256
                        KiB。上传图标优先于上游图标。</small
                    >
                    <p v-if="iconError" class="error" role="alert">
                        {{ iconError }}
                    </p>
                    <div v-if="iconPreview" class="icon-preview">
                        <img
                            :src="iconPreview"
                            width="64"
                            height="64"
                            alt="SPK 图标预览"
                        />
                        <button
                            type="button"
                            class="secondary"
                            :disabled="busy"
                            @click="removeIcon"
                        >
                            清除上传图标
                        </button>
                    </div>
                </div>
                <small class="package-metadata-note"
                    >发布人员链接指向平台的套件下载页。保存后，新建流水线修订时应用这些设置。</small
                >
            </fieldset>
            <div class="project-actions">
                <button type="submit" :disabled="busy || invalidCredential">
                    {{ busy ? "查询中…" : "预览当前配置" }}
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        busy || readingIcon || invalidCredential || !name.trim()
                    "
                    @click="saveProject()"
                >
                    保存项目
                </button>
                <button
                    v-if="!selectedId"
                    type="button"
                    class="secondary"
                    :disabled="
                        busy || readingIcon || invalidCredential || !name.trim()
                    "
                    @click="saveProject(true)"
                >
                    保存并选模板
                </button>
                <button
                    v-if="selectedId"
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="checkProject"
                >
                    检测已保存版本
                </button>
            </div>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="candidate" role="status">
            <template v-if="candidate.commitSha">
                {{ candidate.ref }} · <code>{{ candidate.commitSha }}</code>
            </template>
            <template v-else>所选来源暂无匹配版本。</template>
            <span v-if="candidate.checkedAt">
                ·
                {{
                    candidate.change
                        ? (changeLabels[candidate.change] ?? candidate.change)
                        : "上次检测"
                }}
                ·
                <PlatformDateTime :value="candidate.checkedAt" />
            </span>
        </p>
        <p v-if="releaseWithoutSpk">
            此正式 Release 未提供可直接下载的 SPK 附件。
        </p>
        <button
            v-if="selectedId && candidate?.commitSha && candidate.checkedAt"
            type="button"
            class="secondary"
            :disabled="busy"
            @click="analyzeCandidate"
        >
            分析当前提交
        </button>
        <p v-if="analysisError" class="error" role="alert">
            {{ analysisError }}
            <template v-if="savedAnalysis?.errorCode">
                · {{ savedAnalysis.errorCode }} ·
                <PlatformDateTime :value="savedAnalysis.attemptedAt" />
            </template>
        </p>
        <section v-if="analysis">
            <h3>仓库分析</h3>
            <p>
                提交 <code>{{ analysis.commitSha }}</code>
            </p>
            <p v-if="savedAnalysis?.analyzedAt">
                成功分析于
                <PlatformDateTime :value="savedAnalysis.analyzedAt" />
            </p>
            <OnboardingReview
                v-if="selectedId"
                :review="onboardingReview(analysis)"
                @acceptance="openProjectSection('auto-acceptance', selectedId)"
            />
            <p>构建文件：{{ analysis.evidence.join("、") || "未识别" }}</p>
            <ul
                v-if="analysis.buildLocations?.length"
                aria-label="候选构建目录"
            >
                <li
                    v-for="location in analysis.buildLocations"
                    :key="location.workDirectory"
                >
                    <code>{{ location.workDirectory }}</code>
                    {{ location.templates.join("、") || "缺少可执行模板" }}
                    <p v-if="location.tools?.length">构建工具</p>
                    <ul v-if="location.tools?.length">
                        <li
                            v-for="tool in location.tools"
                            :key="tool.tool + tool.evidence + tool.constraint"
                        >
                            <strong>{{ tool.tool }}</strong>
                            {{
                                tool.constraint === "*"
                                    ? "未限制版本"
                                    : tool.constraint === "?"
                                      ? "请核对声明"
                                      : tool.constraint
                            }}
                            <span class="muted"> · {{ tool.evidence }}</span>
                        </li>
                    </ul>
                    <p v-if="location.entries?.length">
                        入口候选 {{ location.entries.join("、") }}
                    </p>
                    <p v-if="location.outputs?.length">
                        产物候选 {{ location.outputs.join("、") }}
                    </p>
                    <p v-if="location.dependencies?.length">
                        依赖 {{ location.dependencies.join("、") }}
                    </p>
                    <p
                        v-for="check in location.checks"
                        :key="check"
                        class="muted"
                    >
                        {{ check }}
                    </p>
                </li>
            </ul>
            <p v-else>
                候选模板：{{ analysis.templates.join("、") || "待人工确认" }}
            </p>
            <ContainerInsights :items="analysis.containers ?? []" />
            <p
                v-if="
                    !analysis.containers?.length &&
                    analysis.containerBuildFiles?.length
                "
            >
                容器镜像定义 {{ analysis.containerBuildFiles.join("、") }}
            </p>
            <p
                v-if="
                    !analysis.containers?.length &&
                    analysis.composeFiles?.length
                "
            >
                Compose 运行配置 {{ analysis.composeFiles.join("、") }}
            </p>
            <p v-if="analysis.existingRecipe">发现仓库自带的 SPK 配方。</p>
            <p v-if="analysis.nodeDependencies?.length">
                Node.js 声明的依赖 {{ analysis.nodeDependencies.join("、") }}
            </p>
            <p v-if="analysis.mavenDependencies?.length">
                Maven 声明的依赖 {{ analysis.mavenDependencies.join("、") }}
            </p>
            <p v-if="analysis.pythonDependencies?.length">
                Python 声明的依赖 {{ analysis.pythonDependencies.join("、") }}
            </p>
            <ul>
                <li v-for="unknown in analysis.unknowns" :key="unknown">
                    {{ unknown }}
                </li>
            </ul>
        </section>
        <ul v-if="candidate?.assets?.length">
            <li v-for="asset in candidate.assets" :key="asset.downloadUrl">
                <a
                    :href="asset.downloadUrl"
                    target="_blank"
                    rel="noopener noreferrer"
                    >{{ asset.name }}</a
                >
                · {{ asset.size.toLocaleString() }} 字节
                <code v-if="asset.digest">{{ asset.digest }}</code>
                <button
                    v-if="canImport(asset)"
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="importAsset(asset)"
                >
                    导入为草稿
                </button>
                <button
                    v-else-if="canPrepareDependency(asset)"
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="prepareReleaseDependency(asset)"
                >
                    准备构建依赖
                </button>
            </li>
        </ul>
        <p v-if="importResult" role="status">{{ importResult }}</p>
        <p v-if="releaseDependency" role="status">
            将归档摘要 <code>{{ releaseDependency.sha256 }}</code>
            填入构建步骤的依赖归档字段。步骤可读取
            <code>/dependency-cache/{{ releaseDependency.name }}</code
            >。
        </p>
        <details v-if="selectedId && (failures.length || failureHistoryError)">
            <summary>检测失败历史</summary>
            <p v-if="failureHistoryError" role="alert">
                {{ failureHistoryError }}
            </p>
            <ul>
                <li v-for="failure in failures" :key="failure.id">
                    <time :datetime="failure.occurredAt">{{
                        formatDateTime(failure.occurredAt)
                    }}</time>
                    · {{ failure.message }}（{{ failure.errorCode }}）
                </li>
            </ul>
        </details>
    </AdminFormDialog>
</template>

<style scoped>
.git-setup,
.git-list {
    container-type: inline-size;
    min-width: 0;
}
.config-list-header {
    margin-bottom: 16px;
    flex-wrap: wrap;
}
.config-list-header h2 {
    margin: 0;
}
.git-fields {
    display: grid;
    grid-template-columns: 14rem minmax(0, 1fr) 14rem max-content;
    align-items: end;
    gap: 14px;
}
.git-fields[data-mode="auto"] {
    grid-template-columns: 10rem minmax(0, 1fr) 12rem 11rem max-content;
}
.git-fields[data-mode="release"] {
    grid-template-columns: 14rem minmax(0, 1fr) 9rem 9rem max-content;
}
.git-fields label {
    display: grid;
    gap: 6px;
    min-width: 0;
    font-size: 14px;
}
.git-fields :is(input, select, button) {
    box-sizing: border-box;
    width: 100%;
    height: 40px;
    min-width: 0;
    white-space: nowrap;
    font-size: 14px;
}
.git-fields button {
    padding-inline: 20px;
}
@container (min-width: 56.01rem) {
    .git-fields[data-mode="source"] .target-architecture {
        grid-column: span 2;
    }
}
.git-filters {
    grid-template-columns: minmax(0, 1fr) 12rem 12rem max-content;
    margin-bottom: 18px;
}
.git-help {
    margin-top: 12px;
    color: #526a75;
    font-size: 14px;
    line-height: 1.65;
}
.forge-settings {
    margin: 0 0 16px;
}
.forge-settings .git-fields {
    margin: 12px 0;
    align-items: center;
    overflow-wrap: anywhere;
}
.git-help p {
    margin: 4px 0;
    overflow-wrap: anywhere;
}
.git-help summary {
    width: fit-content;
    color: var(--admin-accent, #0b716c);
    cursor: pointer;
    font-weight: 600;
}
.git-table .config-row-actions button {
    padding-inline: 10px;
    white-space: nowrap;
}
@container (min-width: 48.01rem) {
    .git-table table {
        table-layout: fixed;
    }
    .git-table th:nth-child(1) {
        width: 21%;
    }
    .git-table th:nth-child(3) {
        width: 8rem;
    }
    .git-table th:nth-child(4) {
        width: 6.5rem;
    }
    .git-table th:nth-child(5) {
        width: 22rem;
    }
}
@container (min-width: 48.01rem) and (max-width: 65rem) {
    .git-table th:nth-child(5) {
        width: 13rem;
    }
    .git-table .config-row-actions {
        display: grid;
        grid-template-columns: repeat(2, 1fr);
    }
}
@container (max-width: 56rem) {
    .git-fields,
    .git-fields[data-mode="auto"],
    .git-fields[data-mode="release"] {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .git-fields[data-mode="auto"] .list-keyword,
    .git-fields[data-mode="source"] label:first-child,
    .git-fields[data-mode="release"] label:first-child {
        grid-column: 1 / -1;
    }
}
@container (max-width: 32rem) {
    .git-fields,
    .git-fields[data-mode="auto"],
    .git-fields[data-mode="release"] {
        grid-template-columns: minmax(0, 1fr);
    }
    .git-table .config-row-actions {
        display: grid;
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
.project-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
}
.preview-form {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 18rem), 1fr));
    gap: 16px;
}
.preview-form label {
    display: grid;
    gap: 6px;
    min-width: 0;
    grid-template-columns: minmax(0, 1fr);
}
.package-metadata {
    grid-column: 1 / -1;
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 18rem), 1fr));
    gap: 16px;
    min-width: 0;
    padding: 16px;
    border: 1px solid #ccd8df;
    border-radius: 8px;
}
.package-icon,
.package-metadata-note {
    grid-column: 1 / -1;
}
.package-icon input {
    max-width: 100%;
}
.icon-preview {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-top: 8px;
}
.icon-preview img {
    object-fit: contain;
}
.project-actions {
    grid-column: 1 / -1;
}
.preview-form input,
.preview-form select {
    min-width: 0;
    box-sizing: border-box;
    max-width: 100%;
    padding: 9px;
    border: 1px solid #ccd8df;
    border-radius: 6px;
    font: inherit;
}
code {
    overflow-wrap: anywhere;
}
</style>
