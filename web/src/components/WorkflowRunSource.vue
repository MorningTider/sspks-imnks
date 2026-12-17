<script setup lang="ts">
import type { WorkflowRunSummary } from "../api/upstreamWorkflow";
defineProps<{ run: WorkflowRunSummary }>();
</script>
<template>
    <small v-if="run.triggerReason">{{ run.triggerReason }}</small>
    <small v-if="run.commitSha" class="commit">
        源码
        <template
            v-if="
                run.previousCommitSha && run.previousCommitSha !== run.commitSha
            "
        >
            <code :title="run.previousCommitSha">{{
                run.previousCommitSha.slice(0, 8)
            }}</code>
            →
        </template>
        <code :title="run.commitSha">{{ run.commitSha.slice(0, 8) }}</code>
    </small>
    <small v-if="run.spkVersion">SPK {{ run.spkVersion }}</small>
</template>
<style scoped>
small {
    display: block;
    overflow-wrap: anywhere;
}
.commit code {
    white-space: nowrap;
}
</style>
