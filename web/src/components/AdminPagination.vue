<script setup lang="ts">
defineProps<{
    label: string;
    page: number;
    pageCount: number;
    pageSize: number;
    total: number;
    busy?: boolean;
}>();

const emit = defineEmits<{ "update:page": [page: number] }>();
</script>

<template>
    <nav v-if="total" class="admin-pagination" :aria-label="label">
        <button
            type="button"
            class="secondary"
            :disabled="busy || page <= 1"
            @click="emit('update:page', page - 1)"
        >
            上一页
        </button>
        <span class="admin-page-status" role="status">
            <strong>第 {{ page }} / {{ pageCount }} 页</strong>
            <span>每页 {{ pageSize }} 条 · 共 {{ total }} 条</span>
        </span>
        <button
            type="button"
            class="secondary"
            :disabled="busy || page >= pageCount"
            @click="emit('update:page', page + 1)"
        >
            下一页
        </button>
    </nav>
</template>
