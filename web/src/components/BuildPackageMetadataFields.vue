<script setup lang="ts">
import { computed, nextTick, ref, useId, watch } from "vue";
import { readInfoField, writeInfoField } from "../utils/packageInfo";
import { checkPackageInfo } from "../utils/packageInfoValidation";
import PlatformCombobox from "./PlatformCombobox.vue";
import { listAdminPackageIds } from "../api/adminPackages";
import type { WorkflowChangelogMode } from "../api/upstreamWorkflow";
import {
    fetchSavedExternalCatalog,
    listExternalSourceConfigurations,
    readExternalCatalogSnapshot,
} from "../api/externalSources";

const info = defineModel<string>({ required: true });
const props = defineProps<{
    compact?: boolean;
    versionFromTag?: boolean;
    attribution?: boolean;
    changelogMode?: WorkflowChangelogMode | null;
}>();
const fields = ref<HTMLFieldSetElement>();
const dependencyFieldId = useId();
const dependenciesOpen = ref(false);
const addButton = ref<HTMLButtonElement>();
const localPackageIds = ref<string[]>([]);
const externalPackageIds = ref(new Map<string, string[]>());
const loadingPackageIds = ref(false);
const suggestionsPartial = ref(false);
let packageIdsLoaded = false;

async function loadDependencySuggestions() {
    if (loadingPackageIds.value || packageIdsLoaded) return;
    loadingPackageIds.value = true;
    suggestionsPartial.value = false;
    try {
        const [local, configurations] = await Promise.allSettled([
            listAdminPackageIds().then((ids) => {
                localPackageIds.value = ids ?? [];
            }),
            listExternalSourceConfigurations(),
        ]);
        if (configurations.status === "fulfilled") {
            const results = await Promise.allSettled(
                (configurations.value ?? []).map(async (source) => {
                    const snapshot = await fetchSavedExternalCatalog(source.id);
                    const { items } =
                        await readExternalCatalogSnapshot(snapshot);
                    for (const { packageId } of items) {
                        const names =
                            externalPackageIds.value.get(packageId) ?? [];
                        if (!names.includes(source.name)) {
                            externalPackageIds.value.set(packageId, [
                                ...names,
                                source.name,
                            ]);
                        }
                    }
                }),
            );
            suggestionsPartial.value = results.some(
                (result) => result.status === "rejected",
            );
        }
        suggestionsPartial.value ||=
            local.status === "rejected" || configurations.status === "rejected";
        packageIdsLoaded = !suggestionsPartial.value;
    } finally {
        loadingPackageIds.value = false;
    }
}

function field(key: string) {
    return computed({
        get: () => readInfoField(info.value, key),
        set(value: string) {
            info.value = writeInfoField(info.value, key, value);
        },
    });
}

const description = field("description");
const packageId = field("package");
const packageSuggestions = computed(() => {
    const labels = new Map(localPackageIds.value.map((id) => [id, "已入库"]));
    for (const [id, sources] of externalPackageIds.value) {
        const locations = [...(labels.has(id) ? ["已入库"] : []), ...sources];
        labels.set(id, locations.join(" · "));
    }
    labels.delete(packageId.value);
    return [...labels].sort(([left], [right]) => left.localeCompare(right));
});
const displayName = field("displayname");
const developer = field("maintainer");
const developerUrl = field("maintainer_url");
const publisher = field("distributor");
const publisherUrl = field("distributor_url");
const version = field("version");
const arch = field("arch");
const minimumDsm = field("os_min_ver");
const chineseDescription = field("description_chs");
const changelog = field("changelog");
const autoChangelog = computed(
    () =>
        props.changelogMode === "UPSTREAM" ||
        props.changelogMode === "COMMIT" ||
        props.changelogMode === "AI",
);
const dependencies = field("install_dep_packages");
const recommended = field("sspks_recommend_packages");
const recommendedCount = computed(
    () => recommended.value.split(":").filter((entry) => entry.trim()).length,
);
const port = field("adminport");
const protocol = field("adminprotocol");
const path = field("adminurl");

const operators = [">=", ">", "=", "<=", "<"];
let nextDependencyId = 0;

function dependencyRow(expression = "") {
    const [, id = "", operator = "", version = ""] =
        /^([^<>=]*)(>=|<=|=|>|<)?(.*)$/.exec(expression) ?? [];
    return {
        key: nextDependencyId++,
        id: id.trim(),
        operator,
        version: version.trim(),
    };
}

const dependencyRows = ref<ReturnType<typeof dependencyRow>[]>([]);
let lastWritten: string | undefined;
watch(
    dependencies,
    (value) => {
        if (value === lastWritten) return;
        lastWritten = undefined;
        dependencyRows.value = value
            .split(":")
            .map((part) => part.trim())
            .filter(Boolean)
            .map(dependencyRow);
        if (
            value &&
            checkPackageInfo(info.value).some(
                (issue) =>
                    issue.key === "install_dep_packages" &&
                    issue.severity === "error",
            )
        ) {
            dependenciesOpen.value = true;
        }
    },
    { immediate: true, flush: "sync" },
);

function writeDependencies() {
    lastWritten = dependencyRows.value
        .filter(({ id }) => id.trim())
        .map(
            ({ id, operator, version }) =>
                id.trim() +
                (operator && version.trim() ? operator + version.trim() : ""),
        )
        .join(":");
    dependencies.value = lastWritten;
}

function updateDependencyId(row: ReturnType<typeof dependencyRow>, id: string) {
    row.id = id;
    writeDependencies();
}

function toggleDependencies() {
    dependenciesOpen.value = !dependenciesOpen.value;
}

async function focusDependency(key: number) {
    await nextTick();
    fields.value
        ?.querySelector<HTMLInputElement>(`[id="${dependencyFieldId}-${key}"]`)
        ?.focus();
}

async function focusField(key: string) {
    const dependency =
        key === "install_dep_packages" || key === "sspks_recommend_packages";
    if (dependency) dependenciesOpen.value = true;
    await nextTick();
    const target =
        fields.value?.querySelector<HTMLElement>(
            `[data-info-key="${CSS.escape(key)}"]`,
        ) ?? (dependency ? addButton.value : undefined);
    if (!target) return;
    const details = fields.value?.querySelector("details");
    if (details?.contains(target)) details.open = true;
    target.focus();
    target.scrollIntoView({ block: "nearest" });
}

defineExpose({ focusField });

function addDependency() {
    const row = dependencyRow();
    dependencyRows.value.push(row);
    dependenciesOpen.value = true;
    void focusDependency(row.key);
}

function removeDependency(index: number) {
    dependencyRows.value.splice(index, 1);
    writeDependencies();
    const next = dependencyRows.value[index] ?? dependencyRows.value[index - 1];
    if (next) void focusDependency(next.key);
    else addButton.value?.focus();
}

async function revealInvalidDependency(event: Event) {
    const input = event.target;
    if (!(input instanceof HTMLInputElement) || input.getClientRects().length)
        return;
    // 原生表单会连续校验所有控件，展开后只定位第一项错误。
    event.preventDefault();
    if (dependenciesOpen.value) return;
    dependenciesOpen.value = true;
    await nextTick();
    input.reportValidity();
}
</script>

<template>
    <fieldset
        ref="fields"
        class="package-fields"
        :class="{ compact: props.compact }"
        aria-label="DSM 套件中心信息"
    >
        <legend v-if="!props.compact">DSM 套件中心信息</legend>
        <div class="basic-fields">
            <label>
                套件 ID
                <input
                    data-info-key="package"
                    v-model.trim="packageId"
                    required
                    maxlength="128"
                />
            </label>
            <label>
                {{ versionFromTag ? "配置中的 SPK 版本" : "SPK 版本" }}
                <input
                    data-info-key="version"
                    v-model.trim="version"
                    required
                    placeholder="例如 3.3.1"
                />
            </label>
            <label>
                目标架构
                <input
                    data-info-key="arch"
                    v-model.trim="arch"
                    required
                    placeholder="例如 geminilake"
                />
            </label>
            <label>
                最低 DSM 版本
                <input
                    data-info-key="os_min_ver"
                    v-model.trim="minimumDsm"
                    placeholder="例如 7.4-90080"
                />
            </label>
            <small
                v-if="autoChangelog"
                class="changelog"
                data-info-key="changelog"
                tabindex="-1"
            >
                更新日志按本次版本自动生成，无需填写。<template v-if="changelog"
                    >草稿中的手填内容会保留，但不会写入本次套件。</template
                >
            </small>
            <label v-else class="changelog">
                {{
                    changelogMode === "AI_CUSTOM" ? "自定义说明" : "更新日志"
                }}（可选）
                <input
                    data-info-key="changelog"
                    v-model="changelog"
                    placeholder="例如 修复升级后无法打开控制台的问题"
                />
            </label>
        </div>
        <section class="package-dependencies" aria-label="从属套件">
            <div class="dependency-heading">
                <button
                    type="button"
                    class="secondary dependency-toggle"
                    :aria-expanded="dependenciesOpen"
                    :aria-controls="dependencyFieldId"
                    @click="toggleDependencies"
                >
                    从属套件
                    <span class="dependency-count">{{
                        dependencyRows.length
                    }}</span>
                    <span v-if="recommendedCount" class="dependency-count"
                        >推荐 {{ recommendedCount }}</span
                    >
                </button>
                <button
                    ref="addButton"
                    type="button"
                    class="secondary add-dependency"
                    @click="addDependency"
                >
                    <span aria-hidden="true">＋</span>添加从属套件
                </button>
            </div>
            <div
                v-show="dependenciesOpen"
                :id="dependencyFieldId"
                class="dependency-list"
                @invalid.capture="revealInvalidDependency"
            >
                <small v-if="!dependencyRows.length">未配置必需依赖</small>
                <small v-else-if="loadingPackageIds" role="status"
                    >正在读取套件联想…</small
                >
                <small v-else-if="suggestionsPartial" role="status"
                    >部分套件来源暂不可用，可直接输入 ID。</small
                >
                <div
                    v-for="(row, index) in dependencyRows"
                    :key="row.key"
                    class="dependency"
                >
                    <div class="dependency-id">
                        <label :for="`${dependencyFieldId}-${row.key}`"
                            >从属套件 ID</label
                        >
                        <PlatformCombobox
                            data-info-key="install_dep_packages"
                            :id="`${dependencyFieldId}-${row.key}`"
                            :model-value="row.id"
                            :options="packageSuggestions"
                            maxlength="128"
                            pattern="[A-Za-z0-9_.\-]{1,128}"
                            placeholder="输入或选择套件 ID"
                            @focus="loadDependencySuggestions"
                            :required="Boolean(row.operator)"
                            @update:model-value="
                                updateDependencyId(row, $event)
                            "
                        />
                    </div>
                    <label class="version-rule">
                        版本要求
                        <select
                            aria-label="版本要求"
                            v-model="row.operator"
                            @change="writeDependencies"
                        >
                            <option value="">不限版本</option>
                            <option
                                v-for="operator in operators"
                                :key="operator"
                            >
                                {{ operator }}
                            </option>
                        </select>
                    </label>
                    <label v-if="row.operator" class="version-number">
                        版本号
                        <input
                            v-model="row.version"
                            maxlength="64"
                            pattern="[0-9]+([.\-][0-9]+)*"
                            placeholder="例如 8.1.2-3"
                            required
                            @input="writeDependencies"
                        />
                    </label>
                    <button
                        type="button"
                        class="secondary remove-dependency"
                        :aria-label="'删除从属套件 ' + (row.id || index + 1)"
                        @click="removeDependency(index)"
                    >
                        删除
                    </button>
                </div>
                <label>
                    推荐依赖（可选）
                    <input
                        data-info-key="sspks_recommend_packages"
                        v-model.trim="recommended"
                        spellcheck="false"
                        placeholder="套件 ID，可附版本条件，多项用英文冒号分隔"
                    />
                    <small
                        >平台在依赖分析中提示缺失的推荐项，不要求 DSM
                        预装。此字段不影响上方的必需依赖。</small
                    >
                </label>
            </div>
        </section>
        <details :open="!props.compact">
            <summary>显示信息与打开入口</summary>
            <div class="package-fields-details">
                <label class="display-name">
                    显示名称
                    <input
                        data-info-key="displayname"
                        v-model.trim="displayName"
                        maxlength="128"
                    />
                </label>
                <template v-if="props.attribution">
                    <label>
                        开发者
                        <input
                            data-info-key="maintainer"
                            v-model.trim="developer"
                            maxlength="120"
                            placeholder="留空时沿用项目设置"
                        />
                    </label>
                    <label>
                        开发者主页
                        <input
                            data-info-key="maintainer_url"
                            v-model.trim="developerUrl"
                            type="url"
                            maxlength="2048"
                            placeholder="留空时沿用项目设置"
                        />
                    </label>
                    <label>
                        发布者
                        <input
                            data-info-key="distributor"
                            v-model.trim="publisher"
                            maxlength="120"
                            placeholder="留空时沿用项目或平台设置"
                        />
                    </label>
                    <label>
                        发布者主页（保存时自动生成）
                        <input
                            data-info-key="distributor_url"
                            readonly
                            :value="publisherUrl"
                            placeholder="平台内对应套件的下载页面"
                        />
                    </label>
                </template>
                <label>
                    简体中文简介
                    <input
                        data-info-key="description_chs"
                        v-model="chineseDescription"
                        maxlength="2048"
                    />
                </label>
                <label>
                    默认简介
                    <input
                        data-info-key="description"
                        v-model="description"
                        maxlength="2048"
                    />
                </label>
                <small v-if="port"
                    >新修订会为有管理端口的 Web 应用生成 DSM
                    主菜单入口，默认仅管理员可见。已有入口沿用原配置。</small
                >
                <div class="launch-fields">
                    <label>
                        打开入口端口
                        <input
                            data-info-key="adminport"
                            v-model="port"
                            inputmode="numeric"
                            pattern="[0-9]{1,5}"
                            placeholder="例如 8080"
                        />
                    </label>
                    <label>
                        协议
                        <select
                            data-info-key="adminprotocol"
                            v-model="protocol"
                        >
                            <option value="">默认 HTTP</option>
                            <option value="http">HTTP</option>
                            <option value="https">HTTPS</option>
                            <option value="http https">HTTP 和 HTTPS</option>
                            <option value="https http">HTTPS 和 HTTP</option>
                        </select>
                    </label>
                    <label>
                        页面路径
                        <input
                            data-info-key="adminurl"
                            v-model="path"
                            maxlength="512"
                            placeholder="例如 /login"
                        />
                    </label>
                </div>
                <small
                    >入口端口供 DSM
                    打开网页时使用。清空此项不会修改服务的监听端口。</small
                >
            </div>
        </details>
    </fieldset>
</template>

<style scoped>
.package-fields {
    container: metadata / inline-size;
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    min-width: 0;
    color: #294953;
    font-size: 14px;
}
.package-fields.compact {
    margin: 0;
    padding: 0;
    border: 0;
}
.basic-fields,
.package-fields-details,
.launch-fields {
    display: grid;
    align-items: end;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px 12px;
}
.basic-fields {
    padding-block-end: 14px;
}
.package-fields label,
.dependency-id {
    display: grid;
    min-width: 0;
    margin: 0;
    gap: 5px;
    align-content: start;
}
.package-fields label :is(input, select),
.package-fields .dependency-id :deep(input) {
    width: 100%;
    min-width: 0;
    height: 36px;
    min-height: 36px;
    padding-block: 6px;
    font-size: 14px;
}
.package-fields small {
    color: #546f76;
    font-size: 13px;
    line-height: 1.5;
}
.package-dependencies,
.package-fields details {
    min-width: 0;
    border-block-start: 1px solid #dce8ea;
}
.package-fields summary,
.package-fields .dependency-toggle,
.package-fields legend {
    color: #1c3d47;
    font-size: 14px;
    font-weight: 600;
}
.dependency-heading {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
    padding-block: 7px;
}
.package-fields .dependency-toggle,
.package-fields summary {
    display: flex;
    align-items: center;
    justify-content: start;
    gap: 8px;
    cursor: pointer;
    list-style: none;
}
.package-fields summary {
    min-height: 42px;
}
.package-fields summary::-webkit-details-marker {
    display: none;
}
.package-fields .dependency-toggle {
    flex: 1;
    min-width: max-content;
    padding: 0;
    background: transparent;
    border: none;
}
.package-fields .dependency-toggle:hover,
.package-fields summary:hover {
    color: #087a72;
    background: transparent;
}
.dependency-toggle::before,
.package-fields summary::before {
    content: "";
    border-block: 5px solid transparent;
    border-inline-start: 7px solid #567a7d;
    margin-inline: 2px;
}
.dependency-toggle[aria-expanded="true"]::before,
details[open] summary::before {
    transform: rotate(90deg);
}
.dependency-count {
    min-width: 21px;
    padding: 2px 6px;
    border-radius: 12px;
    background: #e6f3f1;
    color: #186961;
    font-size: 12px;
    line-height: 16px;
    font-variant-numeric: tabular-nums;
}
.package-fields .add-dependency,
.package-fields .remove-dependency {
    gap: 3px;
    min-height: 34px;
    margin-inline-start: auto;
    padding: 6px 9px;
    font-size: 14px;
    font-weight: 500;
}
.package-fields .remove-dependency:hover {
    border-color: #e6c3c3;
    color: #983c3c;
    background: #fff5f5;
}
.dependency-list {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 10px;
    padding-block: 3px 13px;
}
.dependency {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 8px;
}
.dependency-id {
    flex: 1 1 148px;
}
.version-rule {
    flex: 0 1 110px;
}
.version-number {
    flex: 1 1 90px;
}
.basic-fields .changelog,
.package-fields-details > :is(.display-name, .launch-fields, small) {
    grid-column: 1 / -1;
}
.launch-fields {
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 140px), 1fr));
}
@container metadata (max-width: 430px) {
    .dependency-id {
        flex-basis: 100%;
    }
    .version-rule {
        flex-grow: 1;
    }
    .dependency + .dependency {
        border-top: 1px solid #dce8ea;
        padding-top: 10px;
    }
    .package-fields-details {
        grid-template-columns: minmax(0, 1fr);
    }
}
@container metadata (max-width: 340px) {
    .basic-fields {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
