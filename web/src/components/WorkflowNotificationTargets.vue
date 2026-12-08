<script setup lang="ts">
import { onMounted, ref } from "vue";
import {
    listWorkflowNotificationConnections,
    type WorkflowNotification,
    type WorkflowNotificationConnection,
} from "../api/upstreamWorkflow";
import {
    notificationLabels,
    notificationTemplate,
    recipientLabels,
} from "../utils/workflowNotifications";
import WorkflowNotificationTemplate from "./WorkflowNotificationTemplate.vue";

const props = defineProps<{ limit?: number }>();
const items = defineModel<WorkflowNotification[]>({ required: true });
const channels = ref<WorkflowNotificationConnection[]>([]);
const error = ref("");

onMounted(async () => {
    try {
        channels.value = (await listWorkflowNotificationConnections()) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "读取通知连接失败。";
    }
});
function connection(id: string) {
    return channels.value.find((option) => option.id === id);
}
function recipientType(id: string) {
    const channel = connection(id)?.channel;
    return channel && recipientLabels[channel];
}
function add() {
    if (!channels.value.length || items.value.length >= (props.limit ?? 8))
        return;
    items.value = [
        ...items.value,
        { target: channels.value[0].id, text: notificationTemplate },
    ];
}
function remove(index: number) {
    items.value = items.value.filter((_, number) => number !== index);
}
</script>

<template>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-else-if="!channels.length">在「通知配置」中创建连接后即可选择。</p>
    <fieldset v-for="(item, index) in items" :key="index" class="target">
        <legend>投递目标</legend>
        <label
            >通知连接
            <select v-model="item.target" @change="item.recipient = ''">
                <option
                    v-if="!connection(item.target)"
                    :value="item.target"
                    disabled
                >
                    连接不可用
                </option>
                <option
                    v-for="option in channels"
                    :key="option.id"
                    :value="option.id"
                >
                    {{ option.name }} · {{ notificationLabels[option.channel] }}
                </option>
            </select>
        </label>
        <label v-if="recipientType(item.target)"
            >{{ recipientType(item.target) }}
            <input
                v-model.trim="item.recipient"
                maxlength="200"
                :placeholder="
                    connection(item.target)?.recipient ||
                    '使用连接默认收件人，或手动填写'
                "
            />
        </label>
        <WorkflowNotificationTemplate v-model="item.text" />
        <button type="button" class="secondary" @click="remove(index)">
            移除投递目标
        </button>
    </fieldset>
    <div class="target-actions">
        <button
            type="button"
            class="secondary"
            :disabled="!channels.length || items.length >= (limit ?? 8)"
            @click="add"
        >
            添加投递目标
        </button>
    </div>
</template>
<style scoped>
.target,
.target label {
    display: grid;
    gap: 8px;
    min-width: 0;
}
.target {
    border: 1px solid #c5d9dd;
    border-radius: 8px;
    margin: 0;
    padding: 10px;
}
.target-actions {
    display: flex;
    gap: 8px;
}
</style>
