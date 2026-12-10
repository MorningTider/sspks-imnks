<script setup lang="ts">
import { onMounted, ref } from "vue";
import { request } from "../api/request";

interface GitFetchSettings {
    timeoutSeconds: number;
    lowSpeedSeconds: number;
    maxAttempts: number;
    archiveFallback: boolean;
    archiveTimeoutSeconds: number;
}

const endpoint = "/api/admin/platform/settings/git-fetch";
const policy = ref<GitFetchSettings | null>(null);
const busy = ref(false);
const error = ref("");
const saved = ref(false);

async function load() {
    busy.value = true;
    error.value = "";
    try {
        policy.value = await request<GitFetchSettings>(endpoint);
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "读取失败";
    } finally {
        busy.value = false;
    }
}

async function save() {
    if (!policy.value || busy.value) return;
    error.value = "";
    saved.value = false;
    if (
        policy.value.archiveFallback &&
        policy.value.timeoutSeconds + policy.value.archiveTimeoutSeconds > 1020
    ) {
        error.value = "Git 和归档下载时限合计最多 1020 秒。";
        return;
    }
    busy.value = true;
    try {
        await request(endpoint, {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(policy.value),
        });
        saved.value = true;
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "保存失败";
    } finally {
        busy.value = false;
    }
}
onMounted(load);
</script>

<template>
    <section class="card">
        <h2>Git 源码拉取</h2>
        <p>
            配置在 Worker 下次领取任务时生效。公开仓库直连时，所有尝试共享 Git
            总时限。
        </p>
        <form
            v-if="policy"
            class="admin-list-filters"
            @submit.prevent="save"
            @input="saved = false"
        >
            <label
                >Git 总时限（秒）<input
                    v-model.number="policy.timeoutSeconds"
                    type="number"
                    min="1"
                    max="900"
                    required
            /></label>
            <label
                >低速等待（秒）<input
                    v-model.number="policy.lowSpeedSeconds"
                    type="number"
                    min="1"
                    :max="policy.timeoutSeconds"
                    required
            /></label>
            <label
                >最大尝试次数<input
                    v-model.number="policy.maxAttempts"
                    type="number"
                    min="1"
                    max="5"
                    required
            /></label>
            <label
                ><input
                    v-model="policy.archiveFallback"
                    type="checkbox"
                />允许公开 GitHub 仓库回退到官方源码归档（需要 Git
                提交的构建除外）</label
            >
            <label
                >归档下载时限（秒）<input
                    v-model.number="policy.archiveTimeoutSeconds"
                    type="number"
                    min="1"
                    max="900"
                    :disabled="!policy.archiveFallback"
                    required
            /></label>
            <button type="submit" :disabled="busy">保存拉取设置</button>
        </form>
        <p v-else-if="busy" role="status">正在读取拉取设置…</p>
        <button v-else type="button" class="secondary" @click="load">
            重新读取
        </button>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-if="saved" role="status">已保存拉取设置。</p>
    </section>
</template>
