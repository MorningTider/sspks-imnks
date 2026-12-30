<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from "vue";
import {
    readToolchains,
    toolchainOptions,
    type ToolchainOptions,
    routeLabel,
    resolveToolchain,
    type ToolchainOverview,
    type ToolchainPin,
    type ToolchainPlatform,
    type ToolchainResolution,
} from "../api/toolchainResolution";
import {
    compactLock,
    lockSource,
    toolchainLabel,
    templateTools,
} from "../utils/toolVersions";

import { requestErrorCode } from "../api/request";
import ProjectEnvironmentPanel from "../components/ProjectEnvironmentPanel.vue";
import AutomationSettingsPanel from "../components/AutomationSettingsPanel.vue";
import BuildImagesPanel from "../components/BuildImagesPanel.vue";
import DockerResourcesPanel from "../components/DockerResourcesPanel.vue";
import DependencySourcesPanel from "../components/DependencySourcesPanel.vue";
import LanguageRulesPanel from "../components/LanguageRulesPanel.vue";
import BuildDependencyArchivesPanel from "../components/BuildDependencyArchivesPanel.vue";
import AdminStoragePage from "./AdminStoragePage.vue";

import ToolchainDirectoryPanel from "../components/ToolchainDirectoryPanel.vue";
const emit = defineEmits<{ navigate: [id: "network"] }>();
const directory = ref<InstanceType<typeof ToolchainDirectoryPanel>>();
const origin = ref("");
const route = ref("");
let openDirectoryOnLoad = false;
async function context(source: string, connection: string) {
    origin.value = source;
    route.value = connection;
    if (openDirectoryOnLoad) {
        openDirectoryOnLoad = false;
        // 目录接口返回后，等镜像站表单挂载再展开并聚焦。
        await nextTick();
        directory.value?.showSources();
    }
}
function openImageDirectory() {
    selectPanel("catalog");
    openDirectoryOnLoad = true;
}
function network() {
    emit("navigate", "network");
}
function verified(at: number) {
    return new Date(at).toLocaleString("zh-CN", { hour12: false });
}
const panels = [
    { id: "catalog", label: "工具目录" },
    { id: "projects", label: "项目构建环境" },
    { id: "presets", label: "环境预设" },
    { id: "images", label: "镜像缓存" },
    { id: "docker", label: "Docker 资源" },
    { id: "languageRules", label: "语言与工具规则" },
    { id: "dependencySources", label: "依赖源" },
    { id: "dependencies", label: "依赖归档" },
    { id: "storage", label: "资源与存储" },
    { id: "catalogPolicy", label: "目录与上传设置" },
] as const;
type PanelId = (typeof panels)[number]["id"];
const activePanel = ref<PanelId>("catalog");
const initialProject = ref("");
function openProject(projectId: string) {
    initialProject.value = projectId;
    activePanel.value = "projects";
}
function selectPanel(panel: PanelId) {
    openDirectoryOnLoad = false;
    if (panel === "projects") initialProject.value = "";
    if (activePanel.value === "dependencySources" && panel === "catalog")
        resetPreview();
    activePanel.value = panel;
}
const overview = ref<ToolchainOverview>();
const template = ref("");
const platform = ref<ToolchainPlatform>("linux/amd64");
const constraints = ref<Record<string, string>>({});
const text = ref("");
const lockLabels = {
    CURRENT: "当前引用",
    HISTORY: "历史修订",
    PROJECT_DELETED: "项目已删除",
    WORKFLOW_DELETED: "流水线已删除",
};
const lockStatus = ref<ToolchainPin["status"] | "">("");
const error = ref("");
const previewError = ref("");
const loading = ref(false);
const matching = ref(false);
const cacheNote = ref("");
const inspected = ref<{ key: string; info: ToolchainOptions }>();
const inspectionKey = computed(() =>
    JSON.stringify([template.value, platform.value, previewRules()]),
);
const options = computed(() =>
    inspected.value?.key === inspectionKey.value
        ? inspected.value.info
        : undefined,
);
const optionsError = ref("");
const cacheStates = {
    FRESH: "可直接复用",
    STALE: "临时故障时可离线复用",
    EXPIRED: "已过期",
    LIVE: "已核验",
};
function openSources() {
    selectPanel("dependencySources");
}
function openPresets() {
    selectPanel("presets");
}
function openRulePreview(name: string) {
    template.value = name;
    selectPanel("catalog");
}
const result = ref<ToolchainResolution>();
const tools = computed(() => templateTools(template.value));
const locks = computed(() => {
    const keyword = text.value.trim().toLowerCase();
    return (overview.value?.locks ?? []).filter(
        (entry) =>
            (!lockStatus.value || entry.status === lockStatus.value) &&
            [
                entry.revisionId,
                entry.projectId ?? "",
                entry.projectName ?? "",
                entry.workDirectory ?? "",
                entry.name,
                entry.image,
                entry.template,
                toolchainLabel(entry.template),
                lockSource(entry.template),
                entry.lock,
            ].some((value) => value.toLowerCase().includes(keyword)),
    );
});

const lockGroups = computed(() => {
    const grouped = new Map<string, ToolchainPin[]>();
    for (const entry of locks.value) {
        const entries = grouped.get(entry.image);
        if (entries) entries.push(entry);
        else grouped.set(entry.image, [entry]);
    }
    return Array.from(grouped, ([image, entries]) => ({
        image,
        entries,
        projects: new Set(
            entries.map((entry) => entry.projectId).filter(Boolean),
        ).size,
    }));
});

watch(
    template,
    () => {
        constraints.value = {};
    },
    { flush: "sync" },
);
let previewRevision = 0;
function resetPreview() {
    previewRevision++;
    inspected.value = undefined;
    optionsError.value = "";
    result.value = undefined;
    previewError.value = cacheNote.value = "";
}
watch([template, platform, constraints], resetPreview, {
    deep: true,
    flush: "sync",
});

let catalogRevision = 0;
async function load() {
    const revision = ++catalogRevision;
    resetPreview();
    loading.value = true;
    error.value = "";
    try {
        const value = await readToolchains();
        if (revision !== catalogRevision) return;
        if (!value) throw new Error("未取得可用工具目录。");
        overview.value = value;
        if (!value.templates.includes(template.value)) template.value = "";
    } catch (failure) {
        if (revision !== catalogRevision) return;
        overview.value = undefined;
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法读取工具目录，请重试。";
    } finally {
        if (revision === catalogRevision) loading.value = false;
    }
}

function previewRules() {
    return tools.value
        .filter((tool) => constraints.value[tool]?.trim())
        .map((tool) => ({
            tool,
            constraint: constraints.value[tool].trim(),
            evidence: "preview",
        }));
}
async function inspectOptions(revision: number) {
    try {
        const key = inspectionKey.value;
        const info = await toolchainOptions(
            template.value,
            platform.value,
            previewRules(),
        );
        if (revision === previewRevision && info)
            inspected.value = { key, info };
    } catch (failure) {
        if (revision === previewRevision)
            optionsError.value =
                failure instanceof Error
                    ? failure.message
                    : "无法读取匹配来源。";
    }
}
async function localOptions() {
    resetPreview();
    await inspectOptions(previewRevision);
}
async function preview(refresh = false) {
    if (loading.value || matching.value || !tools.value.length) return;
    matching.value = true;
    resetPreview();
    const revision = previewRevision;
    try {
        const rules = previewRules();
        await inspectOptions(revision);
        if (revision !== previewRevision) return;
        const match = await resolveToolchain(
            template.value,
            platform.value,
            rules,
            refresh,
        );
        if (revision === previewRevision) {
            result.value = match;
            void directory.value?.load();
        }
    } catch (failure) {
        if (revision !== previewRevision) return;
        const code = requestErrorCode(failure);
        if (
            code &&
            ["0040093", "0040094", "0040095", "0040098", "0040099"].includes(
                code,
            )
        ) {
            cacheNote.value = refresh
                ? "重新检测要求联网核验。可再次点击预览匹配，按当前策略查找可用缓存。"
                : "没有匹配的环境预设或可离线复用的缓存。请检查查询出口，或配置符合要求的环境预设。";
        }
        previewError.value =
            failure instanceof Error
                ? failure.message
                : "无法匹配当前要求，请检查版本或配置预设。";
    } finally {
        matching.value = false;
    }
}
onMounted(load);
</script>
<template>
    <div class="environment-switch" role="group" aria-label="构建环境分区">
        <button
            v-for="panel in panels"
            :key="panel.id"
            type="button"
            :aria-pressed="activePanel === panel.id"
            :class="{ secondary: activePanel !== panel.id }"
            @click="selectPanel(panel.id)"
        >
            {{ panel.label }}
        </button>
    </div>
    <ProjectEnvironmentPanel
        v-if="activePanel === 'projects'"
        :initial-project="initialProject"
    />
    <DockerResourcesPanel
        v-if="activePanel === 'docker'"
        @project="openProject"
    />
    <KeepAlive>
        <AutomationSettingsPanel
            v-if="activePanel === 'presets'"
            key="presets"
            presets-only
            @saved="resetPreview"
        />
        <AutomationSettingsPanel
            v-else-if="activePanel === 'catalogPolicy'"
            key="catalogPolicy"
            section="catalogPolicy"
            @saved="load"
        />
        <BuildImagesPanel
            v-else-if="activePanel === 'images'"
            @directory="openImageDirectory"
            @network="network"
        />
        <DependencySourcesPanel
            v-else-if="activePanel === 'dependencySources'"
        />
        <LanguageRulesPanel
            v-else-if="activePanel === 'languageRules'"
            @saved="load"
            @presets="openPresets"
            @preview="openRulePreview"
        />
        <BuildDependencyArchivesPanel
            v-else-if="activePanel === 'dependencies'"
        />
        <AdminStoragePage v-else-if="activePanel === 'storage'" />
    </KeepAlive>
    <section v-if="activePanel === 'catalog'" class="card catalog">
        <h2>构建工具匹配预览</h2>
        <p>
            构建环境提供编译源码所需的工具和版本。在「上游资源」使用「自动接入」时，平台会根据项目声明和目标架构匹配环境。需要核对某个版本是否可用时，可在这里预览。
        </p>
        <p v-if="loading" role="status">正在读取工具目录和版本锁…</p>
        <p v-else-if="error" class="error" role="alert">
            {{ error }}
            <button type="button" class="secondary" @click="load">重试</button>
        </p>
        <template v-else-if="overview">
            <p class="muted">
                优先匹配环境预设。{{
                    overview.registries.length
                        ? "支持自动匹配的模板还可查询 " +
                          overview.registries.join("、") +
                          " 的镜像。"
                        : "公共目录未启用。"
                }}
                预览不会启动构建或修改流水线。
            </p>
            <form @submit.prevent="preview()">
                <fieldset :disabled="matching">
                    <label
                        >构建模板
                        <select required v-model="template">
                            <option value="">请选择模板</option>
                            <option
                                v-for="item in overview.templates"
                                :key="item"
                                :value="item"
                            >
                                {{ toolchainLabel(item)
                                }}{{
                                    overview.automaticTemplates.includes(item)
                                        ? ""
                                        : " · 仅预设"
                                }}
                            </option>
                        </select>
                    </label>
                    <label
                        >目标架构
                        <select v-model="platform">
                            <option value="linux/amd64">
                                x86_64 · linux/amd64
                            </option>
                            <option value="linux/arm64">
                                ARM64 · linux/arm64
                            </option>
                        </select>
                    </label>
                    <label v-for="name in tools" :key="name"
                        >{{ name }} 版本要求
                        <input
                            type="text"
                            v-model="constraints[name]"
                            maxlength="180"
                            spellcheck="false"
                            placeholder="留空不限版本"
                        />
                    </label>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!tools.length"
                        @click="localOptions"
                    >
                        查看匹配来源
                    </button>
                    <button type="submit" :disabled="!tools.length">
                        {{ matching ? "正在查询…" : "预览匹配" }}
                    </button>
                </fieldset>
                <small v-if="tools.length" class="muted"
                    >可填版本号、通配符或版本范围。多个条件用空格分隔，任选其一用
                    <code>||</code> 分隔。</small
                >
            </form>
            <p v-if="optionsError" role="alert">{{ optionsError }}</p>
            <div v-if="options" class="diagnostics">
                <strong
                    >查询前的本地匹配 · {{ template }} · {{ platform }}</strong
                >
                <p>
                    符合条件的预设 · {{ options.presets.join("、") || "无"
                    }}{{
                        options.presets.length > 1 ? " · 请消除重叠的预设" : ""
                    }}
                </p>
                <p>
                    缓存 ·
                    {{
                        options.cache
                            ? cacheStates[options.cache.state] +
                              " · 核验于 " +
                              verified(options.cache.verifiedAt)
                            : "无匹配记录"
                    }}
                </p>
                <template v-if="options.directories.length">
                    <p>需要联网时按以下出口查询，同类来源按顺序尝试。</p>
                    <ol>
                        <li
                            v-for="(item, index) in options.directories"
                            :key="index"
                        >
                            {{ item.label }} · {{ item.host }} ·
                            {{ routeLabel(item.route) }}
                        </li>
                    </ol>
                    <button
                        v-if="options.directories.length > 1"
                        type="button"
                        class="secondary"
                        @click="openSources"
                    >
                        配置平台查询出口
                    </button>
                </template>
                <p v-else>当前策略仅允许预设。</p>
            </div>
            <div v-if="previewError" role="alert" class="error diagnostics">
                <strong>{{ template }} · {{ platform }} 匹配失败</strong>
                <p>{{ previewError }}</p>
                <p v-if="cacheNote">{{ cacheNote }}</p>
                <p
                    v-if="
                        overview.automaticTemplates.includes(template) && route
                    "
                >
                    工具目录
                    {{ template === "dotnet" ? "mcr.microsoft.com" : origin }} ·
                    {{ route }}
                </p>
                <div class="links">
                    <button
                        type="button"
                        :disabled="matching"
                        @click="preview(true)"
                    >
                        重新检测
                    </button>
                    <button
                        v-if="
                            template !== 'dotnet' &&
                            overview.automaticTemplates.includes(template)
                        "
                        type="button"
                        class="secondary"
                        @click="directory?.showSources()"
                    >
                        配置版本目录
                    </button>
                    <button type="button" class="secondary" @click="network">
                        配置网络
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        @click="selectPanel('presets')"
                    >
                        查看环境预设
                    </button>
                </div>
            </div>
            <div v-if="result" role="status" class="resolved">
                <strong
                    >{{
                        result.environment
                            ? "环境预设 · " + result.environment.name
                            : "公共目录 · " + result.tag
                    }}
                    · {{ result.platform }}</strong
                >
                <div class="versions">
                    <code v-for="(version, name) in result.versions" :key="name"
                        >{{ name }} {{ version }}</code
                    >
                </div>
                <code>{{ result.image }}</code>
                <template v-if="result.cache">
                    <p>
                        {{
                            result.cache.state === "STALE"
                                ? "离线复用"
                                : result.cache.state === "FRESH"
                                  ? "本地缓存"
                                  : "实时查询"
                        }}
                        · {{ result.cache.origin }} ·
                        {{ routeLabel(result.cache.route) }} · 核验于
                        {{ verified(result.cache.verifiedAt) }}
                    </p>
                    <p v-if="result.cache.warning" class="error">
                        {{ result.cache.warning }}
                    </p>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="matching"
                        @click="preview(true)"
                    >
                        重新检测
                    </button>
                </template>
            </div>
        </template>
    </section>
    <ToolchainDirectoryPanel
        v-if="activePanel === 'catalog' && overview"
        ref="directory"
        :template="template"
        :platform="platform"
        :automatic="overview.automaticTemplates"
        @context="context"
        @changed="resetPreview"
        @network="network"
    />
    <section class="card catalog" v-if="activePanel === 'catalog' && overview">
        <details class="lock-history">
            <summary>
                流水线版本锁定记录 · {{ locks.length }} 条锁 ·
                {{ lockGroups.length }} 个执行镜像
            </summary>
            <header class="bar">
                <button
                    type="button"
                    class="secondary"
                    @click="openProject('')"
                >
                    按构建任务查看
                </button>
                <div class="links lock-filter">
                    <select aria-label="版本锁状态" v-model="lockStatus">
                        <option value="">全部状态</option>
                        <option
                            v-for="(label, value) in lockLabels"
                            :key="value"
                            :value="value"
                        >
                            {{ label }}
                        </option>
                    </select>
                    <input
                        v-model="text"
                        type="search"
                        aria-label="筛选版本锁"
                        placeholder="项目、目录、步骤、来源、工具或摘要"
                    />
                    <button
                        type="button"
                        class="secondary"
                        @click="load"
                        :disabled="matching || loading"
                    >
                        刷新
                    </button>
                </div>
            </header>
            <p class="muted">
                最近 50
                条步骤锁按执行镜像分组。历史记录可供追溯，镜像能否回收请查看「Docker
                资源」。BuildKit 只锁定客户端工具。提交声明和 Worker
                实测值请查看「项目构建环境」。
            </p>
            <p v-if="!locks.length" role="status">
                {{
                    text.trim() || lockStatus
                        ? "没有匹配的版本锁。"
                        : "暂无记录。保存自动匹配的工具链或迁移已核验的脚本后，可在此查看版本锁。仅预览和手动指定镜像不会生成记录。"
                }}
            </p>
            <div v-else class="recent">
                <table>
                    <thead>
                        <tr>
                            <th scope="col">项目 / 步骤 / 修订</th>
                            <th scope="col">来源 / 环境</th>
                            <th scope="col">锁定工具</th>
                            <th scope="col">引用状态</th>
                        </tr>
                    </thead>
                    <tbody v-for="group in lockGroups" :key="group.image">
                        <tr class="lock-image">
                            <th scope="rowgroup" colspan="4">
                                执行镜像 · {{ group.entries.length }} 条锁
                                <span v-if="group.projects">
                                    · {{ group.projects }} 个项目</span
                                >
                                <code>{{ group.image }}</code>
                            </th>
                        </tr>
                        <tr
                            v-for="entry in group.entries"
                            :key="entry.revisionId + '/' + entry.position"
                        >
                            <th scope="row">
                                <div
                                    v-if="
                                        entry.projectId &&
                                        entry.status !== 'PROJECT_DELETED'
                                    "
                                    class="lock-project"
                                >
                                    <strong>{{
                                        entry.projectName || entry.projectId
                                    }}</strong>
                                    <button
                                        type="button"
                                        class="secondary"
                                        :aria-label="`查看${entry.projectName || entry.projectId}的构建任务`"
                                        @click="openProject(entry.projectId)"
                                    >
                                        查看任务
                                    </button>
                                </div>
                                <strong
                                    v-else-if="
                                        entry.status === 'PROJECT_DELETED'
                                    "
                                    class="former-project"
                                    :title="entry.projectId"
                                >
                                    {{ entry.projectName || "原项目" }} ·
                                    {{ entry.projectId?.slice(0, 8) }}
                                </strong>
                                {{ entry.name }}
                                <small
                                    v-if="
                                        entry.workDirectory &&
                                        entry.workDirectory !== '.'
                                    "
                                    >{{ entry.workDirectory }}</small
                                >
                                <small :title="entry.revisionId"
                                    >修订
                                    {{ entry.revisionId.slice(0, 12) }}</small
                                >
                            </th>
                            <td data-label="来源 / 环境">
                                {{ lockSource(entry.template) }}
                                <small
                                    >{{ toolchainLabel(entry.template) }} ·
                                    {{ entry.lock.split(";")[0] }}</small
                                >
                            </td>
                            <td data-label="锁定工具">
                                <div class="versions">
                                    <code
                                        v-for="version in compactLock(
                                            entry.lock,
                                        )
                                            .split(';')
                                            .slice(1)"
                                        :key="version"
                                        >{{ version.replace("=", " ") }}</code
                                    >
                                </div>
                            </td>
                            <td data-label="引用状态">
                                <span
                                    :class="{
                                        current: entry.status === 'CURRENT',
                                    }"
                                    >{{
                                        entry.status
                                            ? lockLabels[entry.status]
                                            : "状态未提供"
                                    }}</span
                                >
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
        </details>
    </section>
</template>
<style scoped>
.lock-history {
    min-width: 0;
}
.lock-history summary {
    font-size: 1.1rem;
    font-weight: 700;
    cursor: pointer;
}
.lock-history > * + * {
    margin-top: 16px;
}
.lock-history > p.muted {
    margin-top: 16px;
}
.diagnostics {
    display: grid;
    gap: 10px;
    overflow-wrap: anywhere;
}
.catalog {
    min-width: 0;
    display: grid;
    gap: 16px;
    overflow-wrap: anywhere;
}
.catalog h2,
.catalog p {
    margin: 0;
}
.environment-switch {
    margin-bottom: 16px;
}
.environment-switch,
.bar,
.links,
.versions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
}
.bar {
    justify-content: space-between;
}
.links {
    min-width: 0;
    flex: 0 1 24rem;
}
.links.lock-filter {
    flex-basis: 34rem;
}
.links input {
    flex: 1 1 12rem;
    max-width: 100%;
    min-width: 0;
}
fieldset {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 175px), 1fr));
    align-items: end;
    gap: 12px;
    margin: 0 0 6px;
    border: 0;
    padding: 0;
    min-width: 0;
}
label,
.resolved {
    display: grid;
    gap: 8px;
    min-width: 0;
}
fieldset input,
fieldset select {
    width: 100%;
    min-width: 0;
}
.resolved {
    padding: 14px 16px;
    background: #f1f8f7;
    border-left: 3px solid #08766e;
}
.recent {
    container-type: inline-size;
    overflow: auto;
    max-height: 56vh;
}
.recent table {
    display: table;
    overflow: visible;
    margin: 0;
    width: 100%;
    table-layout: fixed;
}
.recent thead th:first-child {
    width: 30%;
}
.recent thead th:nth-child(2) {
    width: 20%;
}
.recent thead th:last-child {
    width: 15%;
}
.recent .lock-image th {
    background: #f3f8f8;
    color: #22595b;
}
.lock-image code,
.former-project {
    display: block;
    font-weight: 500;
    margin-block: 4px;
    white-space: normal;
}
.recent .current {
    color: #08766e;
    font-weight: 600;
}
.recent thead {
    position: sticky;
    top: 0;
    z-index: 1;
}
.recent :is(th, td) {
    padding-block: 12px;
    vertical-align: top;
    line-height: 1.45;
    overflow-wrap: anywhere;
}
.recent th[scope="row"] {
    background: transparent;
    font-weight: 400;
}
.lock-project {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: center;
    gap: 8px;
    margin-bottom: 4px;
    color: #19383e;
}
.recent .lock-project button {
    min-height: 30px;
    padding: 4px 8px;
    font-size: 12px;
}
.recent small {
    display: block;
    font-weight: 400;
    font-size: 12px;
    margin-top: 4px;
}
.versions code {
    min-width: 0;
    max-width: 100%;
    color: #145d58;
    background: #e1f1ef;
    padding: 3px 6px;
    border-radius: 4px;
}
@container (max-width: 760px) {
    .recent :is(table, tbody, tr, th, td) {
        display: block;
    }
    .recent thead {
        position: absolute;
        width: 1px;
        height: 1px;
        overflow: hidden;
        clip-path: inset(50%);
    }
    .recent tr {
        border: 1px solid #d9e7e6;
        border-radius: 8px;
        padding: 12px;
    }
    .recent tr + tr,
    .recent tbody + tbody {
        margin-top: 12px;
    }
    .recent .lock-image {
        background: #f3f8f8;
    }
    .recent :is(th, td) {
        padding: 0;
        border: 0;
    }
    .recent td::before {
        content: attr(data-label);
        display: block;
        margin: 12px 0 4px;
        color: #4d6269;
        font-weight: 600;
    }
    .recent .lock-project button {
        min-height: 40px;
    }
}
</style>
