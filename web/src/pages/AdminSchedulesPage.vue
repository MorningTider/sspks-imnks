<script setup lang="ts">
import { ref } from "vue";
import ExternalSourceSchedulePanel from "../components/ExternalSourceSchedulePanel.vue";
import UpstreamSchedulePanel from "../components/UpstreamSchedulePanel.vue";

defineProps<{ initialProjectId?: string }>();
const emit = defineEmits<{
    openSources: [];
    openWorkflow: [projectId: string, entryId: string, history?: boolean];
}>();
const view = ref<"projects" | "sources">("projects");

function showProjects() {
    view.value = "projects";
}

function showSources() {
    view.value = "sources";
}

function openWorkflow(projectId: string, entryId: string, history?: boolean) {
    emit("openWorkflow", projectId, entryId, history);
}

function openSources() {
    emit("openSources");
}
</script>

<template>
    <nav class="row-actions schedule-navigation" aria-label="调度任务类型">
        <button
            type="button"
            :class="{ secondary: view !== 'projects' }"
            :aria-pressed="view === 'projects'"
            @click="showProjects"
        >
            流水线
        </button>
        <button
            type="button"
            :class="{ secondary: view !== 'sources' }"
            :aria-pressed="view === 'sources'"
            @click="showSources"
        >
            第三方套件源
        </button>
    </nav>
    <div v-show="view === 'projects'">
        <UpstreamSchedulePanel
            :initial-project-id="initialProjectId"
            @open-workflow="openWorkflow"
        />
    </div>
    <div v-show="view === 'sources'">
        <ExternalSourceSchedulePanel @open-sources="openSources" />
    </div>
</template>

<style scoped>
.schedule-navigation {
    margin-bottom: 16px;
    background: #eef5f5;
    border: 1px solid #d6e6e6;
}
</style>
