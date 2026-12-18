<script setup lang="ts">
import { ref } from "vue";
import ExternalSourceSchedulePanel from "../components/ExternalSourceSchedulePanel.vue";
import UpstreamSchedulePanel from "../components/UpstreamSchedulePanel.vue";

defineProps<{ initialProjectId?: string; tracking: boolean }>();
const emit = defineEmits<{
    openSources: [];
    openWorkflow: [projectId: string, entryId: string];
    track: [projectId: string, runId: string];
}>();
const view = ref<"projects" | "sources">("projects");

function showProjects() {
    view.value = "projects";
}

function showSources() {
    view.value = "sources";
}

function openWorkflow(projectId: string, entryId: string) {
    emit("openWorkflow", projectId, entryId);
}

function track(projectId: string, runId: string) {
    emit("track", projectId, runId);
}

function openSources() {
    emit("openSources");
}
</script>

<template>
    <nav
        v-show="!tracking"
        class="row-actions schedule-navigation"
        aria-label="调度任务类型"
    >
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
    <div v-show="view === 'projects' && !tracking">
        <UpstreamSchedulePanel
            :initial-project-id="initialProjectId"
            :active="view === 'projects' && !tracking"
            @open-workflow="openWorkflow"
            @track="track"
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
