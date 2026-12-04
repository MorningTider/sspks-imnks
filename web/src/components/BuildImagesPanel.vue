<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    listBuildImages,
    prepareBuildImage,
    type BuildImage,
    type BuildImageSettings,
} from "../api/buildImages";

const settings = ref<BuildImageSettings>();
const image = ref("");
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
    REGISTRY_AUTH: "仓库拒绝访问，请检查构建节点的仓库凭证。",
    PULL_FAILED: "镜像下载失败，请检查仓库连接与摘要。",
    PULL_TIMEOUT: "镜像仓库操作超时。",
    WRONG_PLATFORM: "镜像不是 linux/amd64。",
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

async function enqueue(reference: string) {
    if (loading.value || saving.value || !reference.trim()) return;
    saving.value = true;
    error.value = "";
    try {
        const task = await prepareBuildImage(reference.trim());
        if (task && settings.value) {
            const otherImages = settings.value.images.filter(
                (entry) => entry.id !== task.id,
            );
            settings.value.images = [task, ...otherImages].slice(0, 50);
        }
        if (reference === image.value) image.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法准备镜像。";
    } finally {
        saving.value = false;
    }
}

function submit() {
    return enqueue(image.value);
}

onMounted(refresh);
watch(pending, (active, _, onCleanup) => {
    if (!active) return;
    const timer = window.setInterval(() => void refresh(), 5000);
    onCleanup(() => window.clearInterval(timer));
});
</script>

<template>
    <section class="card" aria-label="构建镜像缓存">
        <div class="section-head">
            <h2>构建镜像缓存</h2>
            <button
                type="button"
                class="secondary"
                :disabled="loading || saving"
                @click="refresh"
            >
                刷新
            </button>
        </div>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="loading && !settings" role="status">正在读取镜像缓存…</p>
        <template v-if="settings">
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
                                {{ new Date(entry.updatedAt).toLocaleString() }}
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
                                    @click="enqueue(entry.image)"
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
