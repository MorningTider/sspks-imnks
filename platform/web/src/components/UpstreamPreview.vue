<script setup lang="ts">
import BuildAutomationPanel from "./BuildAutomationPanel.vue";
import { computed, onMounted, ref, watch } from "vue";
import { request } from "../api/request";

const props = defineProps<{ scheduling?: boolean }>();
const emit = defineEmits<{ imported: [] }>();

interface Asset {
    name: string;
    size: number;
    digest: string | null;
    downloadUrl: string;
}

interface Candidate {
    source: string;
    ref: string | null;
    commitSha: string | null;
    change: string | null;
    checkedAt: string | null;
    assets: Asset[];
}

interface Project {
    id: string;
    name: string;
    repository: string;
    source: string;
    refName: string;
    fallbackBranch: string;
    credentialId: string | null;
    deploymentPolicy?: string;
    includePrereleases?: boolean;
    releaseTagPrefix?: string;
    releaseAssetSuffix?: string;
}

interface GitCredentialOption {
    id: string;
    name: string;
    origin: string;
    enabled: boolean;
}

interface RepositoryAnalysis {
    commitSha: string;
    evidence: string[];
    templates: string[];
    containerBuildFiles: string[];
    composeFiles: string[];
    existingRecipe: boolean;
    nodeDependencies?: string[];
    mavenDependencies?: string[];
    pythonDependencies?: string[];
    unknowns: string[];
}

interface CheckFailure {
    id: string;
    errorCode: string;
    message: string;
    occurredAt: string;
}

const failures = ref<CheckFailure[]>([]);
const failureHistoryError = ref("");

const changeLabels: Record<string, string> = {
    FIRST_SEEN: "首次发现",
    UNCHANGED: "提交未变",
    REFERENCE_CHANGED: "来源或引用已变",
    BRANCH_REWRITTEN: "分支历史已改写",
    VERSION_DECREASED: "上游候选版本退回",
    RELEASE_ASSETS_CHANGED: "发行附件已变更",
    COMMIT_CHANGED: "提交已变",
    NO_CANDIDATE: "未发现候选",
};

const projects = ref<Project[]>([]);
const selectedId = ref("");
const name = ref("");
const repository = ref("");
const source = ref("RELEASE");
const gitRef = ref("");
const releasePrefix = ref("");
const credentialId = ref("");
const credentials = ref<GitCredentialOption[]>([]);
const credentialError = ref("");
const repositoryOrigin = computed(() => {
    try {
        const url = new URL(repository.value.trim());
        return url.protocol === "https:" ? url.origin : "";
    } catch {
        return "";
    }
});
const selectedCredential = computed(() =>
    credentials.value.find(
        (credential) => credential.id === credentialId.value,
    ),
);
const invalidCredential = computed(
    () =>
        !!selectedCredential.value &&
        (!selectedCredential.value.enabled ||
            (!!repositoryOrigin.value &&
                selectedCredential.value.origin !== repositoryOrigin.value)),
);
const useGitHubRelease = computed(
    () =>
        !credentialId.value &&
        (!repository.value.trim() ||
            repository.value.trim().startsWith("https://github.com/")),
);

watch(useGitHubRelease, (supported) => {
    if (!supported && source.value !== "BRANCH" && source.value !== "TAG") {
        source.value = "BRANCH";
    }
});
const fallbackBranch = ref("");
const deploymentPolicy = ref("NATIVE_PREFERRED");
const includePrereleases = ref(false);
const releaseAssetSuffix = ref("");
const supportsReleaseOptions = computed(
    () =>
        repository.value.trim().startsWith("https://github.com/") &&
        !credentialId.value &&
        (source.value === "RELEASE" || source.value === "FALLBACK"),
);
const intervalMinutes = ref(0);
const scheduleNotice = ref("");
const scheduleLoaded = ref(false);
const nextCheckAt = ref<number | null>(null);
type ProjectSchedule = { intervalMinutes: number; nextCheckAt?: number | null };
const platformSchedule = ref<{
    enabled: boolean;
    cron: string | null;
    zone: string;
}>();
const platformScheduleError = ref("");
const candidate = ref<Candidate | null>(null);
const analysis = ref<RepositoryAnalysis | null>(null);
const analysisError = ref("");
const detectedProjectId = ref("");
const importResult = ref("");
const busy = ref(false);
const error = ref("");

watch([selectedId, candidate], () => {
    analysis.value = null;
    analysisError.value = "";
});

async function analyzeCandidate() {
    const id = selectedId.value;
    const commit = candidate.value?.commitSha;
    if (!id || !commit || busy.value) return;
    busy.value = true;
    analysisError.value = "";
    analysis.value = null;
    try {
        analysis.value = await request<RepositoryAnalysis>(
            "/api/admin/upstream/projects/" +
                encodeURIComponent(id) +
                "/analysis",
            {
                method: "POST",
                body: new URLSearchParams({ commitSha: commit }),
            },
        );
    } catch (failure) {
        analysisError.value =
            failure instanceof Error ? failure.message : "无法分析此提交。";
    } finally {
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

function canImport(asset: Asset) {
    return (
        detectedProjectId.value === selectedId.value &&
        !!selectedId.value &&
        asset.name.toLowerCase().endsWith(".spk") &&
        /^sha256:[a-f0-9]{64}$/i.test(asset.digest ?? "")
    );
}

async function importAsset(asset: Asset) {
    if (!canImport(asset) || !candidate.value?.commitSha) return;

    busy.value = true;
    error.value = "";
    importResult.value = "";
    try {
        const record = await request<{ version: string; state: string }>(
            "/api/admin/upstream/projects/" +
                encodeURIComponent(selectedId.value) +
                "/import",
            {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    commitSha: candidate.value.commitSha,
                    name: asset.name,
                    digest: asset.digest,
                }),
            },
        );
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
    try {
        projects.value =
            (await request<Project[]>("/api/admin/upstream/projects")) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取保存的项目";
    }
}

function schedulePath(id: string) {
    return (
        "/api/admin/upstream/projects/" + encodeURIComponent(id) + "/schedule"
    );
}

async function loadSchedule(id: string) {
    try {
        const schedule = await request<ProjectSchedule>(schedulePath(id));
        if (selectedId.value === id && schedule) {
            intervalMinutes.value = schedule.intervalMinutes;
            nextCheckAt.value = schedule.nextCheckAt ?? null;
            scheduleLoaded.value = true;
        }
    } catch (failure) {
        if (selectedId.value === id) {
            scheduleNotice.value =
                failure instanceof Error ? failure.message : "无法读取检测周期";
        }
    }
}

async function saveSchedule() {
    const id = selectedId.value;
    if (!id || !scheduleLoaded.value || busy.value) return;
    busy.value = true;
    scheduleNotice.value = "";
    try {
        const schedule = await request<ProjectSchedule>(schedulePath(id), {
            method: "PUT",
            body: new URLSearchParams({
                intervalMinutes: String(intervalMinutes.value),
            }),
        });
        nextCheckAt.value = schedule?.nextCheckAt ?? null;
        scheduleNotice.value = "检测周期已保存。";
    } catch (failure) {
        scheduleNotice.value =
            failure instanceof Error ? failure.message : "无法保存检测周期";
    } finally {
        busy.value = false;
    }
}

async function selectProject() {
    const selected = projects.value.find(
        (project) => project.id === selectedId.value,
    );
    name.value = selected?.name ?? "";
    repository.value = selected?.repository ?? "";
    source.value = selected?.source ?? "RELEASE";
    credentialId.value = selected?.credentialId ?? "";
    gitRef.value =
        selected?.source === "RELEASE" ? "" : (selected?.refName ?? "");
    releasePrefix.value = selected?.releaseTagPrefix ?? "";
    releaseAssetSuffix.value = selected?.releaseAssetSuffix ?? "";
    fallbackBranch.value = selected?.fallbackBranch ?? "";
    deploymentPolicy.value = selected?.deploymentPolicy ?? "NATIVE_PREFERRED";
    includePrereleases.value = selected?.includePrereleases ?? false;
    scheduleLoaded.value = false;
    scheduleNotice.value = "";
    candidate.value = null;
    error.value = "";
    failures.value = [];
    failureHistoryError.value = "";
    if (selected && props.scheduling) {
        await loadSchedule(selected.id);
    } else if (selected) {
        await fetchCandidate(
            "/api/admin/upstream/projects/" +
                encodeURIComponent(selected.id) +
                "/candidate",
        );
        await loadFailures(selected.id);
    }
}

async function saveProject() {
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
                    deploymentPolicy: deploymentPolicy.value,
                    includePrereleases:
                        supportsReleaseOptions.value &&
                        includePrereleases.value,
                    releaseAssetSuffix: supportsReleaseOptions.value
                        ? releaseAssetSuffix.value.trim()
                        : "",
                }),
            },
        );
        if (project) {
            projects.value = [
                ...projects.value.filter((item) => item.id !== project.id),
                project,
            ].sort((left, right) => left.name.localeCompare(right.name));
            selectedId.value = project.id;
            await selectProject();
        }
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "保存失败";
    } finally {
        busy.value = false;
    }
}

async function loadCredentials() {
    try {
        credentials.value =
            (await request<GitCredentialOption[]>(
                "/api/admin/upstream/git-credentials",
            )) ?? [];
    } catch (failure) {
        credentialError.value =
            failure instanceof Error ? failure.message : "读取 Git 凭证失败";
    }
}

onMounted(loadProjects);
onMounted(async () => {
    if (!props.scheduling) return loadCredentials();
    try {
        platformSchedule.value = await request(
            "/api/admin/upstream/projects/schedule-status",
        );
    } catch {
        platformScheduleError.value = "无法读取平台调度状态。";
    }
});
</script>

<template>
    <section class="card">
        <h2>{{ props.scheduling ? "上游项目调度" : "选择项目" }}</h2>
        <template v-if="props.scheduling">
            <p v-if="platformSchedule?.enabled">
                平台调度已启用 · <code>{{ platformSchedule.cron }}</code> ·
                {{ platformSchedule.zone }}
            </p>
            <p v-else-if="platformSchedule">平台调度已关闭，仍可手动检测。</p>
            <p v-else-if="platformScheduleError" role="status">
                {{ platformScheduleError }}
            </p>
        </template>
        <div class="project-selector">
            <label>
                已保存项目
                <select
                    v-model="selectedId"
                    :disabled="busy"
                    @change="selectProject"
                >
                    <option value="">
                        {{ props.scheduling ? "选择项目" : "新建项目" }}
                    </option>
                    <option
                        v-for="project in projects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <button
                v-if="selectedId && !props.scheduling"
                type="button"
                class="secondary"
                :disabled="busy"
                @click="checkProject"
            >
                检测已保存版本
            </button>
        </div>
        <form
            v-if="props.scheduling && selectedId"
            @submit.prevent="saveSchedule"
            class="project-selector schedule-form"
        >
            <label>
                项目检测间隔（分钟）
                <input
                    v-model.number="intervalMinutes"
                    type="number"
                    min="0"
                    max="10080"
                    required
                    :disabled="busy || !scheduleLoaded"
                />
            </label>
            <button
                type="submit"
                class="secondary"
                :disabled="busy || !scheduleLoaded"
            >
                保存检测周期
            </button>
            <p>
                填 0
                时每轮检测。自定义间隔到期后，在下一轮平台调度执行。平台调度关闭时仍可手动检测。
            </p>
            <p v-if="scheduleLoaded && nextCheckAt">
                本地时间
                {{ new Date(nextCheckAt).toLocaleString() }} 起可再次检测。
            </p>
            <p v-if="scheduleNotice" role="status">{{ scheduleNotice }}</p>
        </form>
        <BuildAutomationPanel
            v-if="props.scheduling && selectedId"
            :key="selectedId"
            :project-id="selectedId"
        />
        <p v-if="props.scheduling && error" class="error" role="alert">
            {{ error }}
        </p>
    </section>
    <section v-if="!props.scheduling" class="card">
        <h2>{{ selectedId ? "编辑项目" : "新建项目" }}</h2>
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
                <select v-model="credentialId" :disabled="busy">
                    <option value="">公开仓库（无需凭证）</option>
                    <option
                        v-for="credential in credentials"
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
                <small v-if="credentialId || !useGitHubRelease">
                    私仓请选择与仓库主机及端口匹配的 HTTPS 凭证，并指定分支或
                    Tag。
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
                    <option v-if="useGitHubRelease" value="RELEASE">
                        正式 Release
                    </option>
                    <option value="TAG">指定 Tag</option>
                    <option v-if="useGitHubRelease" value="LATEST_TAG">
                        自动发现最高稳定 Tag
                    </option>
                    <option value="BRANCH">指定分支</option>
                    <option v-if="useGitHubRelease" value="FALLBACK">
                        Release → Tag → 分支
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
            <label v-if="supportsReleaseOptions">
                SPK 附件后缀（可选）
                <input
                    v-model="releaseAssetSuffix"
                    maxlength="128"
                    placeholder="例如 -geminilake.spk"
                />
            </label>
            <label>
                部署策略
                <select v-model="deploymentPolicy">
                    <option value="NATIVE_PREFERRED">原生优先</option>
                    <option value="NATIVE_ONLY">必须原生</option>
                    <option value="CONTAINER_ALLOWED">允许容器运行</option>
                </select>
            </label>
            <div class="project-actions">
                <button type="submit" :disabled="busy || invalidCredential">
                    {{ busy ? "查询中…" : "预览当前配置" }}
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy || invalidCredential || !name.trim()"
                    @click="saveProject"
                >
                    保存项目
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
                {{ candidate.checkedAt }}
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
        </p>
        <section v-if="analysis">
            <h3>仓库分析</h3>
            <p>
                提交 <code>{{ analysis.commitSha }}</code>
            </p>
            <p>构建文件：{{ analysis.evidence.join("、") || "未识别" }}</p>
            <p>候选模板：{{ analysis.templates.join("、") || "待人工确认" }}</p>
            <p v-if="analysis.containerBuildFiles?.length">
                容器镜像定义 {{ analysis.containerBuildFiles.join("、") }}
            </p>
            <p v-if="analysis.composeFiles?.length">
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
            </li>
        </ul>
        <p v-if="importResult" role="status">{{ importResult }}</p>
        <details v-if="selectedId && (failures.length || failureHistoryError)">
            <summary>检测失败历史</summary>
            <p v-if="failureHistoryError" role="alert">
                {{ failureHistoryError }}
            </p>
            <ul>
                <li v-for="failure in failures" :key="failure.id">
                    <time :datetime="failure.occurredAt">{{
                        failure.occurredAt
                    }}</time>
                    · {{ failure.message }}（{{ failure.errorCode }}）
                </li>
            </ul>
        </details>
    </section>
</template>

<style scoped>
.project-selector,
.project-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
}
.project-selector label {
    display: grid;
    gap: 6px;
    width: min(100%, 20rem);
}
.schedule-form {
    margin-top: 1.25rem;
    padding-top: 1.25rem;
    border-top: 1px solid #dde6e8;
}
.preview-form {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 18rem), 1fr));
    gap: 16px;
}
.preview-form label {
    display: grid;
    gap: 6px;
}
.project-actions {
    grid-column: 1 / -1;
}
.preview-form input,
.preview-form select {
    padding: 9px;
    border: 1px solid #ccd8df;
    border-radius: 6px;
    font: inherit;
}
code {
    overflow-wrap: anywhere;
}
</style>
