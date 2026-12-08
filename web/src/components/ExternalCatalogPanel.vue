<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    fetchExternalCatalog,
    importExternalPackage,
    importRemoteExternalPackage,
    listExternalSourceConfigurations,
    saveExternalSourceConfiguration,
    fetchSavedExternalCatalog,
    importSavedExternalPackage,
    importExternalMatrixPackage,
    queryExternalCatalogMatrix,
    loadExternalCatalogMatrix,
    saveExternalCatalogMatrix,
    type CatalogTarget,
    type CatalogMatch,
    previewExternalCatalog,
    type ExternalPackage,
    type ExternalSourceConfiguration,
} from "../api/externalSources";
import AdminFormDialog from "./AdminFormDialog.vue";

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
const saving = ref(false);
const loadingSources = ref(true);
const editorError = ref("");
const view = ref<"sources" | "saved" | "temporary" | "upload">("sources");
const selectedConfiguration = ref("");
const configurations = ref<ExternalSourceConfiguration[]>([]);
const activeSource = computed(() =>
    configurations.value.find(
        (item) => item.id === selectedConfiguration.value,
    ),
);
const configurationError = ref("");
const configurationNotice = ref("");
const firmware = ref("");
const sourceToken = ref("");
const clearToken = ref(false);
const previewConfiguration = ref("");
const useDownloadToken = ref(false);
const items = ref<ExternalPackage[] | null>(null);
const selectedIndex = ref<number>();
const packageFile = ref<File>();
const redistributionConfirmed = ref(false);
watch(selectedIndex, () => {
    redistributionConfirmed.value = false;
    useDownloadToken.value = false;
});
const notice = ref("");
const importing = ref(false);
const busy = ref(false);
const error = ref("");
const loadingMatrix = ref(false);
const filter = ref("");
const visiblePackages = computed(() => {
    const query = filter.value.trim().toLowerCase();
    return (items.value ?? [])
        .map((item, index) => ({ item, index }))
        .filter(
            ({ item }) =>
                !query ||
                [item.packageId, item.displayName, item.version].some((value) =>
                    value.toLowerCase().includes(query),
                ),
        );
});
const matrixTargets = ref<CatalogTarget[]>([]);
const matrixMatches = ref<CatalogMatch[]>();
const matrixError = ref("");
const matrixNotice = ref("");

const matrixSelection = ref<number>();
const matrixTargetIndex = ref(0);
const matrixRedistribution = ref(false);
const matrixDownloadToken = ref(false);
const selectedMatch = computed(() =>
    matrixSelection.value === undefined
        ? undefined
        : matrixMatches.value?.[matrixSelection.value],
);

watch(matrixMatches, () => {
    matrixSelection.value = undefined;
});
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
            match.entry,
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
    matrixTargets.value = firmware.value
        ? [
              {
                  unique: "synology_geminilake_920+",
                  arch: "geminilake",
                  firmware: firmware.value,
              },
          ]
        : [];
    matrixMatches.value = undefined;
    matrixError.value = "";
    matrixNotice.value = "";
}

function addMatrixTarget() {
    matrixTargets.value.push({
        unique: "",
        arch: "",
        firmware: firmware.value,
    });
    matrixMatches.value = undefined;
}

function removeMatrixTarget(index: number) {
    matrixTargets.value.splice(index, 1);
    matrixMatches.value = undefined;
}

async function queryMatrix() {
    await submitMatrix(false);
}

async function saveMatrix() {
    await submitMatrix(true);
}

async function submitMatrix(save: boolean) {
    const id = selectedConfiguration.value;
    const saved = configurations.value.find((item) => item.id === id);
    if (busy.value || importing.value || !saved) return;
    matrixMatches.value = undefined;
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
            matrixMatches.value =
                (await queryExternalCatalogMatrix(id, matrixTargets.value)) ??
                [];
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
    selectedConfiguration.value = "";
    resetPreview();
    resetMatrix();
    file.value = undefined;
}

function openUpload() {
    view.value = "upload";
}

async function openSourceCatalog(source: ExternalSourceConfiguration) {
    view.value = "saved";
    selectedConfiguration.value = source.id;
    sourceUrl.value = source.url;
    firmware.value = source.firmware;
    await Promise.all([fetchCatalog(), restoreMatrix()]);
}

async function saveConfiguration() {
    if (saving.value) return;
    if (editorMode.value === "temporary") {
        view.value = "temporary";
        selectedConfiguration.value = "";
        sourceUrl.value = editingUrl.value;
        firmware.value = editingFirmware.value;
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
            token: clearToken.value ? "" : sourceToken.value || undefined,
        });
        if (saved) {
            configurations.value = [
                ...configurations.value.filter((item) => item.id !== saved.id),
                saved,
            ].sort((left, right) => left.name.localeCompare(right.name));
            const wasOpen = selectedConfiguration.value === saved.id;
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

onMounted(async () => {
    try {
        configurations.value = (await listExternalSourceConfigurations()) ?? [];
    } catch (failure) {
        configurationError.value =
            failure instanceof Error
                ? failure.message
                : "无法读取已保存的套件源。";
    } finally {
        loadingSources.value = false;
    }
});

function selectFile(event: Event) {
    const input = event.target as HTMLInputElement;
    file.value = input.files?.[0];
    resetPreview();
}

function resetPreview() {
    previewConfiguration.value = "";
    useDownloadToken.value = false;
    items.value = null;
    filter.value = "";
    selectedIndex.value = undefined;
    packageFile.value = undefined;
    notice.value = "";
    error.value = "";
}

async function fetchCatalog() {
    if (busy.value || importing.value) return;
    resetPreview();
    file.value = undefined;
    busy.value = true;
    try {
        const saved = activeSource.value;
        const snapshot = saved
            ? await fetchSavedExternalCatalog(saved.id)
            : await fetchExternalCatalog(sourceUrl.value, firmware.value);
        if (!snapshot) throw new Error("远程套件目录为空。");
        const bytes = Uint8Array.from(atob(snapshot), (character) =>
            character.charCodeAt(0),
        );
        const catalog = new File([bytes], "remote-catalog.json", {
            type: "application/json",
        });
        items.value = (await previewExternalCatalog(catalog)) ?? [];
        file.value = catalog;
        previewConfiguration.value = saved?.id ?? "";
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
        items.value = (await previewExternalCatalog(catalog)) ?? [];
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
    const catalog = file.value;
    const index = selectedIndex.value;
    const spk = packageFile.value;
    if (!catalog || index === undefined || importing.value) return;
    if (remote ? !redistributionConfirmed.value : !spk) return;
    importing.value = true;
    error.value = "";
    notice.value = "";
    try {
        if (remote) {
            const item = items.value?.[index];
            if (previewConfiguration.value && useDownloadToken.value && item) {
                await importSavedExternalPackage(
                    previewConfiguration.value,
                    index,
                    item,
                );
            } else {
                await importRemoteExternalPackage(catalog, index);
            }
        } else if (spk) {
            await importExternalPackage(catalog, index, spk);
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
        <p v-if="configurationNotice" role="status">
            {{ configurationNotice }}
        </p>
        <p v-if="loadingSources" role="status">正在读取套件源…</p>
        <p v-else-if="configurationError" class="error" role="alert">
            {{ configurationError }}
        </p>
        <p v-else-if="!configurations.length" class="empty">
            暂无已保存的套件源。
        </p>
        <div v-if="configurations.length" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">名称</th>
                        <th scope="col">HTTPS 地址</th>
                        <th scope="col">DSM 版本</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="source in configurations" :key="source.id">
                        <th scope="row">
                            <button
                                type="button"
                                class="source-name"
                                :disabled="busy || loadingMatrix || importing"
                                @click="openSourceCatalog(source)"
                            >
                                {{ source.name }}
                            </button>
                        </th>
                        <td>{{ source.url }}</td>
                        <td>{{ source.firmware }}</td>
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
                    {{ sourceUrl }} · DS920+ · DSM {{ firmware }}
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
            <label>
                DS920+ 的 DSM 版本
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
    <section v-if="items" class="card">
        <div class="section-head">
            <h2>{{ view === "upload" ? "预览结果" : "SPK 套件" }}</h2>
            <span>{{ items.length }} 个条目</span>
        </div>
        <label v-if="items.length" class="catalog-picker source-search">
            搜索套件
            <input
                type="search"
                v-model="filter"
                placeholder="名称、套件 ID 或版本"
                @input="selectedIndex = undefined"
            />
        </label>
        <p v-if="!items.length">目录没有套件。</p>
        <p v-else-if="!visiblePackages.length">没有匹配的套件。</p>
        <div v-else class="catalog-table">
            <table>
                <thead>
                    <tr>
                        <th>选择</th>
                        <th>套件</th>
                        <th>版本</th>
                        <th>大小（字节）</th>
                        <th>MD5</th>
                        <th>下载地址</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="{ item, index } in visiblePackages" :key="index">
                        <td>
                            <input
                                v-model="selectedIndex"
                                type="radio"
                                name="external-package"
                                :value="index"
                                :aria-label="`选择 ${item.displayName} ${item.version}`"
                                :disabled="!item.md5 || importing"
                            />
                        </td>
                        <td>
                            <strong>{{ item.displayName }}</strong><small>{{
                                item.packageId
                            }}</small>
                        </td>
                        <td>{{ item.version }}</td>
                        <td>{{ item.size?.toLocaleString() ?? "未声明" }}</td>
                        <td>
                            <code>{{ item.md5 ?? "未声明" }}</code>
                        </td>
                        <td class="catalog-url">{{ item.downloadUrl }}</td>
                    </tr>
                </tbody>
            </table>
        </div>
        <form
            v-if="selectedIndex !== undefined"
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
            v-if="selectedIndex !== undefined"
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
    </section>
    <details v-if="activeSource" class="card">
        <summary>DSM 目标矩阵</summary>
        <p v-if="loadingMatrix" role="status">正在读取目标矩阵…</p>
        <form @submit.prevent="queryMatrix">
            <fieldset
                v-for="(target, index) in matrixTargets"
                :key="index"
                class="matrix-target"
                :disabled="busy || loadingMatrix || importing"
                @input="matrixMatches = undefined"
            >
                <legend>目标 {{ index + 1 }}</legend>
                <label
                    >机型标识<input
                        v-model.trim="target.unique"
                        required
                        maxlength="82"
                /></label>
                <label
                    >架构<input
                        v-model.trim="target.arch"
                        required
                        maxlength="32"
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
        <p v-if="matrixNotice" role="status">{{ matrixNotice }}</p>
        <p v-if="matrixError" class="error" role="alert">{{ matrixError }}</p>
        <p v-if="matrixMatches" role="status">
            {{ matrixMatches.length }} 个套件变体
        </p>
        <div v-if="matrixMatches?.length" class="catalog-table">
            <table>
                <thead>
                    <tr>
                        <th>选择</th>
                        <th>套件</th>
                        <th>版本</th>
                        <th>架构</th>
                        <th>MD5</th>
                        <th>匹配目标</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="(match, index) in matrixMatches" :key="index">
                        <td>
                            <input
                                type="radio"
                                name="matrix-package"
                                v-model="matrixSelection"
                                :value="index"
                                :aria-label="`选择 ${match.entry.displayName} ${match.entry.version} ${match.arch}`"
                                :disabled="
                                    !match.entry.md5 ||
                                    busy ||
                                    loadingMatrix ||
                                    importing
                                "
                            />
                        </td>
                        <td>{{ match.entry.displayName }}</td>
                        <td>{{ match.entry.version }}</td>
                        <td>{{ match.arch }}</td>
                        <td>
                            <code>{{ match.entry.md5 ?? "未声明" }}</code>
                        </td>
                        <td>
                            {{
                                match.targets
                                    .map(
                                        (target) =>
                                            target.unique +
                                            " · " +
                                            target.firmware,
                                    )
                                    .join("、")
                            }}
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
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
    </details>
</template>

<style scoped>
.source-name {
    padding: 0;
    border: 0;
    background: transparent;
    color: var(--admin-accent);
    text-align: left;
}
.source-name:hover {
    background: transparent;
    text-decoration: underline;
}
.source-heading p {
    margin: 4px 0 0;
    overflow-wrap: anywhere;
}
.source-search {
    max-width: 24rem;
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
.catalog-url {
    min-width: 14rem;
    overflow-wrap: anywhere;
}
</style>
