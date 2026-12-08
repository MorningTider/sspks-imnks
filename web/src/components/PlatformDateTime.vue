<script setup lang="ts">
import { computed } from "vue";
import { formatDateTime } from "../utils/dateTime";

const props = defineProps<{ value?: string | number | null }>();
const date = computed(() => {
    if (props.value == null || props.value === "") return undefined;
    const parsed = new Date(props.value);
    return Number.isNaN(parsed.getTime()) ? undefined : parsed;
});
</script>

<template>
    <time v-if="date" :datetime="date.toISOString()" title="北京时间">
        {{ formatDateTime(date.getTime()) }}
    </time>
    <span v-else>—</span>
</template>
