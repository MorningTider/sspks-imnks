<script setup lang="ts">
import { ref } from "vue";
import { getWebhookStatus, type WebhookStatus } from "../api/platformEvents";

const status = ref<WebhookStatus>();
const busy = ref(false);
const error = ref("");
const categories: Record<string, string> = {
    EXTERNAL: "第三方套件源",
    PACKAGE: "套件发布",
    UPSTREAM: "上游项目",
};
const states: Record<string, string> = {
    PENDING: "待投递",
    DELIVERED: "已投递",
    FAILED: "投递失败",
    PAUSED: "订阅暂停",
};

function onToggle(event: Event) {
    if ((event.currentTarget as HTMLDetailsElement).open) void refresh();
}

async function refresh() {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        status.value = (await getWebhookStatus()) ?? undefined;
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法读取 Webhook 状态。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <details class="card" @toggle="onToggle">
        <summary>Webhook 投递状态</summary>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <template v-if="status">
            <p v-if="!status.enabled">未启用 Webhook。</p>
            <template v-else>
                <p>
                    已订阅
                    {{
                        status.categories
                            .map((category) => categories[category])
                            .join("、")
                    }}
                </p>
                <p v-if="!status.deliveries.length">暂无投递记录。</p>
                <div v-else class="webhook-table">
                    <table>
                        <thead>
                            <tr>
                                <th>事件</th>
                                <th>投递状态</th>
                                <th>尝试次数</th>
                                <th>最近响应</th>
                                <th>下次尝试</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr
                                v-for="delivery in status.deliveries"
                                :key="delivery.eventId"
                            >
                                <td>
                                    {{ categories[delivery.category] }}
                                    <small>{{
                                        new Date(
                                            delivery.occurredAt,
                                        ).toLocaleString()
                                    }}</small>
                                </td>
                                <td>{{ states[delivery.state] }}</td>
                                <td>{{ delivery.attempts }}</td>
                                <td>
                                    {{
                                        delivery.lastStatus === 0
                                            ? "网络错误"
                                            : (delivery.lastStatus ?? "—")
                                    }}
                                </td>
                                <td>
                                    {{
                                        delivery.nextAttempt
                                            ? new Date(
                                                  delivery.nextAttempt,
                                              ).toLocaleString()
                                            : "—"
                                    }}
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </template>
        </template>
        <button
            type="button"
            class="secondary webhook-refresh"
            :disabled="busy"
            @click="refresh"
        >
            {{ busy ? "正在读取…" : "刷新投递状态" }}
        </button>
    </details>
</template>

<style scoped>
summary {
    cursor: pointer;
    font-weight: 650;
}
.webhook-table {
    overflow-x: auto;
}
.webhook-refresh {
    margin-top: 12px;
}
</style>
