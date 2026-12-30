<script setup lang="ts">
const paths = {
    copy: "M9 8h10a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2V9a1 1 0 0 1 1-1ZM5 16a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2",
    paste: "M9 3h6v4H9zM9 5H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-3M9 12h6m-6 4h4",
    find: "M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0ZM16 16l5 5",
    clear: "M3 13 13 3a2 2 0 0 1 3 0l5 5a2 2 0 0 1 0 3L11 21H8l-5-5a2 2 0 0 1 0-3ZM7 9l8 8m-4 4h10",
    bottom: "M12 3v13m-6-6 6 6 6-6M4 21h16",
    more: "M5 12h.1M12 12h.1M19 12h.1",
    interrupt: "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM9 9h6v6H9z",
    expand: "M3 9V3h6m6 0h6v6m0 6v6h-6m-6 0H3v-6",
    shrink: "M3 9h6V3m6 0v6h6m0 6h-6v6m-6 0v-6H3",
    disconnect: "M12 2v10m-6-7a9 9 0 1 0 12 0",
    prev: "m6 15 6-6 6 6",
    next: "m6 9 6 6 6-6",
    close: "M6 6l12 12M6 18 18 6",
};
defineProps<{ name: keyof typeof paths }>();
</script>
<template>
    <svg
        viewBox="0 0 24 24"
        width="17"
        height="17"
        aria-hidden="true"
        fill="none"
        stroke="currentColor"
        :stroke-width="name === 'more' ? 3.4 : 1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
    >
        <path :d="paths[name]" />
    </svg>
</template>
