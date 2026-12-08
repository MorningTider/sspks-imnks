<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from "vue";
import AdminPagination from "./AdminPagination.vue";
import WorkflowRunTable from "./WorkflowRunTable.vue";
import {
    listWorkflowRunPage,
    type WorkflowRun,
    type WorkflowRunSummary,
} from "../api/upstreamWorkflow";
import { useAdminPage } from "../utils/adminPage";

const props = defineProps<{
    projectId: string;
    entry?: string;
    scheduled?: boolean;
    labels: Record<WorkflowRun["state"], string>;
    deletable?: boolean;
    busy?: boolean;
    changed?: number;
}>();
const emit = defineEmits<{
    track: [run: WorkflowRunSummary];
    remove: [run: WorkflowRunSummary];
}>();
const keyword = ref("");
const state = ref("");
const trigger = ref(props.scheduled ? "CRON" : "");
const {
    data,
    busy: loading,
    error,
    page,
    pageCount,
    pageSize,
    total,
    load,
    search,
} = useAdminPage(
    (number, filters) => listWorkflowRunPage(props.projectId, number, filters),
    () => ({
        keyword: keyword.value,
        state: state.value,
        trigger: trigger.value,
        entry: props.entry ?? "",
    }),
);
let timer: ReturnType<typeof setInterval>;
onMounted(() => {
    void search();
    timer = setInterval(() => {
        if (document.visibilityState === "visible" && !loading.value)
            void load();
    }, 8000);
});
onUnmounted(() => clearInterval(timer));
watch(
    () => props.changed,
    () => void load(),
);
</script>

<template>
    <form class="admin-list-filters" @submit.prevent="search">
        <label
            >搜索执行记录
            <input
                v-model.trim="keyword"
                placeholder="入口、版本、运行 ID 或结果"
        /></label>
        <label
            >运行状态
            <select v-model="state">
                <option value="">全部状态</option>
                <option v-for="(label, key) in labels" :key="key" :value="key">
                    {{ label }}
                </option>
            </select>
        </label>
        <label v-if="!scheduled"
            >触发方式
            <select v-model="trigger">
                <option value="">全部方式</option>
                <option value="CRON">调度</option>
                <option value="MANUAL">手动</option>
                <option value="WEBHOOK">Webhook</option>
                <option value="LEGACY">历史记录</option>
            </select>
        </label>
        <button type="submit" class="secondary">查询</button>
    </form>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="loading && !data" role="status">正在读取执行记录…</p>
    <p v-else-if="!data?.items.length">暂无匹配的执行记录。</p>
    <WorkflowRunTable
        v-else
        :runs="data.items"
        :labels="labels"
        :deletable="deletable"
        :busy="busy"
        @track="emit('track', $event)"
        @remove="emit('remove', $event)"
    />
    <AdminPagination
        label="流水线运行记录分页"
        :page="page"
        :page-count="pageCount"
        :page-size="pageSize"
        :total="total"
        :busy="loading"
        @update:page="load"
    />
</template>
