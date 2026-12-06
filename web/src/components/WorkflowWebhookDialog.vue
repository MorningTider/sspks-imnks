<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
    changeWorkflowWebhook,
    getWorkflowWebhook,
    type WorkflowWebhook,
} from "../api/upstreamWorkflow";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{ projectId: string }>();
const open = defineModel<boolean>({ required: true });
const webhook = ref<WorkflowWebhook>();
const loading = ref(false);
const error = ref("");
const endpoint = computed(
    () =>
        location.origin +
        "/api/public/workflows/" +
        encodeURIComponent(props.projectId) +
        "/runs",
);

watch(open, async (show) => {
    webhook.value = undefined;
    error.value = "";
    if (!show) return;
    loading.value = true;
    try {
        webhook.value =
            (await getWorkflowWebhook(props.projectId)) ?? undefined;
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取 Webhook。";
    } finally {
        loading.value = false;
    }
});

async function change(enabled: boolean) {
    if (loading.value) return;
    error.value = "";
    loading.value = true;
    try {
        webhook.value = (await changeWorkflowWebhook(
            props.projectId,
            enabled,
        )) ?? { enabled: false, token: null };
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法修改 Webhook。";
    } finally {
        loading.value = false;
    }
}
</script>

<template>
    <AdminFormDialog v-model="open" title="Webhook 触发" :busy="loading">
        <div class="hook-fields">
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <p v-if="loading && !webhook" role="status">正在读取 Webhook…</p>
            <template v-if="webhook">
                <p>
                    {{ webhook.enabled ? "外部触发已启用" : "外部触发未启用" }}
                </p>
                <template v-if="webhook.enabled">
                    <label
                        >POST 地址 <input :value="endpoint" readonly
                    /></label>
                    <label v-if="webhook.token">
                        令牌（仅此处显示）
                        <input
                            :value="webhook.token"
                            readonly
                            spellcheck="false"
                        />
                    </label>
                    <p>
                        用
                        <code>Authorization: Bearer &lt;令牌&gt;</code>
                        认证。每个外部事件提供一个
                        <code>Idempotency-Key</code>，重试沿用同一个值。
                    </p>
                </template>
                <div class="hook-actions">
                    <button
                        type="button"
                        :disabled="loading"
                        @click="change(true)"
                    >
                        {{ webhook.enabled ? "轮换令牌" : "启用并生成令牌" }}
                    </button>
                    <button
                        v-if="webhook.enabled"
                        type="button"
                        class="secondary"
                        :disabled="loading"
                        @click="change(false)"
                    >
                        关闭 Webhook
                    </button>
                </div>
            </template>
        </div>
    </AdminFormDialog>
</template>

<style scoped>
.hook-fields,
.hook-fields label {
    display: grid;
    gap: 8px;
}
.hook-fields {
    gap: 14px;
}
.hook-fields p {
    margin: 0;
    overflow-wrap: anywhere;
}
.hook-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
}
</style>
