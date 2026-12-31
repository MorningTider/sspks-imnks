<script setup lang="ts">
import { onMounted, ref } from "vue";
import {
    getOrigins,
    sourceLabel,
    sourceLabels,
    type OriginHistory,
} from "../api/spkSources";
import { formatDateTime } from "../utils/dateTime";
import { moduleLabels } from "../utils/autoAcceptance";

const props = defineProps<{ artifactId: string }>();
const data = ref<OriginHistory>();
const error = ref("");
const labels: Record<string, string> = {
    ...moduleLabels,
    device: "实机验收",
    cross: "跨版本升级",
    runtime: "进程、升级和重启",
    report: "当前策略与制品匹配的验收报告",
};
const scopes: Record<string, string> = {
    CROSS: "跨版本升级",
    REPLAY: "同版重放",
    STATIC: "仅静态检查",
};
const reportStates: Record<string, string> = {
    MISSING: "暂无匹配报告",
    INVALID: "报告不可用于当前发布",
    RUNNING: "验收中",
    FAILED: "验收失败",
    UNCOVERED: "存在未覆盖项",
    PASSED: "报告通过",
};
function evidenceList(keys: string[]) {
    return keys.map((key) => labels[key] ?? key).join("、");
}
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
    <section v-if="data?.releaseEvidence" class="origin-log">
        <h3>公开发布证据</h3>
        <article>
            <strong>{{
                reportStates[data.releaseEvidence.status] ?? "待复核"
            }}</strong>
            <span v-if="data.releaseEvidence.scope"
                >{{ scopes[data.releaseEvidence.scope] ?? "范围未知"
                }}{{
                    data.releaseEvidence.previousVersion
                        ? " · 从 " + data.releaseEvidence.previousVersion
                        : ""
                }}</span
            >
            <span
                >历史升级基线
                {{ data.releaseEvidence.baseline ?? "无可比旧版" }}</span
            >
            <span
                >实机验收
                {{
                    data.releaseEvidence.devicePassed ? "已核实" : "未核实"
                }}</span
            >
            <span v-if="data.releaseEvidence.passed.length"
                >已通过 {{ evidenceList(data.releaseEvidence.passed) }}</span
            >
            <strong v-if="data.releaseEvidence.missing.length" class="error"
                >缺少 {{ evidenceList(data.releaseEvidence.missing) }}</strong
            >
            <span v-else>{{
                data.releaseEvidence.mode
                    ? "已满足本项要求"
                    : "未设置额外的公开发布要求"
            }}</span>
        </article>
        <small
            >按最近实机验收或首次入库运行展示。发布时会按实际运行重新核对，已发布版本的历史状态保持不变。</small
        >
    </section>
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
                        >该版本缺少首次入库凭据，历史记录本身不能授予发布资格。</span
                    >
                    <span v-if="data.legacyEvidence.manualUpload">
                        重新开放上传不会补齐凭据。
                        <template v-if="data.legacyEvidence.taskId"
                            >该版本另有关联构建任务，不能按手动上传申请可信导入。</template
                        >
                        <template v-else
                            >可在「可信导入」检查逐包核验资格，授权后仍保留历史标记。</template
                        >
                    </span>
                </article>
                <p v-else>{{ sourceLabels.UNKNOWN }}</p>
            </template>
            <small v-if="data.events.length"
                >来源按首次入库记录认定。最多展示 25 条记录。</small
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
                    >首次入库为手动上传。重复提交或批准可信导入都不会改变首次来源。</span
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
