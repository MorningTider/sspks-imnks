<script setup lang="ts">
import { computed } from "vue";
import type {
    WorkflowNotification,
    WorkflowStep,
} from "../api/upstreamWorkflow";
import WorkflowNotificationTargets from "./WorkflowNotificationTargets.vue";

const step = defineModel<WorkflowStep>({ required: true });
const items = computed({
    get: () => step.value.settings?.notifications ?? [],
    set: (notifications: WorkflowNotification[]) => {
        step.value.action = null;
        step.value.settings = { ...step.value.settings, notifications };
    },
});
</script>

<template>
    <WorkflowNotificationTargets v-model="items" />
</template>
