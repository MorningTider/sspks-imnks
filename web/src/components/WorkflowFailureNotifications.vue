<script setup lang="ts">
import { onMounted, ref } from "vue";
import WorkflowNotificationTargets from "./WorkflowNotificationTargets.vue";
import {
    readWorkflowFailureNotifications,
    saveWorkflowFailureNotifications,
    type WorkflowNotification,
} from "../api/upstreamWorkflow";

const props = defineProps<{ projectId: string }>();
const emit = defineEmits<{ saved: [] }>();
const items = ref<WorkflowNotification[]>([]);
const busy = ref(true);
const ready = ref(false);
const error = ref("");

onMounted(async () => {
    try {
        items.value =
            (await readWorkflowFailureNotifications(props.projectId)) ?? [];
        ready.value = true;
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取失败通知。";
    } finally {
        busy.value = false;
    }
});

async function save() {
    if (!ready.value || busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await saveWorkflowFailureNotifications(props.projectId, items.value);
        emit("saved");
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法保存失败通知。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <form class="failure-form" @submit.prevent="save">
        <p>保存后，新运行最终失败时会通知以下目标。</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="busy && !ready" role="status">正在读取通知目标…</p>
        <fieldset v-if="ready" :disabled="busy">
            <WorkflowNotificationTargets v-model="items" />
        </fieldset>
        <button type="submit" :disabled="busy || !ready">保存失败通知</button>
    </form>
</template>
<style scoped>
.failure-form,
fieldset {
    display: grid;
    gap: 12px;
}
fieldset {
    border: 0;
    margin: 0;
    padding: 0;
    min-width: 0;
}
.failure-form p {
    margin: 0;
}
</style>
