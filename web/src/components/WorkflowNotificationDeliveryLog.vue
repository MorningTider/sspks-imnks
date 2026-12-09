<script setup lang="ts">
import { onMounted, onUnmounted, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import {
    listWorkflowNotificationDeliveries,
    retryWorkflowNotification,
    type WorkflowNotificationDelivery,
    type WorkflowRun,
} from "../api/upstreamWorkflow";

const props = defineProps<{
    project: string;
    run: string;
    state: WorkflowRun["state"];
}>();
const rows = ref<WorkflowNotificationDelivery[]>([]);
const error = ref("");
const labels = {
    QUEUED: "待投递",
    SENDING: "投递中",
    SENT: "渠道已受理",
    FAILED: "投递失败",
    CANCELLED: "已取消投递",
};
const retryOpen = ref(false);
const target = ref<WorkflowNotificationDelivery>();
const recipient = ref("");
const resending = ref(false);
const retryError = ref("");
const notice = ref("");
let timer: ReturnType<typeof setTimeout>;
let disposed = false;
let refreshing = false;

function planRefresh() {
    if (disposed || document.visibilityState !== "visible") return;
    const terminal = ["FAILED", "SUCCEEDED", "CANCELLED"].includes(props.state);
    const sending = rows.value.some(
        (row) => row.state === "QUEUED" || row.state === "SENDING",
    );
    timer = setTimeout(refresh, terminal && !sending ? 30000 : 8000);
}

async function refresh() {
    if (refreshing || disposed) return;
    clearTimeout(timer);
    refreshing = true;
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
        refreshing = false;
        planRefresh();
    }
}

function onVisibility() {
    clearTimeout(timer);
    if (document.visibilityState === "visible") void refresh();
}

function openRetry(row: WorkflowNotificationDelivery) {
    target.value = row;
    recipient.value = "";
    retryError.value = "";
    notice.value = "";
    retryOpen.value = true;
}

async function retry() {
    if (!target.value || resending.value) return;
    resending.value = true;
    retryError.value = "";
    try {
        await retryWorkflowNotification(
            props.project,
            props.run,
            target.value.id,
            recipient.value,
        );
        retryOpen.value = false;
        notice.value = "已将这条通知重新加入投递队列。";
        await refresh();
    } catch (failure) {
        retryError.value =
            failure instanceof Error ? failure.message : "无法重发通知。";
    } finally {
        resending.value = false;
    }
}

onMounted(() => {
    refresh();
    document.addEventListener("visibilitychange", onVisibility);
});
onUnmounted(() => {
    disposed = true;
    clearTimeout(timer);
    document.removeEventListener("visibilitychange", onVisibility);
});
</script>

<template>
    <p v-if="notice" role="status">{{ notice }}</p>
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
                <button
                    v-if="
                        row.state === 'FAILED' &&
                        !(
                            row.eventType === 'WAITING_APPROVAL' &&
                            ['CANCELLING', 'CANCELLED'].includes(state)
                        )
                    "
                    type="button"
                    class="secondary"
                    @click="openRetry(row)"
                >
                    重新发送
                </button>
            </li>
        </ul>
    </details>
    <AdminFormDialog v-model="retryOpen" title="重新发送通知" :busy="resending">
        <form v-if="target" class="notification-config" @submit.prevent="retry">
            <p>{{ target.connection }}</p>
            <label
                >更换收件人（可选）
                <input
                    v-model.trim="recipient"
                    maxlength="200"
                    placeholder="留空时使用原收件人"
                    :disabled="resending"
                />
            </label>
            <p v-if="retryError" role="alert" class="error">{{ retryError }}</p>
            <button type="submit" :disabled="resending">
                {{ resending ? "正在提交…" : "重新发送通知" }}
            </button>
        </form>
    </AdminFormDialog>
</template>
<style scoped>
.delivery-log {
    margin: 12px 0;
}
.delivery-log li {
    margin: 6px 0;
}
</style>
