<script setup>
import { ref } from "vue";
import { request } from "../api/request";
import { stateLabel } from "../api/artifactState";

const selected = ref([]);
const uploadResults = ref([]);
const fileInput = ref(null);
const busy = ref(false);

async function run(work) {
    if (busy.value) return;
    busy.value = true;
    try {
        await work();
    } finally {
        busy.value = false;
    }
}

function choose(event) {
    selected.value = Array.from(event.target.files);
    uploadResults.value = [];
}

function upload() {
    return run(async () => {
        const batch = selected.value;
        if (!batch.length) return;

        uploadResults.value = [];
        const retry = [];
        for (const file of batch) {
            try {
                const form = new FormData();
                form.append("file", file);
                const artifact = await request("/api/admin/packages", {
                    method: "POST",
                    body: form,
                });
                uploadResults.value.push({
                    name: file.name,
                    outcome: stateLabel(artifact.state),
                    success: true,
                });
            } catch (failure) {
                retry.push(file);
                uploadResults.value.push({
                    name: file.name,
                    outcome:
                        failure instanceof Error ? failure.message : "上传失败",
                    success: false,
                });
            }
        }
        selected.value = retry;
        if (fileInput.value) fileInput.value.value = "";
    });
}
</script>

<template>
    <section class="card uploader">
        <div>
            <h2>上传安装包</h2>
            <p>读取版本和架构，校验通过后保存为草稿。</p>
        </div>
        <input
            ref="fileInput"
            type="file"
            accept=".spk"
            multiple
            aria-label="选择一个或多个 SPK 文件"
            :disabled="busy"
            @change="choose"
        />
        <button
            type="button"
            @click="upload"
            :disabled="busy || !selected.length"
        >
            {{ busy ? "处理中…" : `上传并检查（${selected.length}）` }}
        </button>
    </section>
    <section
        v-if="uploadResults.length"
        class="card"
        aria-labelledby="upload-results"
    >
        <h2 id="upload-results">本批上传结果</h2>
        <ul aria-live="polite">
            <li v-for="(result, index) in uploadResults" :key="index">
                {{ result.name }} · {{ result.success ? "通过" : "失败" }} ·
                {{ result.outcome }}
            </li>
        </ul>
        <p v-if="!busy && selected.length">
            可重新提交失败的文件，或选择其他 SPK。
        </p>
    </section>
</template>
