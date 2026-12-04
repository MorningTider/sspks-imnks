<script setup lang="ts">
import { ref } from "vue";
import {
    getWebhookStatus,
    listWebhookChannels,
    saveWebhookChannel,
    type WebhookChannel,
    type WebhookStatus,
} from "../api/platformEvents";

const status = ref<WebhookStatus>();
const busy = ref(false);
const error = ref("");
const categories: Record<string, string> = {
    EXTERNAL: "第三方套件源",
    PACKAGE: "套件发布",
    UPSTREAM: "上游项目",
};
const channels = ref<WebhookChannel[]>([]);
const chosen = ref("");
const name = ref("");
const url = ref("");
const token = ref("");
const clearToken = ref(false);
const enabled = ref(false);
const subscribed = ref<string[]>([]);
const notice = ref("");

function editChannel() {
    const channel = channels.value.find((item) => item.id === chosen.value);
    name.value = channel?.name ?? "";
    url.value = channel?.url ?? "";
    token.value = "";
    clearToken.value = false;
    enabled.value = channel?.enabled ?? false;
    subscribed.value = [...(channel?.categories ?? [])];
    notice.value = "";
    status.value = undefined;
    void refresh();
}

async function saveChannel() {
    if (busy.value || chosen.value === "" || !subscribed.value.length) return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        const saved = await saveWebhookChannel(
            chosen.value === "new" ? "" : chosen.value,
            {
                name: name.value,
                url: url.value,
                categories: subscribed.value,
                enabled: enabled.value,
                token: clearToken.value ? "" : token.value || undefined,
            },
        );
        if (saved) {
            channels.value = [
                ...channels.value.filter((item) => item.id !== saved.id),
                saved,
            ];
            chosen.value = saved.id;
            token.value = "";
            clearToken.value = false;
            notice.value = "Webhook 通道已保存。";
            status.value = (await getWebhookStatus(saved.id)) ?? undefined;
        }
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法保存 Webhook 通道。";
    } finally {
        busy.value = false;
    }
}

const states: Record<string, string> = {
    PENDING: "待投递",
    DELIVERED: "已投递",
    FAILED: "投递失败",
    PAUSED: "订阅暂停",
};

function onToggle(event: Event) {
    if ((event.currentTarget as HTMLDetailsElement).open) void refresh(true);
}

async function refresh(loadChannels = false) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        if (loadChannels) channels.value = (await listWebhookChannels()) ?? [];
        if (chosen.value !== "new") {
            status.value = (await getWebhookStatus(chosen.value)) ?? undefined;
        }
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
        <label class="webhook-setting">
            Webhook 通道
            <select v-model="chosen" :disabled="busy" @change="editChannel">
                <option value="">部署配置</option>
                <option
                    v-for="channel in channels"
                    :key="channel.id"
                    :value="channel.id"
                >
                    {{ channel.name }}
                </option>
                <option value="new">新建通道</option>
            </select>
        </label>
        <form v-if="chosen" class="webhook-form" @submit.prevent="saveChannel">
            <label class="webhook-setting"
                >通道名称
                <input
                    v-model.trim="name"
                    required
                    maxlength="120"
                    :disabled="busy"
            /></label>
            <label class="webhook-setting"
                >HTTPS 接收地址
                <input
                    v-model.trim="url"
                    required
                    type="url"
                    maxlength="2048"
                    :disabled="busy"
            /></label>
            <label class="webhook-setting"
                >Bearer 令牌（可选）
                <input
                    v-model.trim="token"
                    type="password"
                    autocomplete="new-password"
                    maxlength="4096"
                    placeholder="留空保留已保存令牌"
                    :disabled="busy || clearToken"
                />
            </label>
            <label v-if="chosen !== 'new'"
                ><input v-model="clearToken" type="checkbox" :disabled="busy" />
                保存时清除令牌</label
            >
            <fieldset :disabled="busy">
                <legend>订阅事件</legend>
                <label v-for="(label, category) in categories" :key="category">
                    <input
                        v-model="subscribed"
                        type="checkbox"
                        :value="category"
                    />
                    {{ label }}
                </label>
            </fieldset>
            <label
                ><input v-model="enabled" type="checkbox" :disabled="busy" />
                启用通道</label
            >
            <button type="submit" :disabled="busy || !subscribed.length">
                保存通道
            </button>
        </form>
        <p v-if="notice" role="status">{{ notice }}</p>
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
            :disabled="busy || chosen === 'new'"
            @click="refresh()"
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
.webhook-setting {
    display: grid;
    gap: 6px;
    max-width: 32rem;
    margin-block: 10px;
}
.webhook-form {
    display: grid;
    gap: 8px;
    justify-items: start;
}
.webhook-form fieldset label {
    margin-inline-end: 14px;
}
.webhook-table {
    overflow-x: auto;
}
.webhook-refresh {
    margin-top: 12px;
}
</style>
