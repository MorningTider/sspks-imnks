<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import {
    listWorkflowNotificationConnections,
    testWorkflowNotificationConnection,
    type WorkflowNotificationResult,
    saveWorkflowNotificationConnection,
    type WorkflowNotificationChannel,
    type WorkflowNotificationConnection,
} from "../api/upstreamWorkflow";
import {
    notificationLabels,
    recipientLabels,
} from "../utils/workflowNotifications";

const channels = ref<WorkflowNotificationConnection[]>([]);
const dialog = ref(false);
const busy = ref(false);
const error = ref("");
const formError = ref("");
const editing = ref("");
const testDialog = ref(false);
const testing = ref(false);
const selectedTest = ref<WorkflowNotificationConnection>();
const testRecipient = ref("");
const testResult = ref<WorkflowNotificationResult>();
const testError = ref("");

function openTest(connection: WorkflowNotificationConnection) {
    selectedTest.value = connection;
    testRecipient.value = connection.recipient ?? "";
    testResult.value = undefined;
    testError.value = "";
    testDialog.value = true;
}

async function sendTest() {
    if (!selectedTest.value || testing.value) return;
    testing.value = true;
    testResult.value = undefined;
    testError.value = "";
    try {
        const result = await testWorkflowNotificationConnection(
            selectedTest.value.id,
            testRecipient.value.trim(),
        );
        if (!result) throw new Error("无法读取测试结果。");
        testResult.value = result;
    } catch (failure) {
        testError.value =
            failure instanceof Error ? failure.message : "测试通知发送失败。";
    } finally {
        testing.value = false;
    }
}

const draft = ref({
    name: "",
    channel: "WEBHOOK" as WorkflowNotificationChannel,
    address: "",
    corporation: "",
    agentId: 587,
    secret: "",
    recipient: "",
    signingSecret: "",
});
const secretLabels: Record<WorkflowNotificationChannel, string> = {
    WEBHOOK: "Bearer Token（可选）",
    EMAIL: "SMTP 密码或授权码",
    BOT: "机器人 Webhook Key",
    WECOM_APP: "应用 Secret",
    WECHAT: "WxPusher AppToken",
    FEISHU: "飞书机器人 Webhook 地址",
    SYNOLOGY_CHAT: "Synology Chat 传入 Webhook 地址",
    TELEGRAM: "Bot Token",
    IYUU: "IYUU Token",
};
const previous = computed(() =>
    channels.value.find((item) => item.id === editing.value),
);
const canReuseCredential = computed(() => {
    const saved = previous.value;
    return (
        saved?.channel === draft.value.channel &&
        (draft.value.channel !== "EMAIL" ||
            (saved.address === draft.value.address &&
                saved.agentId === draft.value.agentId &&
                saved.corporation === draft.value.corporation)) &&
        (draft.value.channel !== "WECOM_APP" ||
            (saved.corporation === draft.value.corporation &&
                saved.agentId === draft.value.agentId))
    );
});

onMounted(async () => {
    busy.value = true;
    try {
        channels.value = (await listWorkflowNotificationConnections()) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "读取通知连接失败。";
    } finally {
        busy.value = false;
    }
});

function edit(saved?: WorkflowNotificationConnection) {
    editing.value = saved?.id ?? "";
    draft.value = {
        name: saved?.name ?? "",
        channel: saved?.channel ?? "WEBHOOK",
        address: saved?.address ?? "",
        corporation: saved?.corporation ?? "",
        agentId: saved?.agentId ?? 587,
        secret: "",
        recipient: saved?.recipient ?? "",
        signingSecret: "",
    };
    formError.value = "";
    dialog.value = true;
}

function changeChannel() {
    draft.value.address = "";
    draft.value.corporation = "";
    draft.value.agentId = draft.value.channel === "EMAIL" ? 587 : 0;
    draft.value.secret = "";
    draft.value.signingSecret = "";
    draft.value.recipient = "";
}

async function save() {
    busy.value = true;
    formError.value = "";
    try {
        const next = await saveWorkflowNotificationConnection(
            editing.value,
            draft.value,
        );
        if (!next) throw new Error("保存通知连接失败。");
        channels.value = channels.value
            .filter((item) => item.id !== next.id)
            .concat(next)
            .sort((first, second) => first.name.localeCompare(second.name));
        dialog.value = false;
    } catch (failure) {
        formError.value =
            failure instanceof Error ? failure.message : "保存通知连接失败。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <section class="card">
        <div class="section-heading">
            <h2>通知连接</h2>
            <button type="button" :disabled="busy" @click="edit()">
                新建通知连接
            </button>
        </div>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-else-if="busy && !dialog">正在读取通知连接…</p>
        <p v-else-if="!channels.length">暂无通知连接。</p>
        <div v-else class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">名称</th>
                        <th scope="col">渠道</th>
                        <th scope="col">默认收件人</th>
                        <th scope="col">凭证</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="item in channels" :key="item.id">
                        <th scope="row">{{ item.name }}</th>
                        <td>{{ notificationLabels[item.channel] }}</td>
                        <td>{{ item.recipient || "—" }}</td>
                        <td>
                            {{ item.credentialConfigured ? "已保存" : "—" }}
                        </td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                @click="edit(item)"
                            >
                                编辑
                            </button>
                            <button
                                type="button"
                                class="secondary"
                                @click="openTest(item)"
                            >
                                发送测试
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
    <AdminFormDialog
        v-model="dialog"
        :title="editing ? '编辑通知连接' : '新建通知连接'"
        :busy="busy"
    >
        <form class="notification-config" @submit.prevent="save">
            <label
                >连接名称
                <input v-model.trim="draft.name" maxlength="80" required
            /></label>
            <label
                >渠道类型
                <select v-model="draft.channel" @change="changeChannel">
                    <option
                        v-for="(label, key) in notificationLabels"
                        :key="key"
                        :value="key"
                    >
                        {{ label }}
                    </option>
                </select>
            </label>
            <label v-if="draft.channel === 'WEBHOOK'"
                >HTTPS 地址
                <input v-model.trim="draft.address" type="url" required
            /></label>
            <template v-if="draft.channel === 'EMAIL'">
                <label
                    >SMTP 主机
                    <input
                        v-model.trim="draft.address"
                        placeholder="例如 smtp.qq.com"
                        required
                    />
                    <small>SMTP 主机需在服务器的出站允许列表中。</small>
                </label>
                <label
                    >端口 / 加密
                    <select v-model.number="draft.agentId">
                        <option :value="587">587 · STARTTLS</option>
                        <option :value="465">465 · TLS</option>
                    </select>
                </label>
                <label
                    >发件人邮箱 / SMTP 用户名
                    <input
                        v-model.trim="draft.corporation"
                        type="email"
                        required
                /></label>
            </template>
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
            <label
                >{{ secretLabels[draft.channel] }}
                <input
                    v-model.trim="draft.secret"
                    type="password"
                    autocomplete="new-password"
                    :required="
                        draft.channel !== 'WEBHOOK' && !canReuseCredential
                    "
                    :placeholder="canReuseCredential ? '留空沿用当前凭证' : ''"
                />
            </label>
            <label v-if="draft.channel === 'FEISHU'"
                >签名校验密钥（可选）
                <input
                    v-model.trim="draft.signingSecret"
                    type="password"
                    autocomplete="new-password"
                />
            </label>
            <label v-if="recipientLabels[draft.channel]"
                >默认{{ recipientLabels[draft.channel] }}
                <input v-model.trim="draft.recipient" maxlength="200" />
            </label>
            <p v-if="formError" role="alert" class="error">{{ formError }}</p>
            <button type="submit" :disabled="busy">保存连接</button>
        </form>
    </AdminFormDialog>
    <AdminFormDialog v-model="testDialog" title="发送测试通知" :busy="testing">
        <form
            v-if="selectedTest"
            class="notification-config"
            @submit.prevent="sendTest"
        >
            <p>
                {{ selectedTest.name }} ·
                {{ notificationLabels[selectedTest.channel] }}
            </p>
            <label v-if="recipientLabels[selectedTest.channel]"
                >{{ recipientLabels[selectedTest.channel] }}
                <input
                    v-model.trim="testRecipient"
                    maxlength="200"
                    required
                    :disabled="testing"
                />
            </label>
            <p v-if="testError" role="alert" class="error">{{ testError }}</p>
            <p
                v-if="testResult"
                :class="{ error: testResult.code !== 'ACCEPTED' }"
                role="status"
            >
                {{ testResult.message }}
            </p>
            <button type="submit" :disabled="testing">
                {{ testing ? "正在发送…" : "发送测试通知" }}
            </button>
        </form>
    </AdminFormDialog>
</template>
<style scoped>
.section-heading {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 12px;
}
.notification-config,
.notification-config label {
    display: grid;
    gap: 8px;
}
</style>
