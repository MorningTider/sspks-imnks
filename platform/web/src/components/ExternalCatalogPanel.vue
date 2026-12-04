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
    externalSourceSync,
    listExternalDraftRules,
    saveExternalDraftRule,
    deleteExternalDraftRule,
    type ExternalDraftRule,
    type ExternalSourceSync,
    queryExternalCatalogMatrix,
    loadExternalCatalogMatrix,
    saveExternalCatalogMatrix,
    type CatalogTarget,
    type CatalogMatch,
    previewExternalCatalog,
    type ExternalPackage,
    type ExternalSourceConfiguration,
} from "../api/externalSources";

const props = defineProps<{ scheduling?: boolean }>();

const file = ref<File>();
const sourceUrl = ref("");
const sourceName = ref("");
const selectedConfiguration = ref("");
const configurations = ref<ExternalSourceConfiguration[]>([]);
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

const syncState = ref<ExternalSourceSync>();
const syncInterval = ref<number | "">(0);
const syncError = ref("");
const syncNotice = ref("");
const syncLabels = {
    FIRST: "首次发现",
    UNCHANGED: "目录无变化",
    CHANGED: "目录已变化",
    FAILED: "发现失败",
};
const syncErrors: Record<string, string> = {
    "0060005": "远程目录不可用",
    "0060011": "凭证密钥不可用",
    "0060012": "套件源拒绝访问，请检查凭证",
    "0060017": "套件源已限流",
};

async function loadSync(interval?: number) {
    const id = selectedConfiguration.value;
    syncError.value = "";
    syncNotice.value = "";
    if (!id) return;
    try {
        syncState.value = (await externalSourceSync(id, interval)) ?? undefined;
        syncInterval.value = syncState.value?.intervalMinutes ?? 0;
        if (interval !== undefined) syncNotice.value = "发现计划已保存。";
    } catch (failure) {
        syncError.value =
            failure instanceof Error
                ? failure.message
                : "无法读取或保存发现计划。";
    }
}

async function saveSync() {
    if (busy.value || importing.value || syncInterval.value === "") return;
    busy.value = true;
    try {
        await loadSync(syncInterval.value);
    } finally {
        busy.value = false;
    }
}

async function refreshSync() {
    if (busy.value || importing.value) return;
    busy.value = true;
    try {
        await Promise.all([loadSync(), loadRules()]);
    } finally {
        busy.value = false;
    }
}

const draftRules = ref<ExternalDraftRule[]>([]);
const rulePackage = ref("");
const ruleArch = ref("");
const ruleToken = ref(false);
const ruleAutoPublish = ref(false);
const ruleFirmware = ref("");
const ruleConsent = ref(false);
const ruleMessage = ref("");
const ruleError = ref("");

async function loadRules() {
    const id = selectedConfiguration.value;
    if (!id) return;
    try {
        draftRules.value = (await listExternalDraftRules(id)) ?? [];
    } catch (failure) {
        ruleError.value =
            failure instanceof Error ? failure.message : "无法读取规则。";
    }
}

async function saveDraftRule() {
    if (!ruleConsent.value || busy.value || importing.value) return;
    await changeDraftRules(async (id) => {
        await saveExternalDraftRule(id, {
            packageId: rulePackage.value,
            arch: ruleArch.value,
            useDownloadToken: ruleToken.value,
            publishFirmware:
                ruleAutoPublish.value && ruleArch.value === "geminilake"
                    ? ruleFirmware.value
                    : null,
        });
        rulePackage.value = "";
        ruleArch.value = "";
        ruleToken.value = false;
        ruleAutoPublish.value = false;
        ruleFirmware.value = "";
        ruleConsent.value = false;
        ruleMessage.value = "下载待审规则已保存。";
    });
}

async function removeDraftRule(rule: ExternalDraftRule) {
    await changeDraftRules(async (id) => {
        await deleteExternalDraftRule(id, rule.id);
        ruleMessage.value = "规则已移除。";
    });
}

async function changeDraftRules(operation: (id: string) => Promise<void>) {
    const id = selectedConfiguration.value;
    if (!id || busy.value || importing.value) return;
    busy.value = true;
    ruleError.value = "";
    ruleMessage.value = "";
    try {
        await operation(id);
        await loadRules();
    } catch (failure) {
        ruleError.value =
            failure instanceof Error ? failure.message : "无法保存规则。";
    } finally {
        busy.value = false;
    }
}

async function restoreMatrix() {
    resetMatrix();
    syncState.value = undefined;
    draftRules.value = [];
    rulePackage.value = "";
    ruleArch.value = "";
    ruleToken.value = false;
    ruleAutoPublish.value = false;
    ruleFirmware.value = "";
    ruleConsent.value = false;
    ruleMessage.value = "";
    ruleError.value = "";
    syncInterval.value = 0;
    syncNotice.value = "";
    syncError.value = "";
    const id = selectedConfiguration.value;
    if (!id) return;
    busy.value = true;
    try {
        const [saved] = await Promise.all([
            loadExternalCatalogMatrix(id),
            props.scheduling ? loadSync() : undefined,
            props.scheduling ? loadRules() : undefined,
        ]);
        if (saved) matrixTargets.value = saved;
    } catch (failure) {
        matrixError.value =
            failure instanceof Error ? failure.message : "无法读取目标矩阵。";
    } finally {
        busy.value = false;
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

async function loadSelectedConfiguration() {
    const configuration = configurations.value.find(
        (item) => item.id === selectedConfiguration.value,
    );
    sourceName.value = configuration?.name ?? "";
    sourceUrl.value = configuration?.url ?? "";
    firmware.value = configuration?.firmware ?? "";
    sourceToken.value = "";
    clearToken.value = false;
    configurationNotice.value = "";
    resetPreview();
    await restoreMatrix();
}

async function saveConfiguration() {
    configurationError.value = "";
    configurationNotice.value = "";
    busy.value = true;
    try {
        const saved = await saveExternalSourceConfiguration(
            selectedConfiguration.value,
            {
                name: sourceName.value,
                url: sourceUrl.value,
                firmware: firmware.value,
                token: clearToken.value ? "" : sourceToken.value || undefined,
            },
        );
        if (saved) {
            configurations.value = [
                ...configurations.value.filter((item) => item.id !== saved.id),
                saved,
            ].sort((left, right) => left.name.localeCompare(right.name));
            selectedConfiguration.value = saved.id;
            sourceToken.value = "";
            clearToken.value = false;
            resetPreview();
            await restoreMatrix();
            configurationNotice.value = "套件源已保存";
        }
    } catch (failure) {
        configurationError.value =
            failure instanceof Error ? failure.message : "无法保存套件源";
    } finally {
        busy.value = false;
    }
}

onMounted(async () => {
    try {
        configurations.value = (await listExternalSourceConfigurations()) ?? [];
    } catch (failure) {
        configurationError.value =
            failure instanceof Error
                ? failure.message
                : "无法读取已保存的套件源";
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
    selectedIndex.value = undefined;
    packageFile.value = undefined;
    notice.value = "";
    error.value = "";
}

async function fetchCatalog() {
    if (busy.value || importing.value) return;
    resetPreview();
    busy.value = true;
    try {
        const saved = configurations.value.find(
            (item) => item.id === selectedConfiguration.value,
        );
        if (
            sourceToken.value ||
            clearToken.value ||
            (saved &&
                (saved.url !== sourceUrl.value ||
                    saved.firmware !== firmware.value))
        ) {
            throw new Error("请先保存套件源修改，再读取目录。");
        }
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
    <form class="card" @submit.prevent="fetchCatalog">
        <h2>
            {{ props.scheduling ? "第三方套件源调度" : "读取远程 DSM 套件源" }}
        </h2>
        <label class="catalog-picker">
            已保存的套件源
            <select
                v-model="selectedConfiguration"
                :disabled="busy || importing"
                @change="loadSelectedConfiguration"
            >
                <option value="">
                    {{ props.scheduling ? "选择套件源" : "新建或临时读取" }}
                </option>
                <option
                    v-for="item in configurations"
                    :key="item.id"
                    :value="item.id"
                >
                    {{ item.name }}
                </option>
            </select>
        </label>
        <template v-if="!props.scheduling">
            <label class="catalog-picker">
                套件源名称
                <input
                    v-model.trim="sourceName"
                    maxlength="120"
                    placeholder="保存时填写"
                    :disabled="busy || importing"
                />
            </label>
            <label class="catalog-picker">
                套件源 HTTPS 地址
                <input
                    v-model.trim="sourceUrl"
                    type="url"
                    maxlength="2048"
                    required
                    :disabled="busy || importing"
                />
            </label>
            <label class="catalog-picker">
                DS920+ 的 DSM 版本
                <input
                    v-model.trim="firmware"
                    pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                    placeholder="如 7.2-72806"
                    required
                    :disabled="busy || importing"
                />
            </label>
            <label class="catalog-picker">
                目录 Bearer Token（可选）
                <input
                    v-model.trim="sourceToken"
                    type="password"
                    autocomplete="new-password"
                    maxlength="4096"
                    placeholder="留空保留，修改地址时需重新填写"
                    :disabled="busy || importing || clearToken"
                />
            </label>
            <label v-if="selectedConfiguration">
                <input
                    v-model="clearToken"
                    type="checkbox"
                    :disabled="busy || importing"
                />
                保存时清除目录令牌
            </label>
            <button type="submit" :disabled="busy || importing">
                读取远程目录
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="
                    busy || importing || !sourceName || !sourceUrl || !firmware
                "
                @click="saveConfiguration"
            >
                保存套件源
            </button>
        </template>
        <p v-if="configurationError" class="error" role="alert">
            {{ configurationError }}
        </p>
        <p v-if="configurationNotice" role="status">
            {{ configurationNotice }}
        </p>
    </form>
    <details v-if="props.scheduling && selectedConfiguration" class="card">
        <summary>定时发现</summary>
        <form class="sync-plan" @submit.prevent="saveSync">
            <label class="catalog-picker">
                发现间隔（分钟）
                <input
                    v-model.number="syncInterval"
                    type="number"
                    min="0"
                    max="10080"
                    required
                    :disabled="busy || importing"
                />
            </label>
            <p>
                填 0 停用，启用时至少 5
                分钟。已确认的下载待审规则也按此间隔执行。
            </p>
            <div class="row-actions">
                <button type="submit" :disabled="busy || importing">
                    保存发现计划
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy || importing"
                    @click="refreshSync"
                >
                    刷新状态
                </button>
            </div>
        </form>
        <p v-if="syncNotice" role="status">{{ syncNotice }}</p>
        <p v-if="syncError" role="alert" class="error">{{ syncError }}</p>
        <p v-if="syncState?.outcome">
            {{ syncLabels[syncState.outcome] }} · 上次成功目录
            {{ syncState.variantCount }} 个变体
            <template v-if="syncState.errorCode">
                ·
                {{
                    syncErrors[syncState.errorCode] ?? syncState.errorCode
                }}</template
            >
            <template v-else-if="syncState.removedCount">
                · 减少 {{ syncState.removedCount }} 个变体</template
            >
        </p>
        <p v-if="syncState?.checkedAt">
            上次检查 {{ new Date(syncState.checkedAt).toLocaleString() }}
        </p>
    </details>
    <details v-if="props.scheduling && selectedConfiguration" class="card">
        <summary>自动下载待审</summary>
        <form class="sync-plan" @submit.prevent="saveDraftRule">
            <label class="catalog-picker"
                >套件标识
                <input
                    v-model.trim="rulePackage"
                    required
                    maxlength="128"
                    :disabled="busy || importing"
                />
            </label>
            <label class="catalog-picker"
                >矩阵目标架构
                <input
                    v-model.trim="ruleArch"
                    required
                    maxlength="32"
                    placeholder="geminilake"
                    :disabled="busy || importing"
                />
            </label>
            <label class="download-credential">
                <input
                    v-model="ruleToken"
                    type="checkbox"
                    :disabled="busy || importing"
                />
                同源文件下载使用套件源令牌
            </label>
            <label class="download-credential">
                <input
                    v-model="ruleConsent"
                    type="checkbox"
                    required
                    :disabled="busy || importing"
                />
                我确认有权再分发该套件的后续版本
            </label>
            <label class="download-credential">
                <input
                    v-model="ruleAutoPublish"
                    type="checkbox"
                    :disabled="busy || importing || ruleArch !== 'geminilake'"
                />
                DS920+ 验证通过后自动发布
            </label>
            <label
                v-if="ruleAutoPublish && ruleArch === 'geminilake'"
                class="catalog-picker"
            >
                必须通过验证的 DSM 构建号
                <input
                    v-model.trim="ruleFirmware"
                    required
                    placeholder="7.4-90080"
                    pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                    :disabled="busy || importing"
                />
            </label>
            <button type="submit" :disabled="busy || importing || !ruleConsent">
                保存同步规则
            </button>
        </form>
        <p v-if="ruleMessage" role="status">{{ ruleMessage }}</p>
        <p v-if="ruleError" class="error" role="alert">{{ ruleError }}</p>
        <ul v-if="draftRules.length">
            <li v-for="rule in draftRules" :key="rule.id" class="row-actions">
                <span
                    >{{ rule.packageId }} · {{ rule.arch }} ·
                    {{
                        rule.active
                            ? (rule.lastVersion ?? "等待首次导入")
                            : "源地址已变更，请重新确认"
                    }}
                    <template v-if="rule.active && rule.publishFirmware">
                        · DSM {{ rule.publishFirmware }} 验证通过后自动发布
                    </template>
                </span>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy || importing"
                    @click="removeDraftRule(rule)"
                >
                    移除规则
                </button>
            </li>
        </ul>
    </details>
    <details v-if="!props.scheduling && selectedConfiguration" class="card">
        <summary>按 DSM 目标矩阵预览</summary>
        <form @submit.prevent="queryMatrix">
            <fieldset
                v-for="(target, index) in matrixTargets"
                :key="index"
                class="matrix-target"
                :disabled="busy || importing"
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
                    :disabled="matrixTargets.length >= 4 || busy || importing"
                    @click="addMatrixTarget"
                >
                    添加目标
                </button>
                <button
                    type="submit"
                    :disabled="!matrixTargets.length || busy || importing"
                >
                    查询并合并目录
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="!matrixTargets.length || busy || importing"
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
                                    !match.entry.md5 || busy || importing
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
                    :disabled="busy || importing"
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
                    :disabled="busy || importing"
                />
                我确认拥有此套件的再分发权限
            </label>
            <label class="download-credential">
                <input
                    v-model="matrixDownloadToken"
                    type="checkbox"
                    :disabled="busy || importing"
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
    <form v-if="!props.scheduling" class="card" @submit.prevent="preview">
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
    <p v-if="!props.scheduling && error" class="error" role="alert">
        {{ error }}
    </p>
    <section v-if="!props.scheduling && items" class="card">
        <div class="section-head">
            <h2>预览结果</h2>
            <span>{{ items.length }} 个条目</span>
        </div>
        <p v-if="!items.length">目录没有套件。</p>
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
                    <tr v-for="(item, index) in items" :key="index">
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
</template>

<style scoped>
.sync-plan {
    margin-top: 12px;
}
.sync-plan .catalog-picker {
    max-width: 16rem;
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
