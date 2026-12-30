<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";

defineProps<{ text: string; trimmed: boolean; target: string }>();
const emit = defineEmits<{ finish: [approved: boolean] }>();
const dialog = ref<HTMLDialogElement>();
onMounted(() => dialog.value?.showModal());
onBeforeUnmount(() => dialog.value?.close());
</script>

<template>
    <dialog
        ref="dialog"
        aria-labelledby="paste-title"
        aria-describedby="paste-warning"
        @cancel.prevent="emit('finish', false)"
    >
        <h3 id="paste-title">确认粘贴到 {{ target }}</h3>
        <p id="paste-warning">
            换行可能直接执行命令，制表符可能触发补全。请核对以下内容。
            <span v-if="trimmed">已移除末尾换行。</span>
        </p>
        <pre tabindex="0" aria-label="即将粘贴的内容">{{ text }}</pre>
        <div>
            <button
                type="button"
                class="secondary"
                autofocus
                @click="emit('finish', false)"
            >
                取消
            </button>
            <button type="button" @click="emit('finish', true)">
                确认粘贴
            </button>
        </div>
    </dialog>
</template>

<style scoped>
dialog {
    background: #16232e;
    color: #eef7fc;
    border: 1px solid #405464;
    border-radius: 12px;
    width: min(32rem, calc(100% - 24px));
    max-height: calc(100dvh - 24px);
    padding: 20px;
    overflow-wrap: anywhere;
}
dialog::backdrop {
    background: #030911ab;
}
h3 {
    margin: 0;
    font-size: 17px;
}
p {
    color: #c1d2df;
    line-height: 1.6;
    font-size: 14px;
}
span {
    color: #ffcf85;
}
pre {
    overflow: auto;
    tab-size: 4;
    white-space: pre-wrap;
    max-height: 40dvh;
    max-width: 100%;
    background: #090f15;
    border: 1px solid #344657;
    border-radius: 6px;
    padding: 12px;
    line-height: 1.6;
    font-size: 14px;
    user-select: text;
}
div {
    display: flex;
    justify-content: flex-end;
    gap: 10px;
}
dialog .secondary {
    color: #dcebf4;
    border-color: #4b6172;
    background: transparent;
}
dialog .secondary:hover {
    background: #293c4b;
}
</style>
