<script setup lang="ts">
import { ref, watch } from "vue";

withDefaults(
    defineProps<{ placeholder?: string; disabled?: boolean; label?: string }>(),
    {
        label: "API Key",
    },
);
const value = defineModel<string>({ required: true });
const visible = ref(false);
watch(value, (next) => {
    if (!next) visible.value = false;
});
</script>

<template>
    <span class="secret-input">
        <input
            v-model="value"
            :type="visible ? 'text' : 'password'"
            :aria-label="label"
            autocomplete="new-password"
            spellcheck="false"
            maxlength="1024"
            :placeholder="placeholder"
            :disabled="disabled"
        />
        <button
            type="button"
            class="secondary"
            :aria-label="(visible ? '隐藏 ' : '显示 ') + label"
            :aria-pressed="visible"
            :disabled="disabled || !value"
            @click="visible = !visible"
        >
            <svg
                width="21"
                height="21"
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="1.7"
                stroke-linecap="round"
                aria-hidden="true"
            >
                <path d="M2 12s3.5-6 10-6 10 6 10 6-3.5 6-10 6-10-6-10-6Z" />
                <circle cx="12" cy="12" r="2.7" />
                <path v-if="visible" d="M3 3l18 18" />
            </svg>
        </button>
    </span>
</template>

<style scoped>
.secret-input {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: center;
}
.secret-input input {
    grid-area: 1 / 1 / 2 / 3;
    padding-right: 48px;
}
.secret-input button {
    grid-area: 1 / 2;
    z-index: 1;
    display: grid;
    place-items: center;
    margin-right: 5px;
    padding: 7px;
    border: 0;
    background: transparent;
    color: #566873;
}
</style>
