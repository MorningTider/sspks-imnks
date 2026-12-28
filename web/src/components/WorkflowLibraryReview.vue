<script setup lang="ts">
import { computed, ref } from "vue";
import type { BuildProject } from "../api/buildTasks";
import {
    previewLibraryPlan,
    saveLibraryDraft,
    linkGitFile,
    type GitComparison,
    type LibraryDocument,
    type LibraryPreview,
    type LibraryDraft,
    type LibraryTemplate,
} from "../api/workflowLibrary";
import {
    canSaveDraft,
    importPlan,
    saveDocument,
} from "../utils/workflowLibrary";
import WorkflowLibraryChanges from "./WorkflowLibraryChanges.vue";
import WorkflowBindings from "./WorkflowBindings.vue";

const props = defineProps<{
    file: LibraryDocument;
    project: BuildProject;
    projects: BuildProject[];
    template?: LibraryTemplate;
    git?: GitComparison;
    reviewed?: { revision: string | null };
}>();
const emit = defineEmits<{
    openDraft: [draft: LibraryDraft];
    pending: [busy: boolean];
}>();
const bindings = ref<Record<string, string>>(Object.create(null));
function plan() {
    return importPlan(
        props.project.id,
        props.file,
        bindings.value,
        props.template,
    );
}
const preview = ref<LibraryPreview>();
const draft = ref<LibraryDraft>();
const linked = ref(false);
const error = ref("");
const busy = ref("");
const currentMatch = computed(
    () =>
        !!props.git?.projectRevision &&
        props.git.digest === props.git.previousDigest &&
        props.git.projectId === props.project.id,
);
const ready = computed(
    () => !busy.value && !draft.value && canSaveDraft(preview.value),
);
const title = computed(() =>
    props.template
        ? props.template.name + " · v" + props.template.version
        : props.git?.path || "导入配置",
);
function download() {
    saveDocument(props.file, title.value);
}
function bind(key: string, value: string) {
    if (busy.value || draft.value) return;
    bindings.value[key] = value;
    preview.value = undefined;
    error.value = "";
}
async function run(label: string, action: () => Promise<void>) {
    if (busy.value) return;
    emit("pending", true);
    busy.value = label;
    error.value = "";
    try {
        await action();
    } catch (cause) {
        error.value =
            cause instanceof Error ? cause.message : "操作失败，请稍后重试。";
    } finally {
        busy.value = "";
        emit("pending", false);
    }
}
function compare() {
    if (draft.value) return;
    return run("正在校验绑定并比较项目修订", async () => {
        preview.value = undefined;
        const result = await previewLibraryPlan(plan());
        if (!result || result.digest !== props.file.digest)
            throw new Error("预览摘要与所选文件不一致，请重新读取。");
        if (
            props.reviewed &&
            (result.revision ?? null) !== (props.reviewed.revision ?? null)
        )
            throw new Error("项目当前修订与已审核草稿不一致，请重新提交审核。");
        preview.value = result;
    });
}
async function link() {
    const file = props.git;
    if (
        !file ||
        file.projectId !== props.project.id ||
        (!draft.value && !currentMatch.value)
    )
        return;
    const result = await linkGitFile(file, draft.value?.id);
    if (
        !result ||
        (result.draftId ?? null) !== (draft.value?.id ?? null) ||
        result.digest !== file.digest
    )
        throw new Error("无法确认 Git 关联结果，请刷新关联记录核对。");
    linked.value = true;
}
function retryLink() {
    if (linked.value) return;
    return run("正在重新核对 Git 文件并关联", link);
}
function save() {
    if (!ready.value || !preview.value) return;
    const expectedRevision = preview.value.revision ?? "";
    return run("正在保存草稿", async () => {
        const result = await saveLibraryDraft({
            ...plan(),
            expectedRevision,
        });
        if (
            !result ||
            result.projectId !== props.project.id ||
            result.digest !== props.file.digest
        )
            throw new Error("无法核对草稿，请先查看草稿列表。");
        draft.value = result;
        if (props.git) {
            busy.value = "草稿已保存，正在核对 Git 关联";
            linked.value = false;
            await link();
        }
    });
}
function openDraft() {
    if (draft.value && !busy.value) emit("openDraft", draft.value);
}
</script>
<template>
    <section class="card review">
        <div class="section-head">
            <h2>{{ title }}</h2>
            <button type="button" class="secondary" @click="download">
                下载 {{ file.format }}
            </button>
        </div>
        <p>
            目标项目 <strong>{{ project.name }}</strong> · {{ file.source }} ·
            {{ file.slots.length }} 项本地绑定
        </p>
        <p>导入后请在画布中重新核对触发器、脚本、审批与通知设置。</p>
        <small
            >SHA-256 <code>{{ file.digest }}</code></small
        >
        <details>
            <summary>查看 {{ file.format }} 配置内容</summary>
            <pre>{{ file.content }}</pre>
        </details>
        <div v-if="git" class="git">
            <h3>与已保存流水线的 Git 差异</h3>
            <code>{{ git.commit }} · {{ git.path }}</code>
            <WorkflowLibraryChanges
                :changes="git.changes"
                :total="git.changeCount"
                :truncated="git.truncated"
            />
            <button
                v-if="currentMatch && !draft && !linked"
                type="button"
                class="secondary"
                :disabled="!!busy"
                @click="retryLink"
            >
                关联相同内容的当前修订
            </button>
            <p v-if="linked && !draft" role="status">当前修订已关联此提交。</p>
        </div>
        <fieldset :disabled="!!busy || !!draft">
            <WorkflowBindings
                :slots="file.slots"
                :project-id="project.id"
                :projects="projects"
                :bindings="bindings"
                :missing="preview?.missing"
                @bind="bind"
            />
        </fieldset>
        <div v-if="!draft">
            <p>
                保存草稿不会改动现有流水线，不会启动调度、构建或发布。{{
                    git
                        ? "保存后将重新读取指定 Git 文件，核对摘要并记录关联。"
                        : ""
                }}
            </p>
            <button
                type="button"
                :disabled="!!busy"
                class="secondary"
                @click="compare"
            >
                校验并对比目标项目
            </button>
            <section v-if="preview" class="preview">
                <h3>
                    目标{{
                        preview.revision
                            ? "修订 · " + preview.revision.slice(0, 12)
                            : "项目尚无已保存修订"
                    }}
                </h3>
                <p v-if="preview.missing.length" role="alert" class="error">
                    仍有 {{ preview.missing.length }} 项未绑定，请检查上方标记。
                </p>
                <ul v-if="preview.issues.length" class="error" role="alert">
                    <li v-for="(issue, i) in preview.issues" :key="i">
                        {{ issue }}
                    </li>
                </ul>
                <ul
                    v-if="preview.warnings.length"
                    class="warnings"
                    role="status"
                >
                    <li v-for="(warning, i) in preview.warnings" :key="i">
                        {{ warning }}
                    </li>
                </ul>
                <small v-if="preview.changes.length >= 100"
                    >项目比较最多展示前 100 处差异。</small
                >
                <p
                    v-if="
                        !preview.valid &&
                        !preview.issues.length &&
                        !preview.missing.length
                    "
                    class="error"
                    role="alert"
                >
                    校验未通过，请核对目标项目和环境配置。
                </p>
                <WorkflowLibraryChanges :changes="preview.changes" />
                <button type="button" :disabled="!ready" @click="save">
                    仅保存为草稿
                </button>
            </section>
        </div>
        <div v-else class="preview">
            <p role="status">草稿已保存 · {{ draft.id }}。现有修订保持不变。</p>
            <p v-if="git && linked" role="status">已关联 Git 提交。</p>
            <p v-if="git && !linked && !busy" class="error">
                草稿已保留，但 Git 关联尚未成功。
            </p>
            <div class="row-actions">
                <button
                    v-if="git && !linked"
                    type="button"
                    class="secondary"
                    :disabled="!!busy"
                    @click="retryLink"
                >
                    重试关联
                </button>
                <button type="button" :disabled="!!busy" @click="openDraft">
                    在编排画布中查看草稿
                </button>
            </div>
        </div>
        <p v-if="busy" role="status">{{ busy }}…</p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
    </section>
</template>
<style scoped>
.warnings {
    color: #925309;
}
.review,
fieldset {
    min-width: 0;
    overflow-wrap: anywhere;
}
.review .section-head {
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
}
.review h2 {
    margin: 0;
    min-width: 0;
}
fieldset {
    padding: 0;
    border: 0;
    margin: 0;
}
.review summary {
    cursor: pointer;
    color: #08675e;
    font-weight: 600;
}
.review details {
    margin: 14px 0;
}
pre {
    white-space: pre-wrap;
    overflow: auto;
    max-height: 24rem;
    background: #f4f8fa;
    padding: 12px;
}
small {
    color: #526977;
}
.preview,
.git {
    margin-top: 14px;
    padding: 14px;
    background: #f2f8f8;
    border-radius: 8px;
}
</style>
