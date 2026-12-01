<script setup lang="ts">
import { ref } from "vue";
import { request } from "../api/request";

interface Candidate {
    source: string;
    ref: string | null;
    commitSha: string | null;
}

const repository = ref("");
const source = ref("RELEASE");
const gitRef = ref("");
const fallbackBranch = ref("");
const candidate = ref<Candidate | null>(null);
const busy = ref(false);
const error = ref("");

async function preview() {
    const params = new URLSearchParams({
        repository: repository.value.trim(),
        source: source.value,
        ref: source.value === "RELEASE" ? "" : gitRef.value.trim(),
        fallbackBranch:
            source.value === "FALLBACK" ? fallbackBranch.value.trim() : "",
    });
    candidate.value = null;
    error.value = "";
    busy.value = true;
    try {
        candidate.value = await request<Candidate>(
            "/api/admin/upstream/preview?" + params.toString(),
        );
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "查询失败";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <section class="card">
        <h2>上游版本预览</h2>
        <form class="preview-form" @submit.prevent="preview">
            <label>
                GitHub 仓库
                <input
                    v-model="repository"
                    required
                    type="url"
                    placeholder="https://github.com/owner/repository"
                />
            </label>
            <label>
                版本来源
                <select v-model="source">
                    <option value="RELEASE">正式 Release</option>
                    <option value="TAG">指定 Tag</option>
                    <option value="BRANCH">指定分支</option>
                    <option value="FALLBACK">Release → Tag → 分支</option>
                </select>
            </label>
            <label v-if="source !== 'RELEASE'">
                {{ source === "BRANCH" ? "分支名称" : "Tag 名称" }}
                <input
                    v-model="gitRef"
                    :required="source !== 'FALLBACK' || !fallbackBranch.trim()"
                    maxlength="255"
                />
            </label>
            <label v-if="source === 'FALLBACK'">
                回退分支
                <input
                    v-model="fallbackBranch"
                    :required="!gitRef.trim()"
                    maxlength="255"
                />
            </label>
            <button type="submit" :disabled="busy">
                {{ busy ? "查询中…" : "预览版本" }}
            </button>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="candidate" role="status">
            <template v-if="candidate.commitSha">
                {{ candidate.ref }} · <code>{{ candidate.commitSha }}</code>
            </template>
            <template v-else>所选来源暂无匹配版本。</template>
        </p>
    </section>
</template>

<style scoped>
.preview-form {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
}
.preview-form label {
    display: grid;
    gap: 6px;
}
.preview-form label:first-child {
    flex: 1 1 260px;
}
.preview-form input,
.preview-form select {
    padding: 9px;
    border: 1px solid #ccd8df;
    border-radius: 6px;
    font: inherit;
}
code {
    overflow-wrap: anywhere;
}
</style>
