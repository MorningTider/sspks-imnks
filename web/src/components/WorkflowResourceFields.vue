<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { UpstreamResource } from "../api/upstreamResources";
import {
    previewWorkflowResource,
    type WorkflowResourcePreview,
    type WorkflowStep,
    type WorkflowValuePort,
} from "../api/upstreamWorkflow";
import {
    requiresSourceConfirmation,
    resourceLabels,
    resourceModes,
    resourcePin,
} from "../utils/workflowResources";
import WorkflowCatalogFields from "./WorkflowCatalogFields.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import UpstreamResourceTable from "./UpstreamResourceTable.vue";
import WorkflowPortBindings from "./WorkflowPortBindings.vue";
import WorkflowSpkInput from "./WorkflowSpkInput.vue";

const props = defineProps<{
    sources: (WorkflowValuePort & { stepId: string; label: string })[];
    projectId: string;
    repository?: string | null;
    projectMode?: string;
    hasGitSource?: boolean;
}>();
const step = defineModel<WorkflowStep>({ required: true });
const emit = defineEmits<{ mode: [value: string] }>();
const picker = ref(false);
const pinned = computed(() => step.value.settings?.resource);
const mode = computed(() =>
    resourceModes.find((item) => item.value === step.value.value),
);
const modes = computed(() =>
    resourceModes.filter(
        ({ value }) =>
            value === step.value.value ||
            (value === "GIT"
                ? Boolean(props.repository) &&
                  !props.hasGitSource &&
                  !step.value.after.length
                : value === "PROJECT_RELEASE"
                  ? props.projectMode === "RELEASE"
                  : value !== "LOCAL_APPLICATION" ||
                    props.projectMode === "WORKSPACE"),
    ),
);
const uploaded = computed({
    get: () =>
        String(
            step.value.values?.inputs.find((item) => item.name === "artifactId")
                ?.literal ?? "",
        ),
    set: (id: string) => {
        step.value.values = {
            inputs: id
                ? [{ name: "artifactId", type: "STRING", literal: id }]
                : [],
            outputs: [],
        };
    },
});
const confirmed = computed({
    get: () => step.value.settings?.confirmed === true,
    set: (value: boolean) => {
        step.value.settings = { ...step.value.settings, confirmed: value };
    },
});

const useCatalogDownloadToken = computed({
    get: () => step.value.settings?.useCatalogDownloadToken === true,
    set: (value: boolean) => {
        step.value.settings = {
            ...step.value.settings,
            useCatalogDownloadToken: value,
        };
    },
});

function resetCatalogAuthorization() {
    confirmed.value = false;
    useCatalogDownloadToken.value = false;
}

const preview = ref<WorkflowResourcePreview>();
const previewError = ref("");
const previewing = ref(false);
let previewVersion = 0;
watch(
    () => [step.value.value, step.value.values, pinned.value],
    () => {
        previewVersion++;
        preview.value = undefined;
        previewError.value = "";
        previewing.value = false;
    },
    { deep: true },
);

async function loadPreview() {
    const version = ++previewVersion;
    previewing.value = true;
    previewError.value = "";
    try {
        const result = await previewWorkflowResource(
            props.projectId,
            step.value,
        );
        if (version === previewVersion) preview.value = result ?? undefined;
    } catch (failure) {
        if (version === previewVersion)
            previewError.value =
                failure instanceof Error ? failure.message : "无法解析候选资源";
    } finally {
        if (version === previewVersion) previewing.value = false;
    }
}

function changeMode(event: Event) {
    emit("mode", (event.target as HTMLSelectElement).value);
}

function openPicker() {
    picker.value = true;
}

function selectResource(resource: UpstreamResource) {
    if (resource.type !== step.value.value) emit("mode", resource.type);
    step.value.settings = {
        ...step.value.settings,
        confirmed:
            pinned.value?.revisionId === resource.revisionId && confirmed.value,
        resource: resourcePin(resource),
    };
    step.value.values = null;
    picker.value = false;
}

function unlinkResource() {
    step.value.settings = { ...step.value.settings, resource: null };
}
</script>

<template>
    <div class="resource-controls">
        <button type="button" class="secondary" @click="openPicker">
            {{ pinned ? "更换资源或修订" : "从上游资源选择" }}
        </button>
        <button
            v-if="pinned"
            type="button"
            class="secondary"
            @click="unlinkResource"
        >
            取消绑定
        </button>
    </div>
    <AdminFormDialog v-model="picker" title="选择上游资源" wide>
        <UpstreamResourceTable picker @select="selectResource" />
    </AdminFormDialog>
    <template v-if="pinned">
        <p>
            {{ pinned.name }} · {{ pinned.followLatest ? "起始" : "固定" }}修订
            {{ pinned.revision }}
        </p>
        <template
            v-if="step.value === 'RELEASE' && pinned.followLatest != null"
        >
            <label class="schedule-switch">
                <input v-model="pinned.followLatest" type="checkbox" />
                跟随资源库中已核验的新版本
            </label>
            <small v-if="pinned.followLatest">
                新运行使用同一来源最近一次核验通过的修订，重试沿用原版本。修改仓库或匹配规则后需重新选择资源。
            </small>
            <small v-else>即使资源库有更新，新运行仍使用上面选定的修订。</small>
        </template>
    </template>
    <label v-else>
        来源类型
        <select aria-label="来源类型" :value="step.value" @change="changeMode">
            <option v-for="item in modes" :key="item.value" :value="item.value">
                {{ item.label }}
            </option>
        </select>
    </label>
    <p v-if="!pinned && step.value === 'GIT'">
        {{ repository }} · 版本和凭证由项目配置提供
    </p>
    <WorkflowSpkInput
        v-else-if="!pinned && step.value === 'UPLOAD'"
        v-model="uploaded"
    />
    <p v-else-if="!pinned && step.value === 'LOCAL_APPLICATION'">
        运行时上传已编译的 .tar.gz 应用归档，并将归档输出连到「生成 SPK」。
    </p>
    <WorkflowCatalogFields
        v-else-if="!pinned && step.value === 'CATALOG'"
        v-model="step.values"
        v-model:use-download-token="useCatalogDownloadToken"
        @source-change="resetCatalogAuthorization"
    />
    <WorkflowPortBindings
        v-else-if="!pinned && mode?.inputs.length"
        v-model="step.values"
        :inputs="mode.inputs"
        :hints="
            step.value === 'BINARY'
                ? { ...resourceLabels, name: '归档内文件名' }
                : resourceLabels
        "
        :sources="sources"
    />
    <small v-if="step.value === 'BINARY'">
        按 SHA-256
        核验原始文件并生成构建归档，后续可绑定到构建步骤。文件应与目标架构及 DSM
        运行库兼容。
    </small>
    <small v-if="step.value === 'WEBSITE_RELEASE'"
        >按发行标签解析网页中的版本占位符，再核对仓库中同名附件的
        SHA-256。</small
    >
    <label
        v-if="requiresSourceConfirmation(step.value)"
        class="schedule-switch"
    >
        <input v-model="confirmed" type="checkbox" />
        已确认可下载并用于所选发布渠道
    </label>
    <button
        v-if="step.value !== 'LOCAL_APPLICATION'"
        type="button"
        class="secondary"
        :disabled="previewing"
        @click="loadPreview"
    >
        {{ previewing ? "正在解析…" : "预览候选" }}
    </button>
    <p v-if="previewError" role="alert" class="error">{{ previewError }}</p>
    <dl v-if="preview" class="resource-preview" aria-label="资源候选">
        <template
            v-for="[label, value] in [
                ['版本', preview.version],
                ['提交', preview.commit],
                ['文件', preview.file],
                ['SHA-256', preview.sha256],
                ['地址', preview.address],
            ]"
            :key="label"
        >
            <dt v-if="value">{{ label }}</dt>
            <dd v-if="value">{{ value }}</dd>
        </template>
    </dl>
</template>

<style scoped>
.resource-controls {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
}
.resource-preview {
    display: grid;
    grid-template-columns: max-content minmax(0, 1fr);
    gap: 5px 10px;
}
.resource-preview dd {
    margin: 0;
    overflow-wrap: anywhere;
}
</style>
