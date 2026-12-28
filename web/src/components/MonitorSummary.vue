<script setup lang="ts">
defineProps<{
    items: { label: string; value: string; detail: string }[];
}>();
</script>
<template>
    <div class="summary-wrap">
        <dl>
            <div v-for="item in items" :key="item.label">
                <dt>{{ item.label }}</dt>
                <dd>{{ item.value }}</dd>
                <dd class="detail">{{ item.detail }}</dd>
            </div>
        </dl>
    </div>
</template>
<style scoped>
.summary-wrap {
    container-type: inline-size;
    margin-top: 16px;
    background: #f4f9f9;
    border-radius: 10px;
}
dl {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 18px;
    padding: 18px;
    margin: 0;
    font-variant-numeric: tabular-nums;
    overflow-wrap: anywhere;
}
dt,
.detail {
    font-weight: 500;
    color: #506974;
    font-size: 13px;
}
dd {
    font-size: 20px;
    font-weight: 650;
    line-height: 1.4;
    margin: 4px 0 0;
    color: var(--admin-ink);
}
.detail {
    font-size: 12px;
}
@container (max-width: 820px) {
    dl {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width: 390px) {
    dl {
        padding: 14px;
        gap: 12px;
    }
    dd {
        font-size: 16px;
    }
}
</style>
