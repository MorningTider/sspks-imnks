<script setup lang="ts">
import { terminalHref } from "../utils/terminalRoute";

defineProps<{ deviceId: string; name: string; disabled: boolean }>();
</script>
<template>
    <a
        class="button-link terminal-link"
        :href="disabled ? undefined : terminalHref(deviceId)"
        target="_blank"
        rel="noopener noreferrer"
        :aria-disabled="disabled"
        title="在新标签页打开命令行"
        :aria-label="'打开 ' + name + ' 的命令行（新标签页）'"
    >
        <slot />
        <svg
            width="14"
            height="14"
            viewBox="0 0 16 16"
            fill="none"
            stroke="currentColor"
            stroke-width="1.6"
            aria-hidden="true"
        >
            <path d="M5 11 13 3M6 3h7v7" />
        </svg>
    </a>
</template>
<style scoped>
.terminal-link {
    color: white;
    background: var(--admin-accent);
}
.terminal-link[href]:hover {
    background: #075c57;
}
.terminal-link[aria-disabled="true"] {
    color: #637c82;
    background: #edf2f2;
    cursor: not-allowed;
}
</style>
