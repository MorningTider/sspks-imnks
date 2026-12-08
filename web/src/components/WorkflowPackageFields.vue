<script setup lang="ts">
import { ref, watch } from "vue";
import {
    approvePipeline,
    createPipeline,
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
        service.value = revision?.serviceScript ?? "";
        beforeUpgrade.value = revision?.preUpgrade ?? "";
        afterUpgrade.value = revision?.postUpgrade ?? "";
        draft.value = undefined;
        error.value = "";
    },
    { immediate: true },
);

watch([info, icon, service, beforeUpgrade, afterUpgrade], () => {
    draft.value = undefined;
});

function generateService() {
    error.value = "";
    try {
        service.value = nativeServiceScript(command.value, dataDirectory.value);
    } catch (reason) {
        error.value = (reason as Error).message;
    }
}

async function saveDraft() {
    busy.value = true;
    error.value = "";
    try {
        draft.value =
            (await createPipeline(props.projectId, {
                template: "package",
                stages: [],
                packageInfo: info.value,
                serviceScript: service.value,
                payloadIconPath: icon.value || null,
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
                :version-from-tag="versionFromTag"
            />
            <label
                >应用归档中的图标（可选）
                <input
                    v-model.trim="icon"
                    maxlength="512"
                    placeholder="例如 public/logo.png"
                />
            </label>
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
            <button type="submit" :disabled="!service.trim()">
                保存打包草稿
            </button>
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
