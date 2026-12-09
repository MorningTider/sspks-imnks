<script setup lang="ts">
import { ref } from "vue";
import {
    listWorkflowChildRuns,
    type WorkflowChildRun,
} from "../api/upstreamWorkflow";
const props = defineProps<{
    projectId: string;
    runId: string;
    nodeId: string;
    count: number;
}>();
const emit = defineEmits<{ open: [id: string] }>();
const rows = ref<WorkflowChildRun[]>([]);
const loading = ref(false);
const error = ref("");
const labels = {
    QUEUED: "排队",
    RUNNING: "运行中",
    WAITING: "等待",
    FAILED: "失败",
    CANCELLING: "取消中",
    CANCELLED: "已取消",
    SUCCEEDED: "完成",
};

async function load() {
    if (loading.value) return;
    loading.value = true;
    error.value = "";
    try {
        rows.value =
            (await listWorkflowChildRuns(
                props.projectId,
                props.runId,
                props.nodeId,
            )) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取子任务。";
    } finally {
        loading.value = false;
    }
}

function toggle(event: Event) {
    if ((event.currentTarget as HTMLDetailsElement).open) void load();
}
</script>

<template>
    <details class="child-runs" @toggle="toggle">
        <summary>子任务（{{ count }}）</summary>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <button
            type="button"
            class="secondary"
            :disabled="loading"
            @click="load"
        >
            {{ loading ? "读取中…" : "刷新状态" }}
        </button>
        <ol>
            <li v-for="row in rows" :key="row.id">
                <span
                    >第 {{ row.index }} 项
                    <small :class="{ error: row.state === 'FAILED' }">{{
                        labels[row.state]
                    }}</small></span
                >
                <button
                    type="button"
                    class="secondary"
                    @click="emit('open', row.id)"
                >
                    查看
                </button>
            </li>
        </ol>
    </details>
</template>

<style scoped>
.child-runs summary {
    cursor: pointer;
    margin-bottom: 8px;
}
.child-runs ol {
    list-style: none;
    margin: 8px 0 0;
    padding: 0;
    max-height: 16rem;
    overflow: auto;
}
.child-runs li {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 6px;
    padding: 6px 0;
    border-bottom: 1px solid #dde9e9;
}
.child-runs small {
    display: block;
}
</style>
