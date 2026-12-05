<script setup lang="ts">
import ExternalSourceSchedulePanel from "../components/ExternalSourceSchedulePanel.vue";
import UpstreamSchedulePanel from "../components/UpstreamSchedulePanel.vue";

defineProps<{ initialProjectId?: string }>();
</script>

<template>
    <UpstreamSchedulePanel :initial-project-id="initialProjectId" />
    <ExternalSourceSchedulePanel />
</template>
