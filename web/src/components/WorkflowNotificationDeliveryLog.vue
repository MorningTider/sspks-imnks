<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    listWorkflowNotificationDeliveries,
    type WorkflowNotificationDelivery,
} from "../api/upstreamWorkflow";

const props = defineProps<{ project: string; run: string }>();
const rows = ref<WorkflowNotificationDelivery[]>([]);
const error = ref("");
const labels = {
    QUEUED: "待投递",
    SENDING: "投递中",
    SENT: "渠道已受理",
    FAILED: "投递失败",
};
let timer: ReturnType<typeof setTimeout>;
let disposed = false;
async function refresh() {
    try {
        const records = await listWorkflowNotificationDeliveries(
            props.project,
            props.run,
        );
        if (disposed) return;
        rows.value = records ?? [];
        error.value = "";
    } catch {
        if (!disposed) error.value = "无法读取通知投递记录。";
    } finally {
        if (!disposed) timer = setTimeout(refresh, 8000);
    }
}
onMounted(refresh);
onUnmounted(() => {
    disposed = true;
    clearTimeout(timer);
});
</script>

<template>
    <p v-if="error" role="status">{{ error }}</p>
    <details v-else-if="rows.length" class="delivery-log" open>
        <summary>自动通知记录 · {{ rows.length }} 条</summary>
        <ul>
            <li v-for="row in rows" :key="row.id">
                <PlatformDateTime :value="row.updatedAt" />
                {{ row.eventType === "FAILED" ? "失败通知" : "待审批通知" }} ·
                {{ row.connection }} · {{ labels[row.state] }} ·
                {{ row.attempts }} 次尝试
                <span
                    v-if="row.diagnostic && row.diagnostic.code !== 'ACCEPTED'"
                >
                    · {{ row.diagnostic.message }}</span
                >
            </li>
        </ul>
    </details>
</template>
<style scoped>
.delivery-log {
    margin: 12px 0;
}
.delivery-log li {
    margin: 6px 0;
}
</style>
