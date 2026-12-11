<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
    approvePipeline,
    createPipeline,
    type PipelineDraft,
    type PipelineRevision,
} from "../api/buildTasks";
import { nativeServiceScript } from "../utils/nativeServiceScript";
import BuildPackageMetadataFields from "./BuildPackageMetadataFields.vue";

const props = defineProps<{
    projectId: string;
    revision?: PipelineRevision;
    versionFromTag?: boolean;
}>();
const emit = defineEmits<{ approved: [revision: PipelineRevision] }>();
const info = ref("");
const icon = ref("");
const iconMode = ref<"ARCHIVE" | "PROJECT" | "PAYLOAD" | "UPLOAD" | "KEEP">(
    "PROJECT",
);
const iconUpload = ref("");
const iconFileReading = ref(false);
const service = ref("");
const beforeUpgrade = ref("");
const afterUpgrade = ref("");
const command = ref("");
const dataDirectory = ref("");
const busy = ref(false);
const error = ref("");
const draft = ref<PipelineRevision>();

watch(
    () => props.revision,
    (revision) => {
        info.value = revision?.packageInfoSource ?? revision?.packageInfo ?? "";
        icon.value = revision?.payloadIconPath ?? "";
        if (!revision) iconMode.value = "PROJECT";
        else if (icon.value) iconMode.value = "PAYLOAD";
        else iconMode.value = revision.packageIconSource ? "KEEP" : "ARCHIVE";
        iconUpload.value = "";
        service.value = revision?.serviceScript ?? "";
        beforeUpgrade.value = revision?.preUpgrade ?? "";
        afterUpgrade.value = revision?.postUpgrade ?? "";
        draft.value = undefined;
        error.value = "";
    },
    { immediate: true },
);

watch(
    [info, icon, iconMode, iconUpload, service, beforeUpgrade, afterUpgrade],
    () => {
        draft.value = undefined;
    },
);

const canSave = computed(
    () =>
        Boolean(service.value.trim()) &&
        (iconMode.value !== "UPLOAD" ||
            (!iconFileReading.value && Boolean(iconUpload.value))),
);

function selectIcon(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    iconUpload.value = "";
    error.value = "";
    if (!file) return;
    if (
        !["image/png", "image/jpeg"].includes(file.type) ||
        file.size > 256 * 1024
    ) {
        error.value = "请选择不超过 256 KiB 的 PNG 或 JPEG 图标。";
        input.value = "";
        return;
    }
    const reader = new FileReader();
    iconFileReading.value = true;
    reader.onload = () => {
        iconUpload.value = String(reader.result);
    };
    reader.onerror = () => {
        error.value = "无法读取图标文件。";
    };
    reader.onloadend = () => {
        iconFileReading.value = false;
    };
    reader.readAsDataURL(file);
}

function iconSettings(): PipelineDraft["packageIcon"] {
    switch (iconMode.value) {
        case "PAYLOAD":
            return undefined;
        case "UPLOAD":
            return { mode: "UPLOAD", upload: iconUpload.value.split(",")[1] };
        case "KEEP":
            return (
                props.revision && {
                    mode: "KEEP",
                    revisionId: props.revision.id,
                }
            );
        default:
            return { mode: iconMode.value };
    }
}

function generateService() {
    error.value = "";
    try {
        service.value = nativeServiceScript(command.value, dataDirectory.value);
    } catch (reason) {
        error.value = (reason as Error).message;
    }
}

async function saveDraft() {
    if (!canSave.value) return;
    busy.value = true;
    error.value = "";
    try {
        draft.value =
            (await createPipeline(props.projectId, {
                template: "package",
                stages: [],
                packageInfo: info.value,
                serviceScript: service.value,
                payloadIconPath:
                    iconMode.value === "PAYLOAD" ? icon.value : null,
                packageIcon: iconSettings(),
                preUpgrade: beforeUpgrade.value || null,
                postUpgrade: afterUpgrade.value || null,
            })) ?? undefined;
    } catch (reason) {
        error.value = (reason as Error).message;
    } finally {
        busy.value = false;
    }
}

async function approveDraft() {
    if (!draft.value) return;
    busy.value = true;
    error.value = "";
    try {
        const saved = await approvePipeline(props.projectId, draft.value.id);
        if (saved) emit("approved", saved);
    } catch (reason) {
        error.value = (reason as Error).message;
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <form class="package-profile" @submit.prevent="saveDraft">
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <fieldset :disabled="busy">
            <BuildPackageMetadataFields
                v-model="info"
                compact
                attribution
                :version-from-tag="versionFromTag"
            />
            <label>
                套件中心图标来源
                <select v-model="iconMode" :disabled="iconFileReading">
                    <option
                        v-if="
                            revision?.packageIconSource &&
                            !revision.payloadIconPath
                        "
                        value="KEEP"
                    >
                        保留当前修订的图标
                    </option>
                    <option value="ARCHIVE">归档内的 DSM 图标</option>
                    <option value="PROJECT">采用项目图标设置</option>
                    <option value="UPLOAD">上传图标</option>
                    <option value="PAYLOAD">应用文件中的图标路径</option>
                </select>
            </label>
            <small v-if="iconMode === 'ARCHIVE'">
                使用归档 dsm/
                目录中的两种尺寸图标。归档未提供时使用平台默认图标。
            </small>
            <label v-if="iconMode === 'PAYLOAD'">
                应用文件中的图标路径
                <input
                    v-model.trim="icon"
                    maxlength="512"
                    placeholder="例如 public/logo.png"
                    required
                />
            </label>
            <template v-if="iconMode === 'UPLOAD'">
                <label>
                    上传 SPK 图标
                    <input
                        type="file"
                        accept="image/png,image/jpeg"
                        :disabled="iconFileReading"
                        @change="selectIcon"
                    />
                </label>
                <img
                    v-if="iconUpload"
                    :src="iconUpload"
                    alt="套件图标预览"
                    width="64"
                    height="64"
                />
            </template>
            <details>
                <summary>启停与升级</summary>
                <label
                    >前台启动命令
                    <input
                        v-model="command"
                        maxlength="2048"
                        placeholder="./bin/start"
                    />
                </label>
                <label
                    >持久化子目录（可选）
                    <input
                        v-model.trim="dataDirectory"
                        maxlength="256"
                        placeholder="data"
                    />
                </label>
                <button
                    type="button"
                    class="secondary"
                    @click="generateService"
                >
                    生成启停脚本
                </button>
                <label
                    >DSM 启停脚本
                    <textarea v-model="service" rows="5" maxlength="16384" />
                </label>
                <label
                    >升级前脚本（可选）
                    <textarea
                        v-model="beforeUpgrade"
                        rows="3"
                        maxlength="16384"
                    />
                </label>
                <label
                    >升级后脚本（可选）
                    <textarea
                        v-model="afterUpgrade"
                        rows="3"
                        maxlength="16384"
                    />
                </label>
            </details>
            <details>
                <summary>预览 INFO</summary>
                <pre>{{ info }}</pre>
            </details>
            <button type="submit" :disabled="!canSave">保存打包草稿</button>
            <button
                v-if="draft"
                type="button"
                class="secondary"
                @click="approveDraft"
            >
                审批并应用到节点
            </button>
        </fieldset>
    </form>
</template>

<style scoped>
.package-profile > fieldset {
    display: grid;
    gap: 12px;
    border: 0;
    padding: 0;
    margin: 0;
    min-width: 0;
}
.package-profile label {
    display: grid;
    gap: 5px;
    margin-block: 6px;
}
.package-profile pre {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
