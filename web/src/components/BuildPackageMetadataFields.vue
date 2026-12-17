<script setup lang="ts">
import { computed, ref, useId, watch } from "vue";
import PlatformCombobox from "./PlatformCombobox.vue";
import { listAdminPackageIds } from "../api/adminPackages";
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
}>();
const dependencyFieldId = useId();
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
    const row = new RegExp(
        `^[ \\t]*${key}[ \\t]*=[^\\r\\n]*(?:\\r?\\n|$)`,
        "gm",
    );
    return computed({
        get() {
            const rows = info.value.match(row);
            const assignment = rows?.at(-1)?.trim() ?? "";
            const value = assignment.slice(assignment.indexOf("=") + 1).trim();
            if (value.startsWith('"') && value.endsWith('"')) {
                return value.slice(1, -1).replace(/\\([\\"$`])/g, "$1");
            }
            if (value.startsWith("'") && value.endsWith("'"))
                return value.slice(1, -1);
            return value;
        },
        set(value: string) {
            const base = info.value.replace(row, "").trimEnd();
            const escaped = value.replace(/[\\"$`]/g, "\\$&");
            const lines = [base, escaped ? `${key}="${escaped}"` : ""].filter(
                Boolean,
            );
            info.value = lines.length ? lines.join("\n") + "\n" : "";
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
const dependencies = field("install_dep_packages");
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

function addDependency() {
    dependencyRows.value.push(dependencyRow());
}

function removeDependency(key: number) {
    dependencyRows.value = dependencyRows.value.filter(
        (row) => row.key !== key,
    );
    writeDependencies();
}
</script>

<template>
    <fieldset
        class="package-fields"
        :class="{ compact: props.compact }"
        aria-label="DSM 套件中心信息"
    >
        <legend v-if="!props.compact">DSM 套件中心信息</legend>
        <label>
            套件 ID
            <input v-model.trim="packageId" required maxlength="128" />
        </label>
        <label>
            {{ versionFromTag ? "配置中的 SPK 版本" : "SPK 版本" }}
            <input v-model.trim="version" required placeholder="例如 3.3.1" />
        </label>
        <div class="launch-fields">
            <label>
                目标架构
                <input
                    v-model.trim="arch"
                    required
                    placeholder="例如 geminilake"
                />
            </label>
            <label>
                最低 DSM 版本
                <input v-model.trim="minimumDsm" placeholder="例如 7.4-90080" />
            </label>
        </div>
        <section class="package-dependencies" aria-label="从属套件">
            <div class="dependency-heading">
                <span>从属套件</span>
                <button type="button" class="secondary" @click="addDependency">
                    添加从属套件
                </button>
            </div>
            <small v-if="!dependencyRows.length">未配置从属套件</small>
            <small v-if="loadingPackageIds" role="status"
                >正在读取套件联想…</small
            >
            <small v-else-if="suggestionsPartial" role="status"
                >部分套件来源暂不可用，可直接输入 ID。</small
            >
            <div
                v-for="row in dependencyRows"
                :key="row.key"
                class="dependency"
            >
                <div class="dependency-heading">
                    <div class="dependency-id">
                        <label :for="`${dependencyFieldId}-${row.key}`"
                            >从属套件 ID</label
                        >
                        <PlatformCombobox
                            :id="`${dependencyFieldId}-${row.key}`"
                            :model-value="row.id"
                            :options="packageSuggestions"
                            maxlength="128"
                            pattern="[A-Za-z0-9][A-Za-z0-9_.\-]*"
                            placeholder="输入套件 ID 或选择已有套件"
                            @focus="loadDependencySuggestions"
                            :required="Boolean(row.operator)"
                            @update:model-value="
                                updateDependencyId(row, $event)
                            "
                        />
                    </div>
                    <button
                        type="button"
                        class="secondary"
                        :aria-label="'删除从属套件 ' + row.id"
                        @click="removeDependency(row.key)"
                    >
                        删除
                    </button>
                </div>
                <div class="dependency-version">
                    <label>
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
                    <label v-if="row.operator">
                        版本号
                        <input
                            v-model="row.version"
                            maxlength="64"
                            pattern="[0-9][0-9._\-]*"
                            placeholder="例如 8.1.2-3"
                            required
                            @input="writeDependencies"
                        />
                    </label>
                </div>
            </div>
        </section>
        <details :open="!props.compact">
            <summary>显示信息与打开入口</summary>
            <div class="package-fields-details">
                <label>
                    显示名称
                    <input v-model.trim="displayName" maxlength="128" />
                </label>
                <template v-if="props.attribution">
                    <label>
                        开发者
                        <input
                            v-model.trim="developer"
                            maxlength="120"
                            placeholder="留空时沿用项目设置"
                        />
                    </label>
                    <label>
                        开发者主页
                        <input
                            v-model.trim="developerUrl"
                            type="url"
                            maxlength="2048"
                            placeholder="留空时沿用项目设置"
                        />
                    </label>
                    <label>
                        发布者
                        <input
                            v-model.trim="publisher"
                            maxlength="120"
                            placeholder="留空时沿用项目或平台设置"
                        />
                    </label>
                    <label>
                        发布者主页（保存时自动生成）
                        <input
                            readonly
                            :value="publisherUrl"
                            placeholder="平台内对应套件的下载页面"
                        />
                    </label>
                </template>
                <label>
                    简体中文简介
                    <input v-model="chineseDescription" maxlength="2048" />
                </label>
                <label>
                    默认简介
                    <input v-model="description" maxlength="2048" />
                </label>
                <div class="launch-fields">
                    <label>
                        打开入口端口
                        <input
                            v-model="port"
                            inputmode="numeric"
                            pattern="[0-9]{1,5}"
                            placeholder="例如 8080"
                        />
                    </label>
                    <label>
                        协议
                        <select v-model="protocol">
                            <option value="">默认 HTTP</option>
                            <option value="http">HTTP</option>
                            <option value="https">HTTPS</option>
                        </select>
                    </label>
                    <label>
                        页面路径
                        <input
                            v-model="path"
                            maxlength="512"
                            placeholder="例如 /login"
                        />
                    </label>
                </div>
            </div>
        </details>
    </fieldset>
</template>

<style scoped>
.package-fields {
    display: grid;
    gap: 12px;
    min-width: 0;
}
.package-fields.compact {
    margin: 0;
    padding: 0;
    border: 0;
}
.package-fields-details {
    display: grid;
    gap: 12px;
    margin-block-start: 12px;
}
.package-fields label {
    display: grid;
    gap: 6px;
    align-content: start;
}
.package-dependencies,
.dependency {
    display: grid;
    gap: 8px;
}
.dependency {
    padding: 10px;
    border: 1px solid #c5d7d8;
    border-radius: 8px;
}
.dependency-heading {
    display: flex;
    align-items: end;
    justify-content: space-between;
    gap: 8px;
}
.dependency-id {
    display: grid;
    gap: 6px;
    flex: 1;
    min-width: 0;
}
.dependency-version {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 7rem), 1fr));
    gap: 8px;
}
.launch-fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 10rem), 1fr));
    gap: 12px;
}
</style>
