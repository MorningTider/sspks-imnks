<script setup lang="ts">
import { onBeforeUnmount, ref, useId, watch } from "vue";

defineProps<{
    title: string;
    wide?: boolean;
    compact?: boolean;
    busy?: boolean;
}>();
const open = defineModel<boolean>({ required: true });
const dialog = ref<HTMLDialogElement>();
const titleId = useId();

// 父级用 v-if 移除整个弹窗时，先让浏览器将焦点还给打开它的控件。
onBeforeUnmount(() => {
    if (dialog.value?.open) dialog.value.close();
});

watch(
    [open, dialog],
    ([visible, element]) => {
        if (!element || element.open === visible) return;
        if (visible) element.showModal();
        else element.close();
    },
    { flush: "post" },
);
</script>

<template>
    <dialog
        ref="dialog"
        class="admin-form-dialog"
        :class="{ wide, compact }"
        :aria-labelledby="titleId"
        @cancel.prevent="!busy && (open = false)"
    >
        <div class="section-head dialog-header">
            <h2 :id="titleId">{{ title }}</h2>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="open = false"
            >
                关闭
            </button>
        </div>
        <slot v-if="open" />
    </dialog>
</template>

<style scoped>
.admin-form-dialog {
    box-sizing: border-box;
    width: min(48rem, calc(100% - 1.5rem));
    max-height: calc(100% - 1.5rem);
    padding: clamp(16px, 3vw, 28px);
    border: 1px solid var(--admin-border, #ccd8df);
    border-radius: 12px;
    color: var(--admin-ink, #173642);
    background: white;
    overflow: auto;
}
.admin-form-dialog.compact {
    width: min(32rem, calc(100% - 1.5rem));
}
.admin-form-dialog.wide {
    width: min(72rem, calc(100% - 1.5rem));
}
.admin-form-dialog::backdrop {
    background: rgb(15 41 49 / 48%);
}
.dialog-header {
    align-items: center;
    gap: 12px;
    margin-bottom: 18px;
}
.dialog-header h2 {
    margin: 0;
    min-width: 0;
    overflow-wrap: anywhere;
}
.dialog-header button {
    flex: none;
}
</style>
