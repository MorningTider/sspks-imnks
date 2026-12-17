<script setup lang="ts">
import type { WorkflowRun } from "../api/upstreamWorkflow";
defineProps<{
    run: Pick<WorkflowRun, "state" | "outcome">;
    label: string;
    rejected?: boolean;
}>();
</script>
<template>
    <strong
        class="run-badge"
        :data-state="
            run.state === 'SUCCEEDED' &&
            (rejected || run.outcome?.label === '审批拒绝')
                ? 'REJECTED'
                : run.state
        "
        >{{ label }}</strong
    >
</template>
<style scoped>
.run-badge {
    display: inline-block;
    white-space: nowrap;
    border-radius: 6px;
    padding: 4px 10px;
    background: #e1efff;
    color: #1659a5;
    font-size: 0.85rem;
}
.run-badge[data-state="SUCCEEDED"] {
    background: #d8f4e9;
    color: #096347;
}
.run-badge:is([data-state="WAITING"], [data-state="REJECTED"]) {
    background: #ffedc5;
    color: #8d4d06;
}
.run-badge[data-state="FAILED"] {
    background: #ffe3e6;
    color: #a61d32;
}
.run-badge:is([data-state="CANCELLED"], [data-state="CANCELLING"]) {
    background: #ecf0f3;
    color: #536779;
}
</style>
