<script setup lang="ts">
import { computed, ref } from "vue";
import { submitDraft, type SpaceProject } from "../api/memberSpace";
import type { LibraryFormat } from "../api/workflowLibrary";
import { readLibraryFile } from "../utils/workflowLibrary";
import { authorizationDenied } from "../api/request";

const props = defineProps<{ project: SpaceProject; locked: boolean }>();
const emit = defineEmits<{
    pending: [busy: boolean];
    submitted: [id: string];
    revoked: [];
}>();
const content = ref("");
const format = ref<LibraryFormat>("JSON");
const busy = ref(false);
const problem = ref("");
const size = computed(() => new TextEncoder().encode(content.value).byteLength);
const ready = computed(
    () =>
        !!content.value.trim() &&
        size.value <= 256 * 1024 &&
        !props.locked &&
        !busy.value,
);
function start() {
    busy.value = true;
    emit("pending", true);
    problem.value = "";
}
function finish() {
    busy.value = false;
    emit("pending", false);
}
async function select(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = "";
    if (!file || busy.value || props.locked) return;
    start();
    content.value = "";
    try {
        const doc = await readLibraryFile(file);
        content.value = doc.content;
        format.value = doc.format;
    } catch (e) {
        problem.value = e instanceof Error ? e.message : "不能读取文件。";
    } finally {
        finish();
    }
}
async function submit() {
    if (!ready.value || !["DEVELOPER", "ADMIN"].includes(props.project.role))
        return;
    start();
    let draftId = "";
    try {
        const result = await submitDraft(props.project, {
            format: format.value,
            content: content.value,
        });
        if (!result || result.projectId !== props.project.projectId)
            throw new Error("未能核对提交结果，请刷新。");
        draftId = result.id;
        content.value = "";
    } catch (e) {
        if (authorizationDenied(e)) emit("revoked");
        problem.value = e instanceof Error ? e.message : "提交失败，请刷新。";
    } finally {
        finish();
    }
    if (draftId) emit("submitted", draftId);
}
</script>
<template>
    <details class="card submission">
        <summary>提交配置草稿</summary>
        <p>
            填写平台导出的 JSON 或 YAML 配置，最大 256
            KiB。请先移除凭证、令牌和其他敏感信息。提交仅供审核，不会运行或改动现有流水线。
        </p>
        <form @submit.prevent="submit">
            <fieldset :disabled="busy || locked">
                <div class="inputs">
                    <label
                        >选择本地文件<input
                            type="file"
                            accept=".json,.yml,.yaml"
                            @change="select"
                    /></label>
                    <label
                        >配置格式<select v-model="format">
                            <option>JSON</option>
                            <option>YAML</option>
                        </select></label
                    >
                </div>
                <label
                    >配置内容<textarea
                        rows="9"
                        required
                        autocomplete="off"
                        spellcheck="false"
                        v-model="content"
                    ></textarea>
                </label>
                <p v-if="size > 256 * 1024" class="error" role="alert">
                    配置内容超过 256 KiB。
                </p>
                <p v-if="problem" class="error" role="alert">{{ problem }}</p>
                <button type="submit" :disabled="!ready">提交审核</button>
            </fieldset>
        </form>
    </details>
</template>
<style scoped>
.submission summary {
    font-weight: 700;
    color: #0b675f;
    cursor: pointer;
}
fieldset {
    border: 0;
    min-width: 0;
    padding: 0;
    margin: 0;
}
label {
    display: grid;
    gap: 6px;
    margin-bottom: 12px;
    min-width: 0;
}
input,
select,
textarea {
    min-width: 0;
    max-width: 100%;
}
textarea {
    font-family: monospace;
}
.inputs {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(220px, 100%), 1fr));
    gap: 12px;
}
</style>
