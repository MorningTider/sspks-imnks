<script setup lang="ts">
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    computed,
    onActivated,
    onDeactivated,
    onMounted,
    ref,
    useTemplateRef,
} from "vue";
import {
    importBuildImage,
    listBuildImages,
    prepareBuildImage,
    type BuildImage,
    type BuildImageSettings,
} from "../api/buildImages";

import BuildEnvironmentStatus from "./BuildEnvironmentStatus.vue";

const settings = ref<BuildImageSettings>();
const image = ref("");
const targetPlatform = ref("linux/amd64");
const offlineImage = ref("");
const archiveInput = useTemplateRef<HTMLInputElement>("archiveInput");
const loading = ref(false);
const saving = ref(false);
const error = ref("");
const pending = computed(() =>
    settings.value?.images.some(
        (entry) => entry.state === "QUEUED" || entry.state === "RUNNING",
    ),
);
const states: Record<BuildImage["state"], string> = {
    QUEUED: "排队中",
    RUNNING: "正在准备",
    SUCCEEDED: "已缓存",
    FAILED: "失败",
};
const failures: Record<string, string> = {
    MIRROR_UNAVAILABLE:
        "执行节点未授权所选镜像源，请核对网络出口与 Worker 配置。",
    REGISTRY_AUTH: "仓库拒绝访问，请检查构建节点的仓库凭证。",
    REGISTRY_UNAVAILABLE: "镜像仓库暂时无法访问或请求受限，请稍后重试。",
    PULL_FAILED: "镜像下载失败，请检查仓库连接与摘要。",
    PULL_TIMEOUT: "镜像准备超时。",
    ARCHIVE_MISSING: "执行节点找不到镜像归档。",
    ARCHIVE_INVALID: "归档与镜像 ID 或镜像层摘要不一致。",
    ARCHIVE_SPACE: "执行节点磁盘空间不足。",
    LOAD_FAILED: "Docker 无法导入已校验的镜像。",
    WRONG_PLATFORM: "镜像架构与所选目标不一致。",
    VERIFY_FAILED: "无法核对本地镜像标识。",
    WORKER_ERROR: "执行端未能完成检查。",
    REGISTRY_DISABLED: "该镜像仓库已停用。",
    TIMED_OUT: "等待执行端回传超时。",
};

async function refresh() {
    if (loading.value || saving.value) return;
    loading.value = true;
    error.value = "";
    try {
        settings.value = (await listBuildImages()) ?? undefined;
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取镜像缓存。";
    } finally {
        loading.value = false;
    }
}

async function enqueue(reference: string, platform = targetPlatform.value) {
    if (loading.value || saving.value || !reference.trim()) return;
    saving.value = true;
    error.value = "";
    try {
        const task = await prepareBuildImage(reference.trim(), platform);
        if (task) showTask(task);
        if (reference === image.value) image.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法准备镜像。";
    } finally {
        saving.value = false;
    }
}

function showTask(task: BuildImage) {
    if (!settings.value) return;
    const otherImages = settings.value.images.filter(
        (entry) => entry.id !== task.id,
    );
    settings.value.images = [task, ...otherImages].slice(0, 50);
}

async function uploadArchive() {
    const file = archiveInput.value?.files?.[0];
    if (
        !settings.value?.offlineEnabled ||
        loading.value ||
        saving.value ||
        !file
    )
        return;
    error.value = "";
    if (file.size > settings.value.maxArchiveBytes) {
        error.value = "镜像归档超过上传上限。";
        return;
    }
    saving.value = true;
    try {
        const task = await importBuildImage(
            file,
            offlineImage.value,
            targetPlatform.value,
        );
        if (!task) return;
        showTask(task);
        offlineImage.value = "";
        if (archiveInput.value) archiveInput.value.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法上传镜像归档。";
    } finally {
        saving.value = false;
    }
}

function submit() {
    return enqueue(image.value);
}

const visible = ref(true);
onMounted(refresh);
onDeactivated(() => {
    visible.value = false;
});
onActivated(() => {
    if (!visible.value) void refresh();
    visible.value = true;
});
const interval = useRefreshInterval("build-images", 5);
const environment =
    useTemplateRef<InstanceType<typeof BuildEnvironmentStatus>>("environment");
function reload() {
    void environment.value?.refresh();
    void refresh();
}
usePolling(
    computed(() => (visible.value && pending.value ? interval.value : 0)),
    refresh,
);
</script>

<template>
    <section class="card" aria-label="构建镜像缓存">
        <div class="section-head">
            <h2>构建镜像缓存</h2>
            <RefreshInterval v-model="interval" />
            <button
                type="button"
                class="secondary"
                :disabled="loading || saving"
                @click="reload"
            >
                刷新
            </button>
        </div>
        <BuildEnvironmentStatus
            ref="environment"
            :refresh-seconds="interval"
            :active="visible"
        />
        <p class="muted">
            可按版本和架构分别准备多个镜像。准备成功后，可在「环境预设」填写完整镜像
            ID，或到「项目构建环境 → 项目环境适配」点「查看预热镜像」加入候选。
        </p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="loading && !settings" role="status">正在读取镜像缓存…</p>
        <template v-if="settings">
            <label v-if="settings.registries.length || settings.offlineEnabled">
                镜像目标平台
                <select v-model="targetPlatform" :disabled="saving || loading">
                    <option value="linux/amd64">x86_64 · linux/amd64</option>
                    <option value="linux/arm64">ARM64 · linux/arm64</option>
                </select>
            </label>
            <template v-if="settings.registries.length">
                <p>已启用仓库 {{ settings.registries.join("、") }}</p>
                <form class="image-form" @submit.prevent="submit">
                    <label>
                        固定摘要镜像
                        <input
                            v-model="image"
                            placeholder="仓库/镜像@sha256:完整摘要"
                            required
                            maxlength="512"
                            spellcheck="false"
                        />
                    </label>
                    <button type="submit" :disabled="saving || loading">
                        准备镜像
                    </button>
                </form>
            </template>
            <p v-else>部署尚未启用镜像仓库。</p>
            <div v-if="settings.offlineEnabled" class="image-archive">
                <h3>导入离线镜像</h3>
                <form class="image-form" @submit.prevent="uploadArchive">
                    <label>
                        Docker 归档（未压缩 tar，最大
                        {{ Math.floor(settings.maxArchiveBytes / 1048576) }}
                        MiB）
                        <input
                            ref="archiveInput"
                            type="file"
                            accept=".tar,application/x-tar"
                            required
                        />
                    </label>
                    <label>
                        完整镜像 ID
                        <input
                            v-model.trim="offlineImage"
                            pattern="sha256:[a-f0-9]{64}"
                            maxlength="71"
                            placeholder="sha256:完整镜像 ID"
                            required
                            spellcheck="false"
                        />
                    </label>
                    <button type="submit" :disabled="saving || loading">
                        导入镜像
                    </button>
                </form>
            </div>
            <div v-if="settings.images.length" class="image-list">
                <table>
                    <thead>
                        <tr>
                            <th scope="col">镜像</th>
                            <th scope="col">结果</th>
                            <th scope="col">更新时间</th>
                            <th scope="col">操作</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="entry in settings.images" :key="entry.id">
                            <th scope="row">
                                <small>{{ entry.targetPlatform }}</small>
                                <code>{{ entry.image }}</code>
                            </th>
                            <td>
                                {{ states[entry.state] }}
                                <small v-if="entry.failure">
                                    {{ failures[entry.failure] }}
                                </small>
                                <small v-if="entry.actualImageId">
                                    <code :title="entry.actualImageId">
                                        {{ entry.actualImageId.slice(0, 19) }}
                                    </code>
                                </small>
                            </td>
                            <td>
                                <PlatformDateTime :value="entry.updatedAt" />
                            </td>
                            <td>
                                <button
                                    v-if="
                                        entry.state === 'FAILED' ||
                                        entry.state === 'SUCCEEDED'
                                    "
                                    type="button"
                                    class="secondary"
                                    :disabled="saving || loading"
                                    @click="
                                        enqueue(
                                            entry.image,
                                            entry.targetPlatform,
                                        )
                                    "
                                >
                                    重新准备
                                </button>
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
        </template>
    </section>
</template>

<style scoped>
.image-form {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 0.75rem;
    align-items: end;
}

.image-archive .image-form {
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
}
@media (max-width: 760px) {
    .image-archive .image-form {
        grid-template-columns: 1fr;
    }
}
.image-list {
    margin-top: 1rem;
    overflow-x: auto;
}

.image-list th,
.image-list td {
    text-align: left;
    vertical-align: top;
}

.image-list code {
    overflow-wrap: anywhere;
}

.image-list small {
    display: block;
}

@media (max-width: 600px) {
    .image-form {
        grid-template-columns: 1fr;
    }
}
</style>
