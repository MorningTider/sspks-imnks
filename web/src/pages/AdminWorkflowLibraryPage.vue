<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import {
    compareGitFile,
    exportProject,
    inspectFile,
    listGitLinks,
    listLibraryDrafts,
    listTemplates,
    publishTemplate,
    readTemplate,
    type GitComparison,
    type GitFile,
    type GitLink,
    type LibraryDraft,
    type LibraryTemplate,
    type LibraryFormat,
    type LibraryDocument,
} from "../api/workflowLibrary";
import {
    gitFileError,
    readLibraryFile,
    saveDocument,
    templateChanges,
    templateGroups,
} from "../utils/workflowLibrary";
import WorkflowGitSync from "../components/WorkflowGitSync.vue";
import PlatformDateTime from "../components/PlatformDateTime.vue";
import WorkflowLibraryChanges from "../components/WorkflowLibraryChanges.vue";
import WorkflowLibraryReview from "../components/WorkflowLibraryReview.vue";

const props = defineProps<{ initialProjectId?: string }>();
const emit = defineEmits<{ openDraft: [projectId: string, draftId: string] }>();
const tabs = {
    market: "模板市场",
    file: "文件导入",
    git: "Git 导入",
    sync: "Git 同步",
    export: "导出与发布模板",
    drafts: "草稿与关联",
};
type Tab = keyof typeof tabs;
const tab = ref<Tab>("market");
const projectId = ref(props.initialProjectId ?? "");
const projects = ref<BuildProject[]>([]);
const project = computed(() =>
    projects.value.find((p) => p.id === projectId.value),
);
const gitProjects = computed(() =>
    projects.value.filter((p) => p.source !== "WORKSPACE" && p.repository),
);
const busy = ref("");
const reviewing = ref(false);
const locked = computed(() => !!busy.value || reviewing.value);
const error = ref("");
const notice = ref("");
const keyword = ref("");
const searchedKeyword = ref("");
const templates = ref<LibraryTemplate[]>([]);
const groups = computed(() => templateGroups(templates.value));
const selected = ref<Record<string, string>>({});
const format = ref<LibraryFormat>("JSON");
const original = ref<File>();
const commit = ref("");
const path = ref("");
const sourceId = ref("");
const gitFile = ref<GitComparison>();
const file = ref<LibraryDocument>();
const template = ref<LibraryTemplate>();
const inspected = ref(0);
const delta = ref<ReturnType<typeof templateChanges>>();
const comparedVersion = ref(0);
const templateName = ref("");
const description = ref("");
const previous = ref<LibraryTemplate>();
const checkedName = ref("");
const prepared = computed(
    () =>
        !!file.value &&
        tab.value === "export" &&
        !!checkedName.value &&
        templateName.value === checkedName.value,
);
const drafts = ref<LibraryDraft[]>([]);
const links = ref<GitLink[]>([]);

function clearPreview() {
    error.value = "";
    notice.value = "";
    file.value = undefined;
    template.value = undefined;
    gitFile.value = undefined;
    delta.value = undefined;
    previous.value = undefined;
    checkedName.value = "";
    inspected.value++;
}
async function action(message: string, operation: () => Promise<void>) {
    if (locked.value) return;
    error.value = "";
    notice.value = "";
    busy.value = message;
    try {
        await operation();
    } catch (cause) {
        error.value =
            cause instanceof Error ? cause.message : "操作失败，请重试。";
    } finally {
        busy.value = "";
    }
}
async function fetchTemplates() {
    templates.value = (await listTemplates(keyword.value)) ?? [];
    searchedKeyword.value = keyword.value;
    selected.value = Object.fromEntries(
        groups.value.map(([first]) => [first.name, first.id]),
    );
}
function initialize() {
    return action("正在加载项目和模板", async () => {
        projects.value = (await listBuildProjects()) ?? [];
        if (!project.value) projectId.value = "";
        sourceId.value = gitProjects.value.some((p) => p.id === projectId.value)
            ? projectId.value
            : "";
        await fetchTemplates();
    });
}
function search() {
    if (locked.value) return;
    clearPreview();
    return action("正在检索模板", fetchTemplates);
}
function submitFormat() {
    return tab.value === "market" ? search() : prepareExport();
}
function selectTab(next: Tab) {
    if (locked.value || tab.value === next) return;
    tab.value = next;
    clearPreview();
    original.value = undefined;
    if (next === "drafts") return loadHistory();
    if (next === "market") return search();
}
function switchProject() {
    // 可先浏览模板再选项目。切换目标只保留该模板文档，重新初始化全部本地绑定。
    if (tab.value === "market" && template.value) {
        inspected.value++;
        error.value = "";
    } else clearPreview();
    drafts.value = [];
    links.value = [];
    sourceId.value = gitProjects.value.some((p) => p.id === projectId.value)
        ? projectId.value
        : "";
    if (tab.value === "drafts") return loadHistory();
}
function version(group: LibraryTemplate[]) {
    return (
        group.find((v) => v.id === selected.value[group[0].name]) ?? group[0]
    );
}
async function compareVersions(
    from: LibraryTemplate,
    to: LibraryDocument,
    toId?: string,
) {
    const [left, right] = await Promise.all([
        readTemplate(from.id, "JSON"),
        to.format === "JSON"
            ? Promise.resolve(to)
            : toId
              ? readTemplate(toId, "JSON")
              : exportProject(projectId.value, "JSON"),
    ]);
    if (
        !left ||
        !right ||
        left.digest !== from.digest ||
        right.digest !== to.digest
    )
        throw new Error("比较期间配置已变化，请刷新后重试。");
    delta.value = templateChanges(left.content, right.content);
    comparedVersion.value = from.version;
}
function previewTemplate(group: LibraryTemplate[]) {
    clearPreview();
    const target = version(group);
    return action("正在读取模板版本", async () => {
        const result = await readTemplate(target.id, format.value);
        if (!result || result.digest !== target.digest)
            throw new Error("无法核对已选择的模板版本，请刷新后重试。");
        const earlier = group.find((entry) => entry.version < target.version);
        if (earlier) await compareVersions(earlier, result, target.id);
        template.value = target;
        file.value = result;
    });
}
function chooseFile(event: Event) {
    clearPreview();
    original.value = (event.target as HTMLInputElement).files?.[0];
}
function inspect() {
    const local = original.value;
    if (!local) return;
    clearPreview();
    return action("正在检查文件", async () => {
        const result = await inspectFile(await readLibraryFile(local));
        if (!result) throw new Error("未获取有效的配置文件。");
        file.value = result;
    });
}
function readSync(source: GitFile) {
    if (locked.value || source.sourceProjectId !== projectId.value) return;
    selectTab("git");
    sourceId.value = source.sourceProjectId;
    commit.value = source.commit;
    path.value = source.path;
    return compareGit();
}
function compareGit() {
    if (!project.value) return;
    clearPreview();
    const source = {
        sourceProjectId: sourceId.value,
        commit: commit.value,
        path: path.value,
    };
    return action("正在读取指定提交并比较", async () => {
        const problem = gitFileError(source);
        if (problem) throw new Error(problem);
        const result = await compareGitFile(projectId.value, source);
        if (
            !result ||
            result.commit !== source.commit ||
            result.path !== source.path ||
            result.projectId !== projectId.value ||
            result.sourceProjectId !== source.sourceProjectId
        )
            throw new Error("无法确认提交与来源项目，请重新读取。");
        const parsed = await inspectFile(result);
        if (!parsed || parsed.digest !== result.digest)
            throw new Error("Git 配置摘要不一致，请重新读取。");
        gitFile.value = result;
        file.value = parsed;
    });
}
function prepareExport() {
    if (!project.value) return;
    clearPreview();
    return action("正在读取已保存的流水线", async () => {
        const result = await exportProject(projectId.value, format.value);
        if (!result) throw new Error("当前项目没有可供导出的已保存修订。");
        file.value = result;
    });
}
function download() {
    if (file.value) saveDocument(file.value, project.value?.name || "workflow");
}
function rename() {
    checkedName.value = "";
    delta.value = undefined;
    previous.value = undefined;
}
function preparePublication() {
    const doc = file.value;
    const name = templateName.value;
    if (!doc || !name) return;
    rename();
    return action("正在核对模板版本", async () => {
        const existing = templateGroups((await listTemplates(name)) ?? []).find(
            (group) => group[0].name === name,
        )?.[0];
        if (existing) {
            await compareVersions(existing, doc);
            previous.value = existing;
        }
        checkedName.value = name;
    });
}
function publish() {
    if (!prepared.value || !file.value || locked.value) return;
    const payload = {
        projectId: projectId.value,
        name: templateName.value,
        description: description.value,
        previousVersion: previous.value?.version ?? 0,
        expectedDigest: file.value.digest,
    };
    return action("正在发布模板", async () => {
        const result = await publishTemplate(payload);
        if (!result) throw new Error("未收到发布结果，请刷新模板市场核对。");
        rename();
        notice.value =
            "已发布模板「" +
            result.name +
            "」v" +
            result.version +
            "。既有项目不会自动切换版本。";
    });
}
function loadHistory() {
    if (!project.value) return;
    return action("正在读取草稿与 Git 关联", async () => {
        const [local, history] = await Promise.allSettled([
            listLibraryDrafts(projectId.value),
            listGitLinks(projectId.value),
        ]);
        drafts.value = local.status === "fulfilled" ? (local.value ?? []) : [];
        links.value =
            history.status === "fulfilled" ? (history.value ?? []) : [];
        if (local.status === "rejected") throw local.reason;
        if (history.status === "rejected") throw history.reason;
    });
}
function openDraft(draft: LibraryDraft) {
    if (!locked.value && draft.projectId === projectId.value)
        emit("openDraft", draft.projectId, draft.id);
}
function projectName(id: string) {
    return projects.value.find((p) => p.id === id)?.name ?? id;
}
onMounted(initialize);
</script>

<template>
    <div class="workflow-library">
        <section class="card">
            <div class="admin-list-filters">
                <label class="list-keyword"
                    >目标项目
                    <select
                        v-model="projectId"
                        :disabled="locked"
                        @change="switchProject"
                    >
                        <option value="">选择目标项目</option>
                        <option
                            v-for="item in projects"
                            :key="item.id"
                            :value="item.id"
                        >
                            {{ item.name }}
                        </option>
                    </select>
                </label>
                <button
                    class="secondary"
                    type="button"
                    v-if="!projects.length"
                    @click="initialize"
                    :disabled="locked"
                >
                    刷新项目
                </button>
                <p class="project-help">
                    新建项目时，可在「上游资源 → Git
                    项目配置」中点击「保存并选模板」。只能导出和共享已保存的修订。
                </p>
            </div>
            <nav class="library-tabs" aria-label="模板与迁移">
                <button
                    v-for="(name, id) in tabs"
                    :key="id"
                    type="button"
                    class="secondary"
                    :disabled="locked"
                    :aria-pressed="tab === id"
                    @click="selectTab(id)"
                >
                    {{ name }}
                </button>
            </nav>
        </section>
        <section class="card">
            <div class="section-head">
                <h2>{{ tabs[tab] }}</h2>
                <button
                    v-if="tab === 'drafts' && project"
                    type="button"
                    class="secondary"
                    @click="loadHistory"
                    :disabled="locked"
                >
                    刷新
                </button>
            </div>
            <fieldset :disabled="locked">
                <p v-if="!project && tab !== 'market'" class="empty">
                    请先选择目标项目。
                </p>
                <form
                    v-if="tab === 'market' || (tab === 'export' && project)"
                    class="admin-list-filters"
                    @submit.prevent="submitFormat"
                >
                    <label>
                        文件格式
                        <select v-model="format" @change="clearPreview">
                            <option>JSON</option>
                            <option>YAML</option>
                        </select>
                    </label>
                    <label v-if="tab === 'market'" class="list-keyword">
                        搜索模板
                        <input
                            v-model.trim="keyword"
                            type="search"
                            maxlength="64"
                            placeholder="输入模板关键词"
                        />
                    </label>
                    <button type="submit">
                        {{ tab === "market" ? "搜索" : "预览导出" }}
                    </button>
                </form>
                <template v-if="tab === 'market'">
                    <p
                        v-if="!busy && !error && !groups.length"
                        role="status"
                        class="empty"
                    >
                        <template v-if="searchedKeyword">
                            没有找到与「{{
                                searchedKeyword
                            }}」匹配的模板，请更换关键词。
                        </template>
                        <template v-else>
                            暂无模板。可在「导出与发布模板」中发布选定项目的已保存修订。
                        </template>
                    </p>
                    <div v-if="groups.length" class="market">
                        <article
                            v-for="group in groups"
                            :key="group[0].name"
                            :class="{
                                active: template?.id === version(group).id,
                            }"
                        >
                            <strong>{{ group[0].name }}</strong>
                            <p>
                                {{ version(group).description || "未填写说明" }}
                            </p>
                            <small
                                >{{ version(group).creator }} ·
                                <PlatformDateTime
                                    :value="version(group).createdAt"
                            /></small>
                            <div class="version-actions">
                                <select
                                    v-model="selected[group[0].name]"
                                    :aria-label="group[0].name + ' 版本'"
                                    @change="clearPreview"
                                >
                                    <option
                                        v-for="item in group"
                                        :key="item.id"
                                        :value="item.id"
                                    >
                                        v{{ item.version }} · {{ item.source }}
                                    </option>
                                </select>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="previewTemplate(group)"
                                >
                                    预览与复用
                                </button>
                            </div>
                        </article>
                    </div>
                </template>
                <template v-else-if="tab === 'file' && project">
                    <p>
                        支持平台导出的 UTF-8 文件，最大 256
                        KiB。导入前请移除密码、令牌和私钥。
                    </p>
                    <div class="admin-list-filters">
                        <label class="list-keyword"
                            >流程配置文件
                            <input
                                type="file"
                                accept=".json,.yaml,.yml"
                                @change="chooseFile"
                        /></label>
                        <button
                            type="button"
                            :disabled="!original"
                            @click="inspect"
                        >
                            检查文件
                        </button>
                    </div>
                </template>
                <template v-else-if="tab === 'sync' && project">
                    <WorkflowGitSync
                        v-if="
                            project.repository && project.source !== 'WORKSPACE'
                        "
                        :key="project.id"
                        :project="project"
                        @pending="reviewing = $event"
                        @read="readSync"
                    />
                    <p v-else>
                        此项目没有保存的 Git 仓库。可在「Git
                        导入」中从其他项目拉取。
                    </p>
                </template>
                <form
                    v-else-if="tab === 'git' && project"
                    @submit.prevent="compareGit"
                >
                    <p>
                        只读取已保存仓库中指定提交下的配置文件。请确认来源可信，文件中没有敏感凭证。
                    </p>
                    <div class="fields">
                        <label
                            >仓库项目<select
                                v-model="sourceId"
                                required
                                @change="clearPreview"
                            >
                                <option value="">选择已保存的仓库</option>
                                <option
                                    v-for="item in gitProjects"
                                    :key="item.id"
                                    :value="item.id"
                                >
                                    {{ item.name }}
                                </option>
                            </select></label
                        >
                        <label
                            >提交 SHA<input
                                required
                                v-model.trim="commit"
                                maxlength="40"
                                @input="clearPreview"
                                placeholder="40 位小写 SHA"
                        /></label>
                        <label
                            >仓库内相对路径<input
                                required
                                v-model.trim="path"
                                maxlength="240"
                                @input="clearPreview"
                                placeholder="pipeline.yaml"
                        /></label>
                    </div>
                    <button type="submit">读取并对比</button>
                </form>
                <template v-else-if="tab === 'export' && project">
                    <p>
                        导出文件只保留凭证引用。共享模板前请检查可见内容和需重新绑定的项目。
                    </p>
                    <template v-if="file">
                        <div class="section-head">
                            <code>SHA-256 {{ file.digest }}</code
                            ><button
                                type="button"
                                class="secondary"
                                @click="download"
                            >
                                下载 {{ file.format }}
                            </button>
                        </div>
                        <details>
                            <summary>查看导出配置</summary>
                            <pre>{{ file.content }}</pre>
                        </details>
                        <details v-if="file.slots.length">
                            <summary>
                                复用时需重新绑定 {{ file.slots.length }} 项
                            </summary>
                            <ul>
                                <li v-for="slot in file.slots" :key="slot.key">
                                    {{ slot.node }} · {{ slot.label }} ·
                                    {{ slot.kind }}
                                </li>
                            </ul>
                        </details>
                        <form @submit.prevent="preparePublication">
                            <div class="fields">
                                <label
                                    >模板名称<input
                                        v-model.trim="templateName"
                                        required
                                        maxlength="64"
                                        @input="rename"
                                /></label>
                                <label
                                    >版本说明<input
                                        v-model.trim="description"
                                        maxlength="500"
                                /></label>
                            </div>
                            <button
                                type="submit"
                                class="secondary"
                                :disabled="!templateName"
                            >
                                核对模板版本
                            </button>
                        </form>
                        <p v-if="prepared">
                            {{
                                previous
                                    ? "已存在同名模板，将追加新版本。"
                                    : "将创建首个版本。"
                            }}仅发布平台模板，现有项目和套件状态保持不变。
                        </p>
                    </template>
                </template>
                <template v-else-if="tab === 'drafts' && project">
                    <p>
                        草稿须在编排画布中另行保存才会应用。若目标修订发生变化，请重新导入并核对差异。
                    </p>
                    <p v-if="!busy && !error && !drafts.length" class="empty">
                        该项目还没有导入草稿。
                    </p>
                    <article v-for="draft in drafts" :key="draft.id">
                        <strong
                            >{{ draft.templateId ? "模板草稿" : "导入草稿" }} ·
                            {{ draft.id.slice(0, 12) }}</strong
                        >
                        <small
                            >{{ draft.creator }} ·
                            <PlatformDateTime :value="draft.createdAt" /> · 基于
                            {{
                                draft.revision?.slice(0, 12) || "空白项目"
                            }}</small
                        >
                        <code>{{ draft.digest }}</code>
                        <button
                            type="button"
                            class="secondary"
                            @click="openDraft(draft)"
                        >
                            在画布中查看
                        </button>
                    </article>
                    <h3>最近的 Git 关联</h3>
                    <p v-if="!busy && !error && !links.length" class="empty">
                        该项目还没有 Git 关联。
                    </p>
                    <article v-for="(item, i) in links" :key="i">
                        <strong
                            >{{ projectName(item.sourceProjectId) }} ·
                            {{ item.path }}</strong
                        ><code>{{ item.commit }}</code>
                        <small
                            >{{
                                item.draftId
                                    ? "草稿 " + item.draftId.slice(0, 12)
                                    : "修订 " +
                                      item.projectRevision?.slice(0, 12)
                            }}
                            · {{ item.actor }} ·
                            <PlatformDateTime :value="item.linkedAt"
                        /></small>
                    </article>
                </template>
                <template v-if="delta">
                    <h3>
                        模板差异 · v{{ comparedVersion }} →
                        {{
                            tab === "export"
                                ? "当前配置"
                                : "v" + template?.version
                        }}
                    </h3>
                    <WorkflowLibraryChanges
                        :changes="delta.changes"
                        :total="delta.total"
                    />
                </template>
                <button v-if="prepared" type="button" @click="publish">
                    发布模板 v{{ (previous?.version ?? 0) + 1 }}
                </button>
            </fieldset>
            <p v-if="busy" role="status">{{ busy }}…</p>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <p v-if="notice" role="status">{{ notice }}</p>
        </section>
        <template v-if="file && tab !== 'export'">
            <WorkflowLibraryReview
                v-if="project"
                :key="inspected"
                :project="project"
                :projects="projects"
                :file="file"
                :template="template"
                :git="gitFile"
                @open-draft="openDraft"
                @pending="reviewing = $event"
            />
            <section v-else class="card">
                <h2>{{ template?.name }} · v{{ template?.version }}</h2>
                <p>请选择目标项目，核对以下绑定后再导入。</p>
                <ul>
                    <li v-for="slot in file.slots" :key="slot.key">
                        {{ slot.node }} · {{ slot.label }} · {{ slot.kind }}
                    </li>
                </ul>
                <button type="button" @click="download">
                    下载 {{ file.format }}
                </button>
                <details>
                    <summary>查看配置内容</summary>
                    <pre>{{ file.content }}</pre>
                </details>
            </section>
        </template>
    </div>
</template>

<style scoped>
.workflow-library {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 16px;
    min-width: 0;
    overflow-wrap: anywhere;
}
.workflow-library > .card {
    min-width: 0;
    margin: 0;
    container-type: inline-size;
}
.workflow-library .section-head {
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
    margin-bottom: 16px;
}
.workflow-library h2 {
    margin: 0;
}
.workflow-library .project-help {
    flex: 1 1 22rem;
    margin: 0;
    font-size: 14px;
    text-wrap: pretty;
}
.workflow-library fieldset {
    min-width: 0;
    padding: 0;
    border: 0;
    margin: 0;
}
.workflow-library article {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    align-content: start;
    gap: 8px;
    padding: 14px;
    margin: 10px 0;
    border: 1px solid #d2e2e4;
    border-radius: 10px;
    min-width: 0;
}
.workflow-library article :is(button, select) {
    min-width: 0;
    max-width: 100%;
    justify-self: start;
}
.workflow-library article.active {
    border-color: #0b756e;
    background: #f0faf9;
}
.library-tabs {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    background: none;
    padding: 0;
}
.library-tabs [aria-pressed="true"] {
    background: #0b756e;
    color: white;
}
.workflow-library h3,
.workflow-library p {
    margin: 10px 0;
}
.workflow-library .empty {
    margin: 0;
    background: #f6fafa;
    border-radius: 8px;
}
.workflow-library small {
    color: #526977;
}
.version-actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px;
}
.version-actions select {
    flex: 1 1 8rem;
}
.fields label {
    min-width: 0;
    display: grid;
    gap: 6px;
}
.workflow-library :is(input, select) {
    min-width: 0;
    max-width: 100%;
}
.fields,
.market {
    display: grid;
    gap: 12px;
    grid-template-columns: repeat(auto-fit, minmax(min(17rem, 100%), 1fr));
}
.fields {
    align-items: end;
    margin: 12px 0;
}
.market article {
    grid-template-rows: auto 1fr auto auto;
    margin: 0;
}
.market article p {
    margin: 0;
}
@container (max-width: 40rem) {
    .library-tabs {
        display: grid;
        grid-template-columns: repeat(3, minmax(0, 1fr));
    }
    .library-tabs button {
        white-space: normal;
        min-width: 0;
    }
}
@container (max-width: 34rem) {
    .library-tabs {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .workflow-library .admin-list-filters {
        display: grid;
        grid-template-columns: minmax(0, 1fr);
    }
    .workflow-library .admin-list-filters label {
        max-width: none;
    }
}
.workflow-library pre {
    max-height: 21rem;
    overflow: auto;
    white-space: pre-wrap;
    background: #f1f6f7;
    padding: 12px;
}
.workflow-library summary {
    cursor: pointer;
    color: #08675e;
    font-weight: 600;
    margin: 12px 0;
}
</style>
