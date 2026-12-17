<script setup lang="ts">
import { phaseLabel } from "../utils/buildDisplay";
import type { WorkflowRun } from "../api/upstreamWorkflow";
defineProps<{ outcome: WorkflowRun["outcome"] }>();
function nodeName(value: string) {
    return /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i.test(value)
        ? "节点 " + value.slice(0, 8)
        : value;
}
function reason(value: string) {
    return value.replace(/\bcustom-stage-\d+\b/g, phaseLabel);
}
</script>

<template>
    <div class="conclusion" v-if="outcome">
        <strong>{{ outcome.label }}</strong> ·
        <span :title="outcome.node">{{ nodeName(outcome.node) }}</span><span
            v-if="outcome.attempts > 1"
        >
            · 尝试 {{ outcome.attempts }} 次</span
        >
        <small v-if="outcome.reason && outcome.label !== '已发布'">{{
            reason(outcome.reason)
        }}</small>
        <small v-if="outcome.notificationError && outcome.label !== '通知失败'"
            >通知失败 · {{ outcome.notificationError }}</small
        >
    </div>
</template>
<style scoped>
.conclusion {
    overflow-wrap: anywhere;
    font-size: 14px;
    line-height: 1.6;
}
small {
    display: block;
    max-width: 56ch;
}
</style>
