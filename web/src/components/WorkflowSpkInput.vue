<script setup lang="ts">
import { ref, watch } from "vue";
import {
    getAdminArtifact,
    getAdminPackageVersions,
    uploadSpk,
    type AdminArtifact,
} from "../api/adminPackages";

const id = defineModel<string>({ required: true });
const selected = ref<AdminArtifact>();
const versions = ref<AdminArtifact[]>();
const packageId = ref("");
const busy = ref(false);
const error = ref("");

watch(
    id,
    async (value, _, onCleanup) => {
        let current = true;
        onCleanup(() => {
            current = false;
        });
        selected.value = undefined;
        if (!value) return;
        try {
            const artifact = await getAdminArtifact(value);
            if (current) selected.value = artifact ?? undefined;
        } catch (failure) {
            if (current)
                error.value =
                    failure instanceof Error
                        ? failure.message
                        : "无法读取安装包";
        }
    },
    { immediate: true },
);

async function perform(operation: () => Promise<void>) {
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
        if (artifact) id.value = artifact.id;
    });
}

function findVersions() {
    return perform(async () => {
        versions.value = undefined;
        versions.value = (await getAdminPackageVersions(packageId.value)) ?? [];
    });
}
</script>

<template>
    <fieldset :disabled="busy">
        <legend>安装包输入</legend>
        <label
            >上传 SPK <input type="file" accept=".spk" @change="upload"
        /></label>
        <label
            >已有套件标识
            <input v-model.trim="packageId" placeholder="例如 MoviePilot"
        /></label>
        <button
            type="button"
            class="secondary"
            :disabled="!packageId"
            @click="findVersions"
        >
            查找已有版本
        </button>
        <label v-if="versions?.length">
            版本与架构
            <select v-model="id">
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
        <p v-else-if="versions">没有找到这个套件的版本。</p>
        <p v-if="busy" role="status">正在处理安装包…</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <div v-if="selected">
            <p>
                {{ selected.package_id }} · {{ selected.version }} ·
                {{ selected.arch }}
            </p>
            <code>{{ selected.sha256 }}</code>
        </div>
    </fieldset>
</template>
