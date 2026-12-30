<script setup lang="ts">
import { onMounted, ref } from "vue";
import {
    getOrigins,
    sourceLabel,
    sourceLabels,
    type OriginHistory,
} from "../api/spkSources";
import { formatDateTime } from "../utils/dateTime";

const props = defineProps<{ artifactId: string }>();
const data = ref<OriginHistory>();
const error = ref("");
const triggers: Record<string, string> = {
    MANUAL: "手动",
    LOCAL_UPLOAD: "本地上传",
    CRON: "定时",
    AUTO: "自动",
    UNKNOWN: "触发方式不明",
    WEBHOOK: "Webhook",
    CALL: "子流程",
};
async function load() {
    error.value = "";
    try {
        const result = await getOrigins(props.artifactId);
        if (!result) throw new Error("未收到来源记录");
        data.value = result;
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "读取来源失败";
    }
}
onMounted(load);
</script>

<template>
    <section class="origin-log">
        <h3>安装包入库来源</h3>
        <p v-if="error" role="alert" class="error">
            {{ error }}
            <button type="button" class="secondary" @click="load">重试</button>
        </p>
        <p v-else-if="!data" role="status">正在读取来源…</p>
        <template v-else>
            <template v-if="!data.known">
                <article v-if="data.legacyEvidence">
                    <strong>{{
                        sourceLabel("UNKNOWN", data.legacyEvidence)
                    }}</strong>
                    <span v-if="data.legacyEvidence.taskId"
                        >关联成功构建任务 {{ data.legacyEvidence.taskId }}</span
                    >
                    <span v-if="data.legacyEvidence.commitSha"
                        >提交 {{ data.legacyEvidence.commitSha }}</span
                    >
                    <span
                        >该版本缺少首次入库凭据。历史记录仅供追溯，无法用于受限发布。</span
                    >
                    <span v-if="data.legacyEvidence.manualUpload"
                        >历史上传标记无法证明由流水线构建。重新开放上传不会补齐凭据。</span
                    >
                </article>
                <p v-else>{{ sourceLabels.UNKNOWN }}</p>
            </template>
            <small v-if="data.events.length"
                >发布资格以首次入库为准。最多展示 25 条记录。</small
            >
            <article v-for="(record, index) in data.events" :key="index">
                <strong
                    >{{ record.initial ? "首次入库" : "重复提交" }} ·
                    {{ sourceLabels[record.kind] }} ·
                    {{ triggers[record.trigger] ?? record.trigger }}</strong
                >
                <span>{{ formatDateTime(record.recordedAt) }}</span>
                <span v-if="record.reference"
                    >{{ record.kind === "MANUAL" ? "上传人" : "来源" }}
                    {{ record.reference }}</span
                >
                <span v-if="record.projectId">项目 {{ record.projectId }}</span>
                <span v-if="record.revision"
                    >流水线修订 {{ record.revision }}</span
                >
                <span v-if="record.runId">运行 {{ record.runId }}</span>
                <span v-if="record.taskId">构建任务 {{ record.taskId }}</span>
                <span v-if="record.initial && record.kind === 'MANUAL'"
                    >首次入库为手动上传。要求流水线构建时，此版本不能补签或发布，重复提交也不会改变首次来源。</span
                >
            </article>
        </template>
    </section>
</template>

<style scoped>
.origin-log {
    margin: 16px 0;
}
article {
    display: flex;
    flex-wrap: wrap;
    gap: 6px 18px;
    margin-top: 10px;
    padding: 12px;
    border-radius: 8px;
    background: #f3f8f8;
    font-size: 13px;
    overflow-wrap: anywhere;
}
span {
    color: #47636f;
}
</style>
