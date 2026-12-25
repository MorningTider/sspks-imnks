<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    myProjects,
    projectSpace,
    readDraft,
    reviewDraft,
    type ProjectSpace,
    type SpaceProject,
    type ProjectDraft,
    type DraftDocument,
} from "../api/memberSpace";
import {
    inspectFile,
    type LibraryDraft,
    type LibraryDocument,
} from "../api/workflowLibrary";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import {
    draftActions,
    draftStates,
    roleNames,
    watchAccess,
} from "../utils/memberSpace";
import { authorizationDenied } from "../api/request";
import { workflowRunLabels } from "../utils/workflowTrace";
import { saveDocument } from "../utils/workflowLibrary";
import PlatformDateTime from "../components/PlatformDateTime.vue";
import MemberDraftForm from "../components/MemberDraftForm.vue";
import WorkflowLibraryReview from "../components/WorkflowLibraryReview.vue";

const props = defineProps<{ username: string; administrator: boolean }>();
const emit = defineEmits<{ openDraft: [projectId: string, draftId: string] }>();
const projects = ref<SpaceProject[]>([]);
const selected = ref("");
const space = ref<ProjectSpace>();
const project = computed(() => space.value?.project);
const document = ref<DraftDocument>();
const draft = computed(() => document.value?.draft);
const actions = computed(() =>
    draft.value && project.value
        ? draftActions(project.value, draft.value, props.username)
        : undefined,
);
const note = ref("");
const busy = ref(false);
const pending = ref(false);
const locked = computed(() => busy.value || pending.value);
const error = ref("");
const notice = ref("");
const migration = ref<{
    file: LibraryDocument;
    project: BuildProject;
    projects: BuildProject[];
}>();
function close() {
    document.value = undefined;
    note.value = "";
    migration.value = undefined;
}
function revoked() {
    close();
    projects.value = [];
    space.value = undefined;
    selected.value = "";
    error.value = "项目授权已变化，请刷新项目。";
}
async function checkAccess() {
    if (props.administrator || locked.value) return;
    const current = space.value;
    try {
        const latest = await myProjects();
        if (locked.value || current !== space.value) return;
        const item = latest.find((p) => p.projectId === selected.value);
        if (current && item?.role !== current.project.role) revoked();
        projects.value = latest;
    } catch (e) {
        if (authorizationDenied(e) && !locked.value && current === space.value)
            revoked();
    }
}
watchAccess(checkAccess);
async function run(action: () => Promise<void>) {
    if (locked.value) return;
    error.value = notice.value = "";
    busy.value = true;
    try {
        await action();
    } catch (e) {
        close();
        if (authorizationDenied(e)) revoked();
        error.value = e instanceof Error ? e.message : "项目操作失败，请刷新。";
    } finally {
        busy.value = false;
    }
}
async function detail() {
    close();
    space.value = undefined;
    if (!selected.value) return;
    const result = await projectSpace(selected.value);
    if (result.project.projectId !== selected.value)
        throw new Error("返回项目与所选项目不一致，请刷新。");
    space.value = result;
}
function load() {
    return run(async () => {
        close();
        space.value = undefined;
        projects.value = [];
        projects.value = await myProjects();
        if (!projects.value.some((p) => p.projectId === selected.value))
            selected.value = "";
        if (!selected.value && projects.value.length === 1)
            selected.value = projects.value[0].projectId;
        await detail();
    });
}
function choose() {
    return run(detail);
}
function submitted(id: string) {
    return run(async () => {
        notice.value = "已提交草稿 " + id + "。请由其他审核人处理。";
        await detail();
    });
}
function view(d: ProjectDraft) {
    const target = project.value;
    if (!target || !draftActions(target, d, props.username).read) return;
    return run(async () => {
        close();
        const result = await readDraft(target.projectId, d.id);
        if (
            result.draft.projectId !== target.projectId ||
            result.draft.id !== d.id ||
            result.draft.digest !== d.digest ||
            !draftActions(target, result.draft, props.username).read
        )
            throw new Error("无法确认草稿身份，请刷新。");
        document.value = result;
    });
}
function review(approved: boolean) {
    const current = draft.value;
    if (!current || !actions.value?.review || note.value.length > 300) return;
    return run(async () => {
        const result = await reviewDraft(current, approved, note.value.trim());
        if (
            !result ||
            result.id !== current.id ||
            result.digest !== current.digest ||
            result.projectId !== current.projectId
        )
            throw new Error("未能核对审批结果，请刷新。");
        notice.value =
            "审核已登记 · " + draftStates[result.status] + "。当前流水线未变。";
        await detail();
    });
}
function download() {
    if (document.value && actions.value?.read)
        saveDocument(document.value, "draft-" + document.value.draft.id);
}
function prepare() {
    const doc = document.value;
    if (!props.administrator || !doc || !actions.value?.import) return;
    return run(async () => {
        const [file, all] = await Promise.all([
            inspectFile(doc),
            listBuildProjects(),
        ]);
        const target = all?.find((p) => p.id === doc.draft.projectId);
        if (!target || !all || file?.digest !== doc.draft.digest)
            throw new Error("不能核对已审核草稿的目标项目或摘要。");
        migration.value = { project: target, projects: all, file };
    });
}
function openDraft(d: LibraryDraft) {
    if (
        props.administrator &&
        actions.value?.import &&
        draft.value?.projectId === d.projectId &&
        d.digest === draft.value.digest
    )
        emit("openDraft", d.projectId, d.id);
}
onMounted(load);
</script>
<template>
    <div class="project-space">
        <section class="card">
            <div class="section-head">
                <label
                    >项目
                    <select
                        v-model="selected"
                        :disabled="locked"
                        @change="choose"
                    >
                        <option value="">选择有权访问的项目</option>
                        <option
                            v-for="p in projects"
                            :key="p.projectId"
                            :value="p.projectId"
                        >
                            {{ p.name }} · {{ roleNames[p.role] }}
                        </option>
                    </select></label
                >
                <button
                    class="secondary"
                    type="button"
                    :disabled="locked"
                    @click="load"
                >
                    刷新项目
                </button>
            </div>
            <p v-if="busy" role="status">正在读取项目…</p>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <p v-if="notice" class="success" role="status">{{ notice }}</p>
            <p v-if="!projects.length && !busy && !error">
                目前没有已授权的项目。
            </p>
            <template v-if="project">
                <h2>{{ project.name }} · {{ roleNames[project.role] }}</h2>
                <p>
                    {{ project.source }} · 当前修订
                    <code>{{ project.revision || "尚无" }}</code>
                </p>
                <p>
                    审核通过后仍需管理员绑定目标环境并在画布中显式保存。流水线中的待办请到「待我审批」查看。
                </p>
            </template>
        </section>
        <template v-if="space && project">
            <MemberDraftForm
                v-if="project.role === 'DEVELOPER' || project.role === 'ADMIN'"
                :key="project.projectId"
                :project="project"
                :locked="busy"
                @pending="pending = $event"
                @submitted="submitted"
                @revoked="revoked"
            />
            <section class="card">
                <h2>配置草稿 · {{ space.drafts.length }}</h2>
                <p v-if="!space.drafts.length">暂时没有草稿。</p>
                <div class="table-wrap" v-else>
                    <table>
                        <thead>
                            <tr>
                                <th>提交人及时间</th>
                                <th>草稿与摘要</th>
                                <th>审核状态</th>
                                <th>操作</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="row in space.drafts" :key="row.id">
                                <th scope="row">
                                    {{ row.creator }}<br /><PlatformDateTime
                                        :value="row.createdAt"
                                    />
                                </th>
                                <td>
                                    {{ row.id.slice(0, 12) }}<br /><code
                                        :title="row.digest"
                                        >SHA-256
                                        {{ row.digest.slice(0, 12) }}…</code
                                    >
                                </td>
                                <td>
                                    {{ draftStates[row.status] }}
                                    {{ row.reviewer ?? "" }}
                                    <small
                                        v-if="row.revision !== project.revision"
                                    >
                                        · 旧修订</small
                                    >
                                </td>
                                <td>
                                    <button
                                        v-if="
                                            draftActions(project, row, username)
                                                .read
                                        "
                                        class="secondary"
                                        :disabled="locked"
                                        type="button"
                                        @click="view(row)"
                                    >
                                        查看配置</button
                                    ><span v-else>仅摘要</span>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </section>
            <section class="card" v-if="document && draft && actions?.read">
                <div class="section-head">
                    <h2>
                        {{ draftStates[draft.status] }} · {{ document.format }}
                    </h2>
                    <div class="row-actions">
                        <button
                            type="button"
                            class="secondary"
                            :disabled="locked"
                            @click="download"
                        >
                            下载配置
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            :disabled="locked"
                            @click="close"
                        >
                            关闭详情
                        </button>
                    </div>
                </div>
                <p>
                    {{ draft.creator }} 提交 · 草稿 <code>{{ draft.id }}</code>
                </p>
                <p>
                    基于修订 <code>{{ draft.revision || "尚无" }}</code>
                </p>
                <p>
                    SHA-256 <code>{{ draft.digest }}</code>
                </p>
                <p v-if="draft.reviewer">
                    审核人 {{ draft.reviewer }} ·
                    <PlatformDateTime :value="draft.reviewedAt" />
                    {{ draft.note }}
                </p>
                <pre>{{ document.content }}</pre>
                <p v-if="!actions.current">
                    当前修订与草稿不一致，若要应用请基于新修订重新提交审核。
                </p>
                <template v-else-if="actions.review">
                    <label
                        >审核意见（可选）<input
                            v-model="note"
                            :disabled="locked"
                            maxlength="300"
                        />
                    </label>
                    <div class="row-actions">
                        <button
                            :disabled="locked"
                            type="button"
                            @click="review(true)"
                        >
                            通过草稿</button
                        ><button
                            type="button"
                            class="secondary"
                            :disabled="locked"
                            @click="review(false)"
                        >
                            驳回草稿
                        </button>
                    </div>
                </template>
                <p
                    v-else-if="
                        draft.status === 'PENDING' && draft.creator === username
                    "
                >
                    本人提交的草稿须由其他审核人处理。
                </p>
                <button
                    v-if="administrator && actions.import && !migration"
                    type="button"
                    :disabled="locked"
                    @click="prepare"
                >
                    核对并重新绑定
                </button>
            </section>
            <WorkflowLibraryReview
                v-if="migration && draft && administrator"
                :key="draft.id"
                :project="migration.project"
                :projects="migration.projects"
                :file="migration.file"
                :reviewed="draft"
                @pending="pending = $event"
                @open-draft="openDraft"
            />
            <section class="card">
                <h2>最近运行</h2>
                <p v-if="!space.runs.length">暂无运行记录。</p>
                <div v-else class="table-wrap">
                    <table>
                        <thead>
                            <tr>
                                <th>运行 ID</th>
                                <th>修订</th>
                                <th>状态</th>
                                <th>创建时间</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="item in space.runs" :key="item.id">
                                <th scope="row">{{ item.id }}</th>
                                <td>{{ item.revision || "—" }}</td>
                                <td>
                                    {{
                                        workflowRunLabels[item.state] ??
                                        item.state
                                    }}
                                </td>
                                <td>
                                    <PlatformDateTime :value="item.createdAt" />
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </section>
        </template>
    </div>
</template>
<style scoped>
.project-space {
    min-width: 0;
    overflow-wrap: anywhere;
}
.project-space label {
    display: grid;
    gap: 6px;
    min-width: 0;
    max-width: 100%;
    margin: 8px 0;
}
.project-space .section-head {
    align-items: center;
}
.project-space .section-head label {
    width: min(24rem, 100%);
}
.project-space :is(select, input) {
    min-width: 0;
    max-width: 100%;
}
.table-wrap {
    overflow-x: auto;
}
.table-wrap table {
    min-width: 35rem;
}
.project-space pre {
    padding: 14px;
    background: #edf6f6;
    max-height: 24rem;
    overflow: auto;
    white-space: pre-wrap;
}
</style>
