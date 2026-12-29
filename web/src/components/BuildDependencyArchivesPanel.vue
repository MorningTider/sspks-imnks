<script setup lang="ts">
import PlatformDateTime from "./PlatformDateTime.vue";
import { onActivated, onMounted, ref, useTemplateRef } from "vue";
import {
    fetchBuildDependencyArchive,
    importBuildDependencyArchive,
    listBuildDependencyArchives,
    type BuildDependencyArchiveSettings,
} from "../api/buildDependencyArchives";

const settings = ref<BuildDependencyArchiveSettings | null>(null);
const uploadPicker = useTemplateRef<HTMLInputElement>("uploadPicker");
const digest = ref("");
const mirrorUrl = ref("");
const mirrorDigest = ref("");
const message = ref("");
const error = ref("");
const loading = ref(false);
const uploading = ref(false);
const fetching = ref(false);

const size = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });

async function refresh() {
    loading.value = true;
    try {
        settings.value = await listBuildDependencyArchives();
    } catch (failure) {
        error.value = (failure as Error).message;
    } finally {
        loading.value = false;
    }
}

async function upload() {
    const file = uploadPicker.value?.files?.[0];
    if (!settings.value?.enabled || uploading.value || fetching.value || !file)
        return;
    message.value = "";
    error.value = "";
    if (file.size > settings.value.maxUploadBytes) {
        error.value = "文件超过依赖归档上传上限。";
        return;
    }
    uploading.value = true;
    try {
        const archive = await importBuildDependencyArchive(file, digest.value);
        if (!archive) return;
        message.value = "依赖归档已导入，可在流水线步骤填写该 SHA-256。";
        if (uploadPicker.value) uploadPicker.value.value = "";
        digest.value = "";
        await refresh();
    } catch (failure) {
        error.value = (failure as Error).message;
    } finally {
        uploading.value = false;
    }
}

async function fetchMirror() {
    if (!settings.value?.mirrors.length || uploading.value || fetching.value)
        return;
    message.value = "";
    error.value = "";
    fetching.value = true;
    try {
        const archive = await fetchBuildDependencyArchive(
            mirrorUrl.value,
            mirrorDigest.value,
        );
        if (!archive) return;
        message.value = "镜像归档已校验并保存，可在流水线步骤填写该 SHA-256。";
        mirrorUrl.value = "";
        mirrorDigest.value = "";
        await refresh();
    } catch (failure) {
        error.value = (failure as Error).message;
    } finally {
        fetching.value = false;
    }
}

async function copyDigest(sha256: string) {
    error.value = "";
    try {
        await navigator.clipboard.writeText(sha256);
        message.value = "已复制 SHA-256。";
    } catch {
        error.value = "复制未成功，可选中摘要手动复制。";
    }
}

function refreshList() {
    error.value = "";
    void refresh();
}

onMounted(refresh);
onActivated(() => {
    if (settings.value && !loading.value && !uploading.value && !fetching.value)
        void refresh();
});
</script>

<template>
    <section class="card panel">
        <h2>构建依赖归档</h2>
        <p v-if="error" role="alert">{{ error }}</p>
        <p v-if="message" role="status">{{ message }}</p>
        <p v-if="loading && !settings" role="status">正在读取依赖归档…</p>
        <p v-else-if="settings && !settings.enabled">
            当前部署尚未启用依赖归档导入。
        </p>
        <button v-else-if="!settings" type="button" @click="refreshList">
            重新加载
        </button>
        <template v-else-if="settings">
            <form class="form-grid" @submit.prevent="upload">
                <label>
                    依赖归档（tar.gz，最大
                    {{ size.format(settings.maxUploadBytes / 1048576) }} MiB）
                    <input
                        ref="uploadPicker"
                        type="file"
                        accept=".tar.gz,.tgz"
                        required
                        :disabled="uploading || fetching"
                    />
                </label>
                <label>
                    预期 SHA-256（可选）
                    <input
                        v-model.trim="digest"
                        type="text"
                        maxlength="64"
                        pattern="[0-9a-f]{64}"
                        :disabled="uploading || fetching"
                    />
                </label>
                <div>
                    <button type="submit" :disabled="uploading || fetching">
                        {{ uploading ? "正在上传并校验…" : "导入归档" }}
                    </button>
                </div>
            </form>
            <div v-if="settings.mirrors.length">
                <h3>从 HTTPS 镜像预取</h3>
                <p v-if="settings.proxyEnabled">通过已配置的代理连接镜像。</p>
                <ul>
                    <li v-for="mirror in settings.mirrors" :key="mirror.origin">
                        <code>{{ mirror.origin }}</code>
                        <span v-if="mirror.authenticated">（已配置认证）</span>
                    </li>
                </ul>
                <form class="form-grid" @submit.prevent="fetchMirror">
                    <label>
                        归档 URL
                        <input
                            v-model.trim="mirrorUrl"
                            type="url"
                            maxlength="2048"
                            required
                            :disabled="fetching || uploading"
                        />
                    </label>
                    <label>
                        预期 SHA-256
                        <input
                            v-model.trim="mirrorDigest"
                            type="text"
                            maxlength="64"
                            pattern="[0-9a-f]{64}"
                            required
                            :disabled="fetching || uploading"
                        />
                    </label>
                    <div>
                        <button type="submit" :disabled="fetching || uploading">
                            {{ fetching ? "正在获取并校验…" : "预取归档" }}
                        </button>
                    </div>
                </form>
            </div>
            <p v-if="!settings.archives.length">暂无已导入归档。</p>
            <table v-else class="dependency-archives">
                <thead>
                    <tr>
                        <th scope="col">SHA-256</th>
                        <th scope="col">大小</th>
                        <th scope="col">导入时间</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="archive in settings.archives"
                        :key="archive.sha256"
                    >
                        <td>
                            <code>{{ archive.sha256 }}</code>
                        </td>
                        <td>{{ size.format(archive.size / 1024) }} KiB</td>
                        <td>
                            <PlatformDateTime :value="archive.importedAt" />
                        </td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                @click="copyDigest(archive.sha256)"
                            >
                                复制摘要
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </template>
    </section>
</template>

<style scoped>
.dependency-archives {
    width: 100%;
    text-align: left;
}
.dependency-archives :is(th, td) {
    padding: 0.5rem;
}
.dependency-archives code {
    overflow-wrap: anywhere;
}
</style>
