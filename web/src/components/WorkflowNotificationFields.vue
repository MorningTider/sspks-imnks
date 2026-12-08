<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import {
    listWorkflowNotificationConnections,
    saveWorkflowNotificationConnection,
    type WorkflowNotificationConnection,
    type WorkflowNotificationChannel,
    type WorkflowStep,
} from "../api/upstreamWorkflow";

const step = defineModel<WorkflowStep>({ required: true });
const labels: Record<WorkflowNotificationChannel, string> = {
    WEBHOOK: "Webhook",
    BOT: "企业微信群机器人",
    WECOM_APP: "企业微信应用消息",
    WECHAT: "微信消息 · WxPusher",
};
const channels = ref<WorkflowNotificationConnection[]>([]);
const dialog = ref(false);
const busy = ref(false);
const error = ref("");
const editing = ref("");
const items = computed(() => step.value.settings?.notifications ?? []);
const draft = ref({
    name: "",
    channel: "WEBHOOK" as WorkflowNotificationChannel,
    address: "",
    corporation: "",
    agentId: 0,
    secret: "",
});

onMounted(async () => {
    try {
        channels.value = (await listWorkflowNotificationConnections()) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "读取通知连接失败";
    }
});

function add() {
    const first = channels.value[0];
    if (!first || items.value.length >= 8) return;
    step.value.action = null;
    step.value.settings = {
        ...step.value.settings,
        notifications: [
            ...items.value,
            {
                target: first.id,
                recipient: "",
                text: "{{project}} · {{state}}\n{{url}}",
            },
        ],
    };
}

function remove(index: number) {
    step.value.settings = {
        ...step.value.settings,
        notifications: items.value.filter((_, number) => number !== index),
    };
}

function edit(id = "") {
    const saved = channels.value.find((item) => item.id === id);
    editing.value = id;
    draft.value = {
        name: saved?.name ?? "",
        channel: saved?.channel ?? "WEBHOOK",
        address: saved?.address ?? "",
        corporation: saved?.corporation ?? "",
        agentId: saved?.agentId ?? 0,
        secret: "",
    };
    error.value = "";
    dialog.value = true;
}

async function save() {
    busy.value = true;
    error.value = "";
    try {
        const next = await saveWorkflowNotificationConnection(
            editing.value,
            draft.value,
        );
        if (!next) throw new Error("保存通知连接失败");
        channels.value = channels.value
            .filter((item) => item.id !== next.id)
            .concat(next);
        dialog.value = false;
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "保存通知连接失败";
    } finally {
        busy.value = false;
    }
}

function recipientType(id: string) {
    const channel = channels.value.find((item) => item.id === id)?.channel;
    return channel === "WECOM_APP"
        ? "成员 ID"
        : channel === "WECHAT"
          ? "订阅者 UID"
          : "";
}
</script>

<template>
    <button type="button" class="secondary" @click="edit()">
        新建通知连接
    </button>
    <p v-if="!dialog && error" role="alert" class="error">{{ error }}</p>
    <fieldset
        v-for="(item, index) in items"
        :key="index"
        class="notification-row"
    >
        <legend>投递渠道</legend>
        <label
            >使用连接
            <select v-model="item.target">
                <option
                    v-for="option in channels"
                    :key="option.id"
                    :value="option.id"
                >
                    {{ option.name }} · {{ labels[option.channel] }}
                </option>
            </select>
        </label>
        <button type="button" class="secondary" @click="edit(item.target)">
            编辑所选连接
        </button>
        <label v-if="recipientType(item.target)"
            >{{ recipientType(item.target) }}
            <input v-model.trim="item.recipient" maxlength="200"
        /></label>
        <label
            >消息模板
            <textarea v-model.trim="item.text" rows="3" maxlength="450" />
        </label>
        <button type="button" class="secondary" @click="remove(index)">
            移除投递渠道
        </button>
    </fieldset>
    <small
        v-if="items.length"
        v-text="
            '变量：{{project}}、{{version}}、{{artifact}}、{{state}}、{{url}}'
        "
    />
    <button
        type="button"
        class="secondary"
        :disabled="!channels.length || items.length >= 8"
        @click="add"
    >
        添加投递渠道
    </button>
    <AdminFormDialog
        v-model="dialog"
        :title="editing ? '编辑通知连接' : '新建通知连接'"
        :busy="busy"
    >
        <form class="notification-row" @submit.prevent="save">
            <label
                >连接名称
                <input v-model.trim="draft.name" maxlength="80" required
            /></label>
            <label
                >渠道类型
                <select aria-label="渠道类型" v-model="draft.channel">
                    <option
                        v-for="(label, key) in labels"
                        :key="key"
                        :value="key"
                    >
                        {{ label }}
                    </option>
                </select></label
            >
            <label v-if="draft.channel === 'WEBHOOK'"
                >HTTPS 地址
                <input v-model.trim="draft.address" type="url" required
            /></label>
            <template v-if="draft.channel === 'WECOM_APP'">
                <label
                    >企业 ID <input v-model.trim="draft.corporation" required
                /></label>
                <label
                    >应用 AgentId
                    <input
                        v-model.number="draft.agentId"
                        type="number"
                        min="1"
                        required
                /></label>
            </template>
            <label>
                {{
                    draft.channel === "WEBHOOK"
                        ? "Bearer Token（可选）"
                        : draft.channel === "BOT"
                          ? "机器人 Webhook Key"
                          : draft.channel === "WECHAT"
                            ? "WxPusher AppToken"
                            : "应用 Secret"
                }}
                <input
                    v-model.trim="draft.secret"
                    type="password"
                    autocomplete="new-password"
                    :required="!editing && draft.channel !== 'WEBHOOK'"
                    :placeholder="editing ? '留空沿用当前连接的密钥' : ''"
                />
            </label>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <button type="submit" :disabled="busy">保存连接</button>
        </form>
    </AdminFormDialog>
</template>

<style scoped>
.notification-row,
.notification-row label {
    display: grid;
    gap: 8px;
    min-width: 0;
}
fieldset.notification-row {
    border: 1px solid #c5d9dd;
    border-radius: 8px;
    margin: 0;
    padding: 10px;
}
</style>
