<script setup lang="ts">
import { computed, onUnmounted } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import {
    finishAdminConfirmation,
    pendingConfirmation,
} from "../utils/adminConfirmation";

const open = computed({
    get: () => Boolean(pendingConfirmation.value),
    set: (visible) => {
        if (!visible) finishAdminConfirmation(false);
    },
});

onUnmounted(() => finishAdminConfirmation(false));
</script>

<template>
    <AdminFormDialog
        v-model="open"
        :title="pendingConfirmation?.title ?? ''"
        compact
    >
        <p class="confirm-message">{{ pendingConfirmation?.message }}</p>
        <div class="confirm-actions">
            <button
                type="button"
                class="secondary"
                autofocus
                @click="open = false"
            >
                取消
            </button>
            <button
                type="button"
                class="confirm-action"
                @click="finishAdminConfirmation(true)"
            >
                {{ pendingConfirmation?.confirmLabel }}
            </button>
        </div>
    </AdminFormDialog>
</template>

<style scoped>
.confirm-message {
    margin: 0;
    overflow-wrap: anywhere;
}
.confirm-actions {
    display: flex;
    justify-content: flex-end;
    flex-wrap: wrap;
    gap: 8px;
    margin-top: 24px;
}
.confirm-action {
    background: #a42419;
}
.confirm-action:hover {
    background: #821b13;
}
</style>
