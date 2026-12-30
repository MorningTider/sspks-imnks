<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
    getAdminArtifact,
    getAdminPackageVersions,
    uploadSpk,
    type AdminArtifact,
} from "../api/adminPackages";
import { requestErrorCode } from "../api/request";

defineProps<{ disabled?: boolean }>();
const emit = defineEmits<{ ready: [value: boolean] }>();
const id = defineModel<string>({ required: true });
const selected = ref<AdminArtifact>();
const versions = ref<AdminArtifact[]>();
const packageId = ref("");
const loading = ref(false);
const busy = ref(false);
const error = ref("");
const selectionError = ref("");
const missing = ref(false);
const versionId = computed({
    get: () =>
        versions.value?.some((item) => item.id === id.value) ? id.value : "",
    set: (value: string) => {
        id.value = value;
    },
});

watch(
    () =>
        Boolean(
            selected.value && selected.value.id === id.value && !busy.value,
        ),
    (ready) => emit("ready", ready),
    { immediate: true },
);

watch(packageId, () => {
    versions.value = undefined;
    error.value = "";
});

let inspection = 0;
watch(id, inspectArtifact, { immediate: true });

async function inspectArtifact(value: string) {
    const current = ++inspection;
    selected.value = undefined;
    missing.value = false;
    selectionError.value = "";
    loading.value = Boolean(value);
    if (!value) return;
    try {
        const artifact = await getAdminArtifact(value);
        if (current !== inspection) return;
        if (artifact) selected.value = artifact;
        else missing.value = true;
    } catch (failure) {
        if (current !== inspection) return;
        if (requestErrorCode(failure) === "0010003") missing.value = true;
        else
            selectionError.value =
                failure instanceof Error ? failure.message : "无法读取安装包";
    } finally {
        if (current === inspection) loading.value = false;
    }
}

function retry() {
    return inspectArtifact(id.value);
}

async function perform(operation: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await operation();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取安装包";
    } finally {
        busy.value = false;
    }
}

function upload(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = "";
    if (!file) return;
    return perform(async () => {
        const artifact = await uploadSpk(file);
        if (!artifact) throw new Error("上传后未取得安装包信息，请重新选择。");
        id.value = artifact.id;
        versions.value = undefined;
        packageId.value = "";
    });
}

function findVersions() {
    if (!packageId.value) return;
    return perform(async () => {
        versions.value = undefined;
        versions.value = (await getAdminPackageVersions(packageId.value)) ?? [];
    });
}
</script>

<template>
    <fieldset class="spk-input" :disabled="disabled || busy || loading">
        <legend>安装包输入</legend>
        <div v-if="selected" class="spk-selection" role="status">
            <strong>已选安装包</strong>
            {{ selected.package_id }} · {{ selected.version }} ·
            {{ selected.arch }}
            <code>SHA-256 {{ selected.sha256 }}</code>
        </div>
        <p v-else-if="missing" class="spk-warning" role="alert">
            原安装包已不存在。请重新选择已有版本或上传 SPK。
        </p>
        <div v-else-if="selectionError" class="error" role="alert">
            {{ selectionError }}
            <button type="button" class="secondary" @click="retry">
                重新读取
            </button>
        </div>
        <div class="spk-lookup">
            <label>
                已有套件标识
                <input
                    v-model.trim="packageId"
                    placeholder="填写套件 ID"
                    @keydown.enter.prevent="findVersions"
                />
            </label>
            <button
                type="button"
                class="secondary"
                :disabled="!packageId"
                @click="findVersions"
            >
                查找已有版本
            </button>
        </div>
        <label v-if="versions?.length">
            版本与架构
            <select v-model="versionId">
                <option value="">选择安装包</option>
                <option
                    v-for="item in versions"
                    :key="item.id"
                    :value="item.id"
                >
                    {{ item.version }} · {{ item.arch }}
                </option>
            </select>
        </label>
        <p v-else-if="versions" role="status">没有找到这个套件的版本。</p>
        <label class="spk-upload">
            或上传 SPK
            <input type="file" accept=".spk" @change="upload" />
        </label>
        <p v-if="loading || busy" role="status">正在处理安装包…</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
    </fieldset>
</template>

<style scoped>
.spk-input,
.spk-input label {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    min-width: 0;
    gap: 6px;
    font-size: 14px;
}
.spk-input {
    gap: 14px;
    margin: 0;
    padding: 14px;
    border: 1px solid var(--admin-border, #c8d9da);
    border-radius: 8px;
    overflow-wrap: anywhere;
}
.spk-input legend {
    padding-inline: 5px;
    font-weight: 650;
}
.spk-input p {
    margin: 0;
}
.spk-input input[type="file"] {
    width: 100%;
    min-width: 0;
}
.spk-warning,
.spk-selection {
    border-radius: 6px;
    line-height: 1.55;
    padding: 10px 12px;
    color: #17554e;
    background: #eef7f5;
}
.spk-selection code {
    display: block;
    font-size: 12px;
}
.spk-warning {
    background: #fff6e6;
    color: #804509;
}
.spk-lookup {
    display: flex;
    align-items: end;
    flex-wrap: wrap;
    gap: 10px;
}
.spk-lookup label {
    flex: 1 1 14rem;
}
.spk-upload {
    padding-top: 12px;
    border-top: 1px solid var(--admin-border, #c8d9da);
}
</style>
