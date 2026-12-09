<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import AdminPagination from "./AdminPagination.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    listWorkflowScheduleChecks,
    type WorkflowRun,
    type WorkflowScheduleCheck,
} from "../api/upstreamWorkflow";
import { useAdminPage } from "../utils/adminPage";

const props = defineProps<{
    projectId: string;
    entry?: string;
    labels: Record<WorkflowRun["state"], string>;
}>();
const emit = defineEmits<{ track: [runId: string] }>();
const keyword = ref("");
const outcome = ref("");
const outcomes: Record<WorkflowScheduleCheck["outcome"], string> = {
    CHECKING: "检查中",
    STARTED: "已启动",
    SKIPPED: "跳过",
    FAILED: "检查或入队失败",
    LEGACY: "历史运行",
};
const { data, busy, error, page, pageSize, pageCount, total, load, search } =
    useAdminPage(
        (next, filters) =>
            listWorkflowScheduleChecks(props.projectId, next, filters),
        () => ({
            entry: props.entry ?? "",
            keyword: keyword.value,
            outcome: outcome.value,
        }),
    );
let timer: ReturnType<typeof setInterval>;
onMounted(() => {
    void search();
    timer = setInterval(() => {
        if (document.visibilityState === "visible" && !busy.value) void load();
    }, 8000);
});
onUnmounted(() => clearInterval(timer));

function viewRun(id: string) {
    emit("track", id);
}
</script>

<template>
    <form class="admin-list-filters" @submit.prevent="search">
        <label
            >搜索调度记录
            <input
                v-model.trim="keyword"
                type="search"
                placeholder="入口、上游版本或结果"
            />
        </label>
        <label
            >触发结果
            <select v-model="outcome">
                <option value="">全部结果</option>
                <option
                    v-for="(label, value) in outcomes"
                    :key="value"
                    :value="value"
                >
                    {{ label }}
                </option>
            </select>
        </label>
        <button type="submit" class="secondary" :disabled="busy">查询</button>
    </form>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="busy && !data" role="status">正在读取调度记录…</p>
    <p v-else-if="!data?.items.length">暂无匹配的调度记录。</p>
    <div v-else class="config-table">
        <table>
            <thead>
                <tr>
                    <th scope="col">入口 / 版本</th>
                    <th scope="col">计划时间</th>
                    <th scope="col">检查时间</th>
                    <th scope="col">触发结果</th>
                    <th scope="col">流程状态</th>
                    <th scope="col">操作</th>
                </tr>
            </thead>
            <tbody>
                <tr v-for="item in data.items" :key="item.id">
                    <th scope="row">
                        {{ item.entryName || "默认触发"
                        }}<small v-if="item.ref">{{ item.ref }}</small>
                    </th>
                    <td class="schedule-date">
                        <PlatformDateTime :value="item.scheduledAt" />
                    </td>
                    <td class="schedule-date">
                        <PlatformDateTime :value="item.checkedAt" />
                    </td>
                    <td :class="{ error: item.outcome === 'FAILED' }">
                        {{ outcomes[item.outcome]
                        }}<small v-if="item.detail">{{ item.detail }}</small>
                    </td>
                    <td>{{ item.runState ? labels[item.runState] : "—" }}</td>
                    <td>
                        <button
                            v-if="item.runId"
                            type="button"
                            class="secondary"
                            @click="viewRun(item.runId)"
                        >
                            流程跟踪
                        </button>
                        <span v-else>—</span>
                    </td>
                </tr>
            </tbody>
        </table>
    </div>
    <AdminPagination
        label="调度记录分页"
        :page="page"
        :page-count="pageCount"
        :page-size="pageSize"
        :total="total"
        :busy="busy"
        @update:page="load"
    />
</template>

<style scoped>
.schedule-date {
    white-space: nowrap;
}
small {
    display: block;
    margin-top: 4px;
    color: #526675;
}
</style>
