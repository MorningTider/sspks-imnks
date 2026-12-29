<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from "vue";
import {
    createSavedCatalogPage,
    createTemporaryCatalogPage,
    createUploadedCatalogPage,
    readCatalogPageFile,
    type ExternalCatalogPageEntry,
    importExternalPackage,
    importRemoteExternalPackage,
    saveExternalSourceConfiguration,
    importSavedExternalPackage,
    importExternalMatrixPackage,
    loadExternalCatalogMatrix,
    saveExternalCatalogMatrix,
    type CatalogTarget,
    type ExternalPackage,
    type ExternalSourceConfiguration,
} from "../api/externalSources";
import InventoryTargetPicker from "./InventoryTargetPicker.vue";
import {
    useTargetProfile,
    type InventoryProfile,
} from "../utils/targetProfile";
import { modelArchitecture } from "../utils/dsmTarget";
import ExternalFeedPanel from "./ExternalFeedPanel.vue";
import FeedCoveragePanel from "./FeedCoveragePanel.vue";
import ExternalHealthPanel from "./ExternalHealthPanel.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import AdminPagination from "./AdminPagination.vue";
import { requestPage, useAdminPage } from "../utils/adminPage";

const file = ref<File>();
const sourceUrl = ref("");
const sourceName = ref("");
const editorOpen = ref(false);
const editorMode = ref<"new" | "edit" | "temporary">("new");
const editorTitle = computed(
    () =>
        ({
            new: "新增套件源",
            edit: "编辑套件源",
            temporary: "临时读取套件源",
        })[editorMode.value],
);
const editingId = ref("");
const editingUrl = ref("");
const editingFirmware = ref("");
const editingModel = ref("");
const originalModel = ref("");
const currentModel = ref("");
const legacySource = computed(
    () => editorMode.value === "edit" && !originalModel.value,
);
function fillSourceTarget(profile: InventoryProfile) {
    editingModel.value = profile.model;
    editingFirmware.value = profile.firmware;
}
const saving = ref(false);
const editorError = ref("");
const view = ref<"sources" | "saved" | "temporary" | "upload">("sources");
const activeSource = ref<ExternalSourceConfiguration>();
const selectedConfiguration = computed(() => activeSource.value?.id ?? "");
const sourceKeyword = ref("");
let appliedSourceKeyword = "";
const {
    data: sourcePage,
    busy: loadingSources,
    error: configurationError,
    total: sourceTotal,
    page: sourcePageNumber,
    pageCount: sourcePageCount,
    pageSize: sourcePageSize,
    load: loadSourcePage,
} = useAdminPage((page) =>
    requestPage<ExternalSourceConfiguration & { feedPriority?: number | null }>(
        "/api/admin/sources/configurations/page",
        page,
        { keyword: appliedSourceKeyword },
    ),
);
function searchSources() {
    appliedSourceKeyword = sourceKeyword.value;
    return loadSourcePage(1);
}
const configurationNotice = ref("");
const defaultTarget = useTargetProfile();
const feedPanel = ref<InstanceType<typeof ExternalFeedPanel>>();
const coveragePanel = ref<InstanceType<typeof FeedCoveragePanel>>();
function showCoverage() {
    return coveragePanel.value?.show();
}
const healthPanel = ref<InstanceType<typeof ExternalHealthPanel>>();
function configureHealth(source: ExternalSourceConfiguration) {
    healthPanel.value?.configure(source);
}
function configureFeed(source: ExternalSourceConfiguration) {
    feedPanel.value?.configure(source);
}
function showFeeds() {
    const source = sourcePage.value?.items[0];
    feedPanel.value?.showPreview(source?.firmware ?? "", source?.model ?? "");
}
async function feedSaved(message: string) {
    configurationNotice.value = message;
    await loadSourcePage();
}
const firmware = ref("");
const sourceToken = ref("");
const clearToken = ref(false);
const previewConfiguration = ref("");
const useDownloadToken = ref(false);
const currentCatalog = ref("");
const defaultCatalog = ref("");
const matrixActive = ref(false);
const selectedRow = ref<ExternalCatalogPageEntry>();
const packageFile = ref<File>();
const redistributionConfirmed = ref(false);
watch(selectedRow, () => {
    redistributionConfirmed.value = false;
    useDownloadToken.value = false;
});
const notice = ref("");
const importing = ref(false);
const busy = ref(false);
const error = ref("");
const loadingMatrix = ref(false);
const filter = ref("");
const catalogHeading = ref<HTMLElement>();
const packageDetail = ref<ExternalPackage>();
const detailOpen = ref(false);
const matrixTargets = ref<CatalogTarget[]>([]);
const matrixError = ref("");
const matrixNotice = ref("");
const matrixTargetIndex = ref(0);
const matrixRedistribution = ref(false);
const matrixDownloadToken = ref(false);
const selectedMatch = computed(() =>
    matrixActive.value ? selectedRow.value : undefined,
);
let appliedKeyword = "";
const {
    data: catalogPage,
    busy: catalogLoading,
    error: catalogError,
    total: catalogTotal,
    page,
    pageCount,
    pageSize,
    load: queryCatalogPage,
} = useAdminPage((page) =>
    requestPage<ExternalCatalogPageEntry>(
        "/api/admin/sources/catalog-pages/" +
            encodeURIComponent(currentCatalog.value),
        page,
        { keyword: appliedKeyword },
    ),
);

function showPackageDetail(item: ExternalPackage) {
    packageDetail.value = item;
    detailOpen.value = true;
}

function loadCatalogPage(page: number) {
    selectedRow.value = undefined;
    return queryCatalogPage(page);
}

function searchCatalog() {
    appliedKeyword = filter.value.trim();
    return loadCatalogPage(1);
}

async function moveCatalogPage(page: number) {
    await loadCatalogPage(page);
    catalogHeading.value?.scrollIntoView({ block: "nearest" });
}

async function showDefaultCatalog() {
    matrixActive.value = false;
    currentCatalog.value = defaultCatalog.value;
    filter.value = "";
    if (currentCatalog.value) await searchCatalog();
}

function displaySize(bytes: number | null) {
    if (bytes === null) return "未声明";
    return bytes < 1024 * 1024
        ? (bytes / 1024).toFixed(1) + " KiB"
        : (bytes / (1024 * 1024)).toFixed(1) + " MiB";
}

watch(selectedMatch, () => {
    matrixTargetIndex.value = 0;
    matrixRedistribution.value = false;
    matrixDownloadToken.value = false;
    matrixNotice.value = "";
});

async function importMatrixSelection() {
    const match = selectedMatch.value;
    const target = match?.targets[matrixTargetIndex.value];
    const id = selectedConfiguration.value;
    if (
        !id ||
        !match ||
        !target ||
        !matrixRedistribution.value ||
        busy.value ||
        importing.value
    )
        return;
    importing.value = true;
    matrixError.value = "";
    matrixNotice.value = "";
    try {
        await importExternalMatrixPackage(
            id,
            target,
            match.item,
            matrixDownloadToken.value,
        );
        matrixNotice.value = "套件已校验并导入草稿。";
        matrixRedistribution.value = false;
    } catch (failure) {
        matrixError.value =
            failure instanceof Error ? failure.message : "无法导入套件变体。";
    } finally {
        importing.value = false;
    }
}

async function restoreMatrix() {
    resetMatrix();
    const id = selectedConfiguration.value;
    if (!id) return;
    loadingMatrix.value = true;
    try {
        const saved = await loadExternalCatalogMatrix(id);
        if (saved && selectedConfiguration.value === id)
            matrixTargets.value = saved;
    } catch (failure) {
        if (selectedConfiguration.value !== id) return;
        matrixError.value =
            failure instanceof Error ? failure.message : "无法读取目标矩阵。";
    } finally {
        loadingMatrix.value = false;
    }
}

function resetMatrix() {
    matrixTargets.value = [];
    matrixError.value = "";
    matrixNotice.value = "";
}

function addMatrixTarget() {
    matrixTargets.value.push({
        unique: "",
        arch: "",
        firmware: firmware.value,
    });
}

function removeMatrixTarget(index: number) {
    matrixTargets.value.splice(index, 1);
}

async function queryMatrix() {
    await submitMatrix(false);
}

async function saveMatrix() {
    await submitMatrix(true);
}

async function submitMatrix(save: boolean) {
    const id = selectedConfiguration.value;
    const saved = activeSource.value;
    if (busy.value || importing.value || !saved) return;
    matrixError.value = "";
    matrixNotice.value = "";
    if (
        saved.url !== sourceUrl.value ||
        saved.firmware !== firmware.value ||
        sourceToken.value ||
        clearToken.value
    ) {
        matrixError.value = "请先保存套件源修改。";
        return;
    }
    busy.value = true;
    try {
        if (save) {
            const targets = await saveExternalCatalogMatrix(
                id,
                matrixTargets.value,
            );
            if (targets) matrixTargets.value = targets;
            matrixNotice.value = "目标矩阵已保存。";
        } else {
            const id = await createSavedCatalogPage(
                saved.id,
                matrixTargets.value,
            );
            if (!id) throw new Error("无法创建合并目录。");
            currentCatalog.value = id;
            matrixActive.value = true;
            filter.value = "";
            await searchCatalog();
            void nextTick(() =>
                catalogHeading.value?.scrollIntoView({ block: "nearest" }),
            );
        }
    } catch (failure) {
        matrixError.value =
            failure instanceof Error ? failure.message : "无法处理目标矩阵。";
    } finally {
        busy.value = false;
    }
}

const maxCatalogBytes = 2 * 1024 * 1024;

function fillEditor(
    mode: typeof editorMode.value,
    source?: ExternalSourceConfiguration,
) {
    editorMode.value = mode;
    editingId.value = source?.id ?? "";
    sourceName.value = source?.name ?? "";
    editingUrl.value = source?.url ?? "";
    editingFirmware.value = source?.firmware ?? "";
    originalModel.value = source?.model ?? "";
    editingModel.value = originalModel.value;
    const profiles = defaultTarget.value?.profiles;
    if (!source && profiles?.length === 1) fillSourceTarget(profiles[0]);
    sourceToken.value = "";
    clearToken.value = false;
    editorError.value = "";
    editorOpen.value = true;
}

function openNewSource() {
    fillEditor("new");
}

function openTemporarySource() {
    fillEditor("temporary");
}

function editSource(source: ExternalSourceConfiguration) {
    fillEditor("edit", source);
}

function returnToSources() {
    view.value = "sources";
    activeSource.value = undefined;
    resetPreview();
    resetMatrix();
    file.value = undefined;
}

function openUpload() {
    view.value = "upload";
}

async function openSourceCatalog(source: ExternalSourceConfiguration) {
    view.value = "saved";
    activeSource.value = source;
    sourceUrl.value = source.url;
    firmware.value = source.firmware;
    currentModel.value = source.model ?? "";
    await Promise.all([fetchCatalog(), restoreMatrix()]);
}

async function saveConfiguration() {
    if (saving.value) return;
    if (
        (!legacySource.value || editingModel.value) &&
        !modelArchitecture(editingModel.value)
    ) {
        editorError.value = "请选择已同步设备或填写完整的群晖机型标识。";
        return;
    }
    if (editorMode.value === "temporary") {
        view.value = "temporary";
        activeSource.value = undefined;
        sourceUrl.value = editingUrl.value;
        firmware.value = editingFirmware.value;
        currentModel.value = editingModel.value;
        resetMatrix();
        editorOpen.value = false;
        await fetchCatalog();
        return;
    }
    editorError.value = "";
    saving.value = true;
    try {
        const saved = await saveExternalSourceConfiguration(editingId.value, {
            name: sourceName.value,
            url: editingUrl.value,
            firmware: editingFirmware.value,
            model: editingModel.value || null,
            token: clearToken.value ? "" : sourceToken.value || undefined,
        });
        if (saved) {
            const wasOpen = activeSource.value?.id === saved.id;
            await loadSourcePage();
            configurationNotice.value = "套件源已保存。";
            sourceToken.value = "";
            clearToken.value = false;
            editorOpen.value = false;
            if (wasOpen) await openSourceCatalog(saved);
        }
    } catch (failure) {
        editorError.value =
            failure instanceof Error ? failure.message : "无法保存套件源。";
    } finally {
        saving.value = false;
    }
}

onMounted(() => loadSourcePage(1));

function selectFile(event: Event) {
    const input = event.target as HTMLInputElement;
    file.value = input.files?.[0];
    resetPreview();
}

function resetPreview() {
    previewConfiguration.value = "";
    currentCatalog.value = "";
    defaultCatalog.value = "";
    matrixActive.value = false;
    filter.value = "";
    selectedRow.value = undefined;
    packageFile.value = undefined;
    notice.value = "";
    error.value = "";
}

async function fetchCatalog() {
    if (busy.value || importing.value || catalogLoading.value) return;
    resetPreview();
    file.value = undefined;
    busy.value = true;
    try {
        const saved = activeSource.value;
        const id = saved
            ? await createSavedCatalogPage(saved.id)
            : await createTemporaryCatalogPage(
                  sourceUrl.value,
                  firmware.value,
                  currentModel.value,
              );
        if (!id) throw new Error("远程套件目录为空。");
        previewConfiguration.value = saved?.id ?? "";
        defaultCatalog.value = id;
        currentCatalog.value = id;
        await searchCatalog();
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法读取远程套件目录。";
    } finally {
        busy.value = false;
    }
}

async function preview() {
    const catalog = file.value;
    if (!catalog || busy.value || importing.value) return;
    resetPreview();
    if (catalog.size > maxCatalogBytes) {
        error.value = "目录文件不能超过 2 MiB。";
        return;
    }
    busy.value = true;
    try {
        const id = await createUploadedCatalogPage(catalog);
        if (!id) throw new Error("无法读取套件目录。");
        defaultCatalog.value = id;
        currentCatalog.value = id;
        await searchCatalog();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取套件目录。";
    } finally {
        busy.value = false;
    }
}

function selectPackageFile(event: Event) {
    packageFile.value = (event.target as HTMLInputElement).files?.[0];
}

async function importPackage(remote: boolean) {
    const row = selectedRow.value;
    const spk = packageFile.value;
    if (
        !row ||
        !currentCatalog.value ||
        importing.value ||
        catalogLoading.value
    )
        return;
    if (remote ? !redistributionConfirmed.value : !spk) return;
    importing.value = true;
    error.value = "";
    notice.value = "";
    try {
        if (remote && previewConfiguration.value && useDownloadToken.value) {
            await importSavedExternalPackage(
                previewConfiguration.value,
                row.index,
                row.item,
            );
        } else {
            const catalog =
                file.value ?? (await readCatalogPageFile(currentCatalog.value));
            if (remote) await importRemoteExternalPackage(catalog, row.index);
            else if (spk) await importExternalPackage(catalog, row.index, spk);
        }
        notice.value = "套件已通过校验并导入，可在安装包管理中查看。";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法导入套件。";
    } finally {
        importing.value = false;
    }
}
</script>

<template>
    <section v-if="view === 'sources'" class="card" :aria-busy="loadingSources">
        <div class="section-head config-list-header">
            <h2>已配置的套件源</h2>
            <div class="row-actions">
                <button type="button" class="secondary" @click="showFeeds">
                    预览聚合
                </button>
                <button type="button" class="secondary" @click="showCoverage">
                    核对已安装套件
                </button>
                <button type="button" class="secondary" @click="openUpload">
                    上传目录 JSON
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy || importing"
                    @click="openTemporarySource"
                >
                    临时读取
                </button>
                <button
                    type="button"
                    :disabled="busy || importing"
                    @click="openNewSource"
                >
                    新增套件源
                </button>
            </div>
        </div>
        <p>
            启用实时聚合后，群晖刷新时才查询第三方目录，无需设置定时同步或导入安装包。已有的同步计划请在调度任务中单独管理。
        </p>
        <form class="admin-list-filters" @submit.prevent="searchSources">
            <label class="list-keyword">
                搜索套件源
                <input
                    v-model="sourceKeyword"
                    type="search"
                    placeholder="源名称、地址或 DSM 版本"
                />
            </label>
            <button type="submit" :disabled="loadingSources">查询</button>
        </form>
        <p v-if="configurationNotice" role="status">
            {{ configurationNotice }}
        </p>
        <p v-if="loadingSources" role="status">正在读取套件源…</p>
        <p v-else-if="configurationError" class="error" role="alert">
            {{ configurationError }}
        </p>
        <p v-else-if="!sourceTotal" class="empty">没有符合条件的套件源。</p>
        <div v-if="sourceTotal" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">名称</th>
                        <th scope="col">HTTPS 地址</th>
                        <th scope="col">DSM 版本</th>
                        <th scope="col">实时聚合</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="source in sourcePage?.items" :key="source.id">
                        <th scope="row">
                            <button
                                type="button"
                                class="secondary source-name"
                                :disabled="busy || loadingMatrix || importing"
                                @click="openSourceCatalog(source)"
                            >
                                {{ source.name }}
                            </button>
                        </th>
                        <td>{{ source.url }}</td>
                        <td>
                            {{ source.model || "旧版目标" }} ·
                            {{ source.firmware }}
                        </td>
                        <td>
                            {{
                                source.feedPriority == null
                                    ? "未启用"
                                    : "优先级 " + source.feedPriority
                            }}
                        </td>
                        <td>
                            <div class="row-actions config-row-actions">
                                <button
                                    type="button"
                                    :disabled="busy || importing"
                                    @click="openSourceCatalog(source)"
                                >
                                    查看套件
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy || importing"
                                    @click="configureFeed(source)"
                                    :aria-label="source.name + ' 实时聚合'"
                                >
                                    实时聚合
                                </button>
                                <button
                                    v-if="source.feedPriority != null"
                                    type="button"
                                    class="secondary"
                                    :disabled="busy || importing"
                                    @click="configureHealth(source)"
                                    :aria-label="source.name + ' 健康巡检'"
                                >
                                    健康巡检
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy || importing"
                                    @click="editSource(source)"
                                >
                                    编辑
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="第三方套件源分页"
            :page="sourcePageNumber"
            :page-count="sourcePageCount"
            :page-size="sourcePageSize"
            :total="sourceTotal"
            :busy="loadingSources"
            @update:page="loadSourcePage"
        />
    </section>
    <section v-else class="card source-heading">
        <div class="section-head">
            <div>
                <h2>
                    {{
                        activeSource?.name ??
                        (view === "upload" ? "上传目录 JSON" : "临时套件源")
                    }}
                </h2>
                <p v-if="view !== 'upload'">
                    {{ sourceUrl }} ·
                    <template v-if="matrixActive">按目标矩阵查询</template>
                    <template v-else
                        >{{
                            currentModel ||
                            defaultTarget?.legacyModel ||
                            "旧版目标"
                        }}
                        · DSM {{ firmware }}</template
                    >
                </p>
            </div>
            <div class="row-actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy || loadingMatrix || importing"
                    @click="returnToSources"
                >
                    返回套件源列表
                </button>
                <button
                    v-if="activeSource"
                    type="button"
                    class="secondary"
                    :disabled="busy || loadingMatrix || importing"
                    @click="editSource(activeSource)"
                >
                    编辑套件源
                </button>
                <button
                    v-if="view !== 'upload'"
                    type="button"
                    :disabled="busy || importing"
                    @click="fetchCatalog"
                >
                    刷新套件
                </button>
            </div>
        </div>
        <p v-if="configurationNotice && activeSource" role="status">
            {{ configurationNotice }}
        </p>
        <p v-if="busy && view !== 'upload'" role="status">正在读取源内套件…</p>
    </section>
    <AdminFormDialog v-model="editorOpen" :title="editorTitle" :busy="saving">
        <form class="source-editor" @submit.prevent="saveConfiguration">
            <p v-if="editorMode === 'edit'">
                修改地址、机型、DSM
                版本或令牌后，需重新启用实时聚合。已保存的多机型矩阵保持不变。
            </p>
            <p v-if="editorError" class="error" role="alert">
                {{ editorError }}
            </p>
            <label v-if="editorMode !== 'temporary'">
                套件源名称
                <input
                    v-model.trim="sourceName"
                    maxlength="120"
                    required
                    :disabled="saving"
                />
            </label>
            <label>
                套件源 HTTPS 地址
                <input
                    v-model.trim="editingUrl"
                    type="url"
                    maxlength="2048"
                    pattern="https:.+"
                    required
                    :disabled="saving"
                />
            </label>
            <InventoryTargetPicker
                v-if="!saving"
                :profiles="defaultTarget?.profiles"
                @select="fillSourceTarget"
            />
            <label>
                默认查询机型
                <input
                    v-model.trim="editingModel"
                    :required="!legacySource"
                    :disabled="saving"
                    maxlength="114"
                    :placeholder="
                        legacySource
                            ? '留空沿用旧版目标'
                            : '群晖清单中的完整机型标识'
                    "
                />
            </label>
            <p v-if="modelArchitecture(editingModel)">
                目标架构 {{ modelArchitecture(editingModel) }}
            </p>
            <p v-else-if="legacySource && !editingModel">
                沿用历史目标 {{ defaultTarget?.legacyModel }}。
            </p>
            <p>
                查询会将机型、架构和 DSM
                版本发送给此套件源。填写设备清单只会复制这三项。
            </p>
            <label>
                DSM 版本
                <input
                    v-model.trim="editingFirmware"
                    pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                    required
                    placeholder="例如 7.4-90080"
                    :disabled="saving"
                />
            </label>
            <label v-if="editorMode !== 'temporary'">
                目录 Bearer Token（选填）
                <input
                    v-model.trim="sourceToken"
                    type="password"
                    autocomplete="new-password"
                    maxlength="4096"
                    :disabled="saving || clearToken"
                    :placeholder="
                        editorMode === 'edit'
                            ? '留空保留，修改地址时需重新填写'
                            : ''
                    "
                />
            </label>
            <label v-if="editorMode === 'edit'" class="source-clear-token">
                <input
                    v-model="clearToken"
                    type="checkbox"
                    :disabled="saving"
                />
                清除已保存的令牌
            </label>
            <div class="row-actions source-editor-actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="saving"
                    @click="editorOpen = false"
                >
                    取消
                </button>
                <button type="submit" :disabled="saving">
                    {{ editorMode === "temporary" ? "读取目录" : "保存套件源" }}
                </button>
            </div>
        </form>
    </AdminFormDialog>
    <form v-if="view === 'upload'" class="card" @submit.prevent="preview">
        <h2>预览第三方套件目录</h2>
        <p>上传套件源返回的 DSM 目录 JSON，核对包名、版本和校验值。</p>
        <label class="catalog-picker"
            >目录文件
            <input
                type="file"
                accept=".json,application/json"
                required
                :disabled="busy || importing"
                @change="selectFile"
            />
        </label>
        <button type="submit" :disabled="!file || busy || importing">
            {{ busy ? "正在读取…" : "预览目录" }}
        </button>
    </form>
    <p v-if="error" class="error" role="alert">
        {{ error }}
    </p>
    <details v-if="activeSource" class="card">
        <summary>DSM 目标矩阵</summary>
        <p>
            填入清单只更新表单。查询时会将各行的机型、架构和 DSM
            版本发送给此套件源。要移除自动发布规则仍在使用的目标，请先在「定时发现」更新或移除对应规则。
        </p>
        <p v-if="loadingMatrix" role="status">正在读取目标矩阵…</p>
        <form @submit.prevent="queryMatrix">
            <fieldset
                v-for="(target, index) in matrixTargets"
                :key="index"
                class="matrix-target"
                :disabled="busy || loadingMatrix || importing"
            >
                <legend>目标 {{ index + 1 }}</legend>
                <InventoryTargetPicker
                    :profiles="defaultTarget?.profiles"
                    @select="
                        (p) =>
                            Object.assign(target, {
                                unique: p.model,
                                arch: p.arch,
                                firmware: p.firmware,
                            })
                    "
                />
                <label
                    >机型标识<input
                        v-model.trim="target.unique"
                        required
                        maxlength="114"
                /></label>
                <label
                    >架构<input
                        v-model.trim="target.arch"
                        required
                        maxlength="40"
                /></label>
                <label
                    >DSM 版本<input
                        v-model.trim="target.firmware"
                        required
                        pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                /></label>
                <button
                    type="button"
                    class="secondary"
                    @click="removeMatrixTarget(index)"
                >
                    移除
                </button>
            </fieldset>
            <div class="row-actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        matrixTargets.length >= 4 ||
                        busy ||
                        loadingMatrix ||
                        importing
                    "
                    @click="addMatrixTarget"
                >
                    添加目标
                </button>
                <button
                    type="submit"
                    :disabled="
                        !matrixTargets.length ||
                        busy ||
                        loadingMatrix ||
                        importing
                    "
                >
                    查询并合并目录
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        !matrixTargets.length ||
                        busy ||
                        loadingMatrix ||
                        importing
                    "
                    @click="saveMatrix"
                >
                    保存目标矩阵
                </button>
            </div>
        </form>
        <p v-if="matrixNotice && !matrixActive" role="status">
            {{ matrixNotice }}
        </p>
        <p v-if="matrixError && !matrixActive" class="error" role="alert">
            {{ matrixError }}
        </p>
    </details>
    <section v-if="currentCatalog" class="card" :aria-busy="busy">
        <div ref="catalogHeading" class="section-head">
            <div>
                <h2>
                    {{
                        matrixActive
                            ? "合并目录"
                            : view === "upload"
                              ? "预览结果"
                              : "SPK 套件"
                    }}
                </h2>
                <small
                    >{{ catalogTotal }}
                    {{ matrixActive ? "个套件变体" : "个套件" }}</small
                >
            </div>
            <button
                v-if="matrixActive"
                type="button"
                class="secondary"
                :disabled="busy || importing"
                @click="showDefaultCatalog"
            >
                返回默认目录
            </button>
        </div>
        <form class="admin-list-filters" @submit.prevent="searchCatalog">
            <label class="list-keyword">
                搜索套件
                <input
                    type="search"
                    v-model="filter"
                    :disabled="importing"
                    placeholder="名称、套件 ID、版本或架构"
                />
            </label>
            <button
                type="submit"
                :disabled="busy || catalogLoading || importing"
            >
                查询
            </button>
        </form>
        <p v-if="catalogError" class="error" role="alert">{{ catalogError }}</p>
        <p v-else-if="catalogLoading" role="status">正在读取目录…</p>
        <p v-else-if="!catalogTotal">
            {{ appliedKeyword ? "没有匹配的套件。" : "目录没有套件。" }}
        </p>
        <div v-else class="catalog-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">选择</th>
                        <th scope="col">套件</th>
                        <th scope="col">版本</th>
                        <th scope="col">大小</th>
                        <th v-if="matrixActive" scope="col">架构 / 目标</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="row in catalogPage?.items" :key="row.index">
                        <td>
                            <input
                                v-model="selectedRow"
                                type="radio"
                                name="external-package"
                                :value="row"
                                :aria-label="`选择 ${row.item.displayName} ${row.item.version}${row.arch ? ' ' + row.arch : ''}`"
                                :disabled="!row.item.md5 || busy || importing"
                            />
                        </td>
                        <td>
                            <strong>{{ row.item.displayName }}</strong>
                            <small>{{ row.item.packageId }}</small>
                        </td>
                        <td>{{ row.item.version }}</td>
                        <td>{{ displaySize(row.item.size) }}</td>
                        <td v-if="matrixActive">
                            {{ row.arch }}
                            <small>{{
                                row.targets
                                    .map(
                                        (target) =>
                                            target.unique +
                                            " · " +
                                            target.firmware,
                                    )
                                    .join("、")
                            }}</small>
                        </td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                :aria-label="`查看 ${row.item.displayName} 的详情`"
                                @click="showPackageDetail(row.item)"
                            >
                                详情
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="套件分页"
            :page="page"
            :page-count="pageCount"
            :page-size="pageSize"
            :total="catalogTotal"
            :busy="importing || busy || catalogLoading"
            @update:page="moveCatalogPage"
        />
        <form
            v-if="selectedRow && !matrixActive"
            @submit.prevent="importPackage(false)"
        >
            <label class="catalog-picker">
                本地 SPK 文件
                <input
                    type="file"
                    accept=".spk"
                    required
                    :disabled="importing"
                    @change="selectPackageFile"
                />
            </label>
            <button type="submit" :disabled="!packageFile || importing">
                {{ importing ? "正在核对并导入…" : "导入安装包" }}
            </button>
        </form>
        <form
            v-if="selectedRow && !matrixActive"
            @submit.prevent="importPackage(true)"
        >
            <label>
                <input
                    v-model="redistributionConfirmed"
                    type="checkbox"
                    required
                    :disabled="importing"
                />
                我确认拥有此套件的再分发权限
            </label>
            <label v-if="previewConfiguration" class="download-credential">
                <input
                    v-model="useDownloadToken"
                    type="checkbox"
                    :disabled="importing"
                />
                为同源文件下载使用套件源令牌
            </label>
            <button
                type="submit"
                :disabled="importing || !redistributionConfirmed"
            >
                下载并导入草稿
            </button>
        </form>
        <p v-if="notice" role="status">{{ notice }}</p>
        <form
            v-if="selectedMatch"
            class="matrix-import"
            @submit.prevent="importMatrixSelection"
        >
            <label class="catalog-picker">
                重新查询的 DSM 目标
                <select
                    v-model="matrixTargetIndex"
                    :disabled="busy || loadingMatrix || importing"
                >
                    <option
                        v-for="(target, index) in selectedMatch.targets"
                        :key="index"
                        :value="index"
                    >
                        {{ target.unique }} · {{ target.firmware }}
                    </option>
                </select>
            </label>
            <label class="download-credential">
                <input
                    v-model="matrixRedistribution"
                    type="checkbox"
                    required
                    :disabled="busy || loadingMatrix || importing"
                />
                我确认拥有此套件的再分发权限
            </label>
            <label class="download-credential">
                <input
                    v-model="matrixDownloadToken"
                    type="checkbox"
                    :disabled="busy || loadingMatrix || importing"
                />
                为同源文件下载使用套件源令牌
            </label>
            <button
                type="submit"
                :disabled="busy || importing || !matrixRedistribution"
            >
                {{ importing ? "正在下载并校验…" : "下载并导入草稿" }}
            </button>
        </form>
        <p v-if="matrixActive && matrixError" class="error" role="alert">
            {{ matrixError }}
        </p>
        <p v-if="matrixActive && matrixNotice" role="status">
            {{ matrixNotice }}
        </p>
    </section>
    <AdminFormDialog
        v-model="detailOpen"
        :title="(packageDetail?.displayName ?? '') + ' · 套件详情'"
    >
        <dl v-if="packageDetail" class="package-details">
            <dt>套件 ID</dt>
            <dd>{{ packageDetail.packageId }}</dd>
            <dt>版本</dt>
            <dd>{{ packageDetail.version }}</dd>
            <dt>大小</dt>
            <dd>
                {{ packageDetail.size?.toLocaleString() ?? "未声明"
                }}{{ packageDetail.size === null ? "" : " 字节" }}
            </dd>
            <dt>MD5</dt>
            <dd>
                <code>{{ packageDetail.md5 ?? "未声明" }}</code>
            </dd>
            <dt>下载地址</dt>
            <dd>{{ packageDetail.downloadUrl }}</dd>
        </dl>
    </AdminFormDialog>
    <ExternalFeedPanel
        :target="defaultTarget"
        ref="feedPanel"
        @saved="feedSaved"
    />
    <ExternalHealthPanel ref="healthPanel" />
    <FeedCoveragePanel ref="coveragePanel" />
</template>

<style scoped>
.source-name.secondary {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--admin-accent);
    text-align: left;
}
.source-name.secondary:hover {
    background: transparent;
    text-decoration: underline;
}
.source-heading p {
    margin: 4px 0 0;
    overflow-wrap: anywhere;
}
.source-editor {
    display: grid;
    gap: 14px;
}
.source-editor > label {
    display: grid;
    gap: 6px;
}
.source-editor > .source-clear-token {
    display: flex;
    align-items: center;
}
.source-editor-actions {
    justify-content: flex-end;
}

.matrix-import {
    margin-top: 16px;
}
.matrix-target {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 8px;
    margin: 12px 0;
    border: 1px solid var(--admin-border);
    border-radius: 8px;
}
.matrix-target label {
    flex: 1 1 9rem;
    min-width: 0;
}
.download-credential {
    display: block;
    margin-block: 8px;
}
.catalog-picker {
    display: grid;
    gap: 6px;
    margin-bottom: 12px;
}
.catalog-table {
    overflow-x: auto;
}
.catalog-table th {
    white-space: nowrap;
}
.catalog-table td small {
    display: block;
}
.package-details {
    display: grid;
    grid-template-columns: max-content minmax(0, 1fr);
    gap: 8px 16px;
}
.package-details dd {
    margin: 0;
    overflow-wrap: anywhere;
}
</style>
