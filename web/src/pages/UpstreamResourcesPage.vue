<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import { requestErrorCode } from "../api/request";
import {
    archiveUpstreamResource,
    deleteUpstreamResource,
    saveUpstreamResource,
    upstreamResourceTypes,
    type UpstreamResource,
    type UpstreamResourceLocation,
    type UpstreamResourceType,
} from "../api/upstreamResources";
import AdminFormDialog from "../components/AdminFormDialog.vue";
import UpstreamPreview from "../components/UpstreamPreview.vue";
import UpstreamResourceTable from "../components/UpstreamResourceTable.vue";
import WorkflowSpkInput from "../components/WorkflowSpkInput.vue";
import { confirmAdmin } from "../utils/adminConfirmation";

const props = defineProps<{ initialProjectId?: string }>();
const emit = defineEmits<{
    "open-project-section": [section: string, projectId: string];
}>();
const tab = ref<"library" | "git">(props.initialProjectId ? "git" : "library");
const refresh = ref(0);
const editor = ref(false);
const saving = ref(false);
const changing = ref(false);
const artifactReady = ref(false);
const editError = ref("");
const notice = ref("");
const error = ref("");
const current = ref<UpstreamResource>();
const name = ref("");
const type = ref<UpstreamResourceType>("SOURCE_ARCHIVE");
const location = ref<UpstreamResourceLocation>({});
const gitProjects = ref<BuildProject[]>([]);
const gitProjectId = ref("");
const gitProjectsError = ref("");
const gitType = computed(
    () => type.value === "SOURCE_ARCHIVE" || type.value === "RELEASE",
);
const httpsType = computed(
    () => type.value === "ARCHIVE" || type.value === "DIRECT",
);
const needsDigest = computed(
    () =>
        httpsType.value ||
        type.value === "RELEASE" ||
        type.value === "STORED_ARCHIVE",
);
const artifactId = computed({
    get: () => location.value.artifactId ?? "",
    set: (value: string) => {
        location.value.artifactId = value;
    },
});
const canSave = computed(
    () =>
        !saving.value &&
        (type.value !== "UPLOAD" || (artifactId.value && artifactReady.value)),
);

watch(
    () => props.initialProjectId,
    (projectId) => {
        if (projectId) tab.value = "git";
    },
);

function openLibrary() {
    tab.value = "library";
}

function openGitSettings() {
    tab.value = "git";
}

async function loadGitProjects() {
    if (gitProjects.value.length) return;
    gitProjectsError.value = "";
    try {
        gitProjects.value = ((await listBuildProjects()) ?? []).filter(
            (project) => Boolean(project.repository),
        );
    } catch {
        gitProjectsError.value =
            "暂时无法读取已有 Git 项目，可直接输入仓库地址。";
    }
}

function edit(resource?: UpstreamResource) {
    artifactReady.value = false;
    current.value = resource;
    name.value = resource?.name ?? "";
    type.value = resource?.type ?? "SOURCE_ARCHIVE";
    location.value = { ...resource?.location };
    gitProjectId.value = "";
    editError.value = "";
    editor.value = true;
    if (gitType.value && !resource) void loadGitProjects();
}

function addResource() {
    edit();
}

function resetType() {
    artifactReady.value = false;
    location.value = {};
    gitProjectId.value = "";
    if (gitType.value) void loadGitProjects();
}

function autofillGitProject() {
    const project = gitProjects.value.find(
        (item) => item.id === gitProjectId.value,
    );
    if (!project?.repository) return;
    location.value.repository = project.repository;
    if (type.value === "RELEASE")
        location.value.suffix = project.releaseAssetSuffix ?? "";
}

async function save() {
    if (!canSave.value) return;
    saving.value = true;
    editError.value = "";
    error.value = "";
    notice.value = "";
    try {
        await saveUpstreamResource(
            { name: name.value, type: type.value, location: location.value },
            current.value,
        );
        notice.value = "资源修订已保存。";
        editor.value = false;
        refresh.value++;
    } catch (failure) {
        editError.value =
            failure instanceof Error ? failure.message : "保存上游资源失败";
    } finally {
        saving.value = false;
    }
}

function archive(resource: UpstreamResource) {
    return changeResource(resource, "归档");
}

function remove(resource: UpstreamResource) {
    return changeResource(resource, "删除");
}

async function changeResource(
    resource: UpstreamResource,
    action: "归档" | "删除",
) {
    if (changing.value) return;
    changing.value = true;
    const deleting = action === "删除";
    try {
        const confirmed = await confirmAdmin({
            title: action + "上游资源",
            message: deleting
                ? `将永久删除「${resource.name}」及其所有修订，无法恢复。不会删除安装包或归档文件。仍被引用的资源无法删除。`
                : `归档「${resource.name}」后，节点选择器将隐藏此资源。已保存的流程仍可运行此前绑定的修订。`,
            confirmLabel: action + "资源",
        });
        if (!confirmed) return;
        error.value = "";
        notice.value = "";
        if (deleting) await deleteUpstreamResource(resource);
        else await archiveUpstreamResource(resource);
        notice.value = `已${action}资源「${resource.name}」。`;
        refresh.value++;
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : action + "上游资源失败";
        const code = requestErrorCode(failure);
        if (code === "0030072" || code === "0030073") refresh.value++;
    } finally {
        changing.value = false;
    }
}

function openProjectSection(section: string, projectId: string) {
    emit("open-project-section", section, projectId);
}
</script>

<template>
    <div class="resource-tabs" aria-label="上游资源视图">
        <button
            type="button"
            class="secondary"
            :aria-pressed="tab === 'library'"
            @click="openLibrary"
        >
            资源库
        </button>
        <button
            type="button"
            class="secondary"
            :aria-pressed="tab === 'git'"
            @click="openGitSettings"
        >
            Git 项目配置
        </button>
    </div>
    <UpstreamPreview
        v-if="tab === 'git'"
        :initial-project-id="initialProjectId"
        @open-project-section="openProjectSection"
    />
    <section v-else class="card">
        <div class="section-head">
            <h2>已保存资源</h2>
            <button type="button" :disabled="changing" @click="addResource">
                新建资源
            </button>
        </div>
        <p v-if="notice" class="success" role="status">{{ notice }}</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <UpstreamResourceTable
            :refresh="refresh"
            :changing="changing"
            @edit="edit"
            @archive="archive"
            @remove="remove"
        />
    </section>

    <AdminFormDialog
        v-model="editor"
        :title="current ? '编辑上游资源' : '新建上游资源'"
        :busy="saving"
    >
        <form class="form-stack" @submit.prevent="save">
            <label>
                资源名称
                <input v-model.trim="name" required maxlength="120" />
            </label>
            <label>
                资源类型
                <select
                    v-model="type"
                    :disabled="Boolean(current)"
                    @change="resetType"
                >
                    <option
                        v-for="(label, key) in upstreamResourceTypes"
                        :key="key"
                        :value="key"
                    >
                        {{ label }}
                    </option>
                </select>
            </label>
            <template v-if="gitType">
                <label v-if="gitProjects.length && !current">
                    从现有 Git 项目填充
                    <select v-model="gitProjectId" @change="autofillGitProject">
                        <option value="">手动填写仓库</option>
                        <option
                            v-for="project in gitProjects"
                            :key="project.id"
                            :value="project.id"
                        >
                            {{ project.name }}
                        </option>
                    </select>
                </label>
                <small v-if="gitProjectsError">{{ gitProjectsError }}</small>
                <label>
                    {{
                        type === "SOURCE_ARCHIVE"
                            ? "GitHub 仓库"
                            : "支持 Release 的 HTTPS Git 仓库"
                    }}
                    <input
                        v-model.trim="location.repository"
                        type="url"
                        required
                        maxlength="2048"
                        placeholder="https://github.com/组织/仓库"
                    />
                </label>
            </template>
            <label v-if="type === 'SOURCE_ARCHIVE'">
                固定提交 SHA
                <input
                    v-model.trim="location.commit"
                    required
                    minlength="40"
                    maxlength="40"
                    pattern="[a-fA-F0-9]{40}"
                />
            </label>
            <template v-if="type === 'RELEASE'">
                <label>
                    发行标签
                    <input
                        v-model.trim="location.tag"
                        required
                        maxlength="255"
                    />
                </label>
                <label>
                    附件文件名后缀
                    <input
                        v-model.trim="location.suffix"
                        required
                        maxlength="128"
                        placeholder="例如 -x86_64.spk"
                    />
                </label>
            </template>
            <label v-if="httpsType">
                HTTPS 下载地址
                <input
                    v-model.trim="location.url"
                    type="url"
                    required
                    maxlength="2048"
                />
            </label>
            <label v-if="needsDigest">
                {{
                    type === "STORED_ARCHIVE"
                        ? "平台归档 SHA-256"
                        : "文件 SHA-256"
                }}
                <input
                    v-model.trim="location.sha256"
                    required
                    minlength="64"
                    maxlength="64"
                    pattern="[a-fA-F0-9]{64}"
                />
            </label>
            <WorkflowSpkInput
                v-if="type === 'UPLOAD'"
                v-model="artifactId"
                :disabled="saving"
                @ready="artifactReady = $event"
            />
            <small v-if="current"
                >保存会创建新修订。已绑定的节点可以在选择器中切换修订。</small
            >
            <p v-if="editError" class="error" role="alert">{{ editError }}</p>
            <button type="submit" :disabled="!canSave">保存资源</button>
        </form>
    </AdminFormDialog>
</template>

<style scoped>
.resource-tabs {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
    margin-bottom: 1rem;
}
.resource-tabs [aria-pressed="true"] {
    background: #e1f3ef;
    color: #16554f;
    border-color: #68a6a1;
}
</style>
