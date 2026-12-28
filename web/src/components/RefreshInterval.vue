<script setup lang="ts">
import { refreshOptions } from "../utils/useRefreshInterval";
const seconds = defineModel<number>({ required: true });
withDefaults(defineProps<{ label?: string }>(), { label: "自动刷新" });
function duration(value: number) {
    if (!value) return "关闭";
    return value >= 60 ? value / 60 + " 分钟" : value + " 秒";
}
</script>
<template>
    <label
        class="refresh-interval"
        title="仅调整页面读取频率，不改变后台采集或任务调度"
    >
        <span>{{ label }}</span>
        <select v-model.number="seconds">
            <option v-for="item in refreshOptions" :key="item" :value="item">
                {{ duration(item) }}
            </option>
        </select>
    </label>
</template>
<style scoped>
label.refresh-interval {
    display: inline-flex;
    flex: 0 1 auto;
    flex-direction: row;
    align-items: center;
    gap: 8px;
    width: auto;
    min-width: 0;
    max-width: 100%;
    margin: 0;
    color: var(--admin-muted, #46606b);
    font-weight: 500;
    font-size: 13px;
    white-space: nowrap;
}
label.refresh-interval select {
    margin: 0;
    width: 96px;
    min-width: 0;
    min-height: 36px;
    height: 36px;
    font-size: 14px;
    padding-block: 5px;
}
</style>
