<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { request } from "../api/request";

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
    COMMIT_CHANGED: "提交已变",
    NO_CANDIDATE: "未发现候选",
};

const projects = ref<Project[]>([]);
const selectedId = ref("");
const name = ref("");
const repository = ref("");
const source = ref("RELEASE");
const gitRef = ref("");
const fallbackBranch = ref("");
const intervalMinutes = ref(0);
const scheduleNotice = ref("");
const scheduleLoaded = ref(false);
const candidate = ref<Candidate | null>(null);
const detectedProjectId = ref("");
const importResult = ref("");
const busy = ref(false);
const error = ref("");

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
        fallbackBranch:
            source.value === "FALLBACK" ? fallbackBranch.value.trim() : "",
    });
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
        const schedule = await request<{ intervalMinutes: number }>(
            schedulePath(id),
        );
        if (selectedId.value === id && schedule) {
            intervalMinutes.value = schedule.intervalMinutes;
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
        await request(schedulePath(id), {
            method: "PUT",
            body: new URLSearchParams({
                intervalMinutes: String(intervalMinutes.value),
            }),
        });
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
    gitRef.value = selected?.refName ?? "";
    fallbackBranch.value = selected?.fallbackBranch ?? "";
    scheduleLoaded.value = false;
    scheduleNotice.value = "";
    candidate.value = null;
    error.value = "";
    failures.value = [];
    failureHistoryError.value = "";
    if (selected) {
        await fetchCandidate(
            "/api/admin/upstream/projects/" +
                encodeURIComponent(selected.id) +
                "/candidate",
        );
        await Promise.all([
            loadFailures(selected.id),
            loadSchedule(selected.id),
        ]);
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
                    refName: gitRef.value,
                    fallbackBranch: fallbackBranch.value,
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

onMounted(loadProjects);
</script>

<template>
    <section class="card">
        <h2>上游版本预览</h2>
        <form class="preview-form" @submit.prevent="preview">
            <label>
                已保存项目
                <select
                    v-model="selectedId"
                    :disabled="busy"
                    @change="selectProject"
                >
                    <option value="">新配置</option>
                    <option
                        v-for="project in projects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <label>
                项目名称
                <input v-model="name" maxlength="120" />
            </label>
            <label>
                GitHub 仓库
                <input
                    v-model="repository"
                    required
                    type="url"
                    placeholder="https://github.com/owner/repository"
                />
            </label>
            <label>
                版本来源
                <select v-model="source">
                    <option value="RELEASE">正式 Release</option>
                    <option value="TAG">指定 Tag</option>
                    <option value="LATEST_TAG">自动发现最高稳定 Tag</option>
                    <option value="BRANCH">指定分支</option>
                    <option value="FALLBACK">Release → Tag → 分支</option>
                </select>
            </label>
            <label v-if="source !== 'RELEASE'">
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
            <button type="submit" :disabled="busy">
                {{ busy ? "查询中…" : "预览版本" }}
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="busy || !name.trim()"
                @click="saveProject"
            >
                保存配置
            </button>
            <button
                v-if="selectedId"
                type="button"
                class="secondary"
                :disabled="busy"
                @click="checkProject"
            >
                检测已保存配置
            </button>
        </form>
        <form
            v-if="selectedId"
            @submit.prevent="saveSchedule"
            class="preview-form"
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
            <p>填 0 跟随平台。自定义间隔由平台定时轮询执行。</p>
            <p v-if="scheduleNotice" role="status">{{ scheduleNotice }}</p>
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
.preview-form {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
}
.preview-form label {
    display: grid;
    gap: 6px;
}
.preview-form label:first-child {
    flex: 1 1 260px;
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
