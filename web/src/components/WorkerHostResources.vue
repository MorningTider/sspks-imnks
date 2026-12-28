<script setup lang="ts">
import type { WorkerStatus } from "../api/buildEnvironment";
import { metrics, percent } from "../utils/workerResources";
defineProps<{ sample: WorkerStatus }>();
</script>
<template>
    <div
        class="metrics"
        v-if="
            sample.check?.resources ||
            sample.check?.freeBytes != null ||
            sample.check?.availableMemoryBytes != null
        "
    >
        <div class="metric" v-for="item in metrics(sample)" :key="item.label">
            <span>{{ item.label }}</span>
            <div>
                <strong>{{ item.value }}</strong>
                <span>{{ item.detail }}</span>
            </div>
            <div
                class="meter"
                v-if="item.load != null"
                :title="'占用 ' + percent(item.load)"
                role="meter"
                :aria-label="item.label.replace('可用', '') + '占用率'"
                aria-valuemin="0"
                aria-valuemax="100"
                :aria-valuenow="item.load"
            >
                <i :style="{ width: item.load + '%' }"></i>
            </div>
        </div>
    </div>
</template>
<style scoped>
.metrics {
    display: grid;
    grid-template-columns: repeat(5, minmax(0, 1fr));
    gap: 14px 20px;
    padding: 14px 16px;
    background: #f7fafb;
}
.metric {
    display: grid;
    grid-template-rows: auto 1fr auto;
    gap: 4px;
    font-size: 12px;
}
.metric strong {
    font-size: 15px;
    color: var(--admin-ink);
    margin-right: 5px;
}
.meter {
    height: 5px;
    border-radius: 4px;
    background: #dfe9ea;
    overflow: hidden;
}
.meter i {
    display: block;
    height: 100%;
    border-radius: inherit;
    background: #128478;
}
@container (max-width:840px) {
    .metrics {
        grid-template-columns: repeat(3, minmax(0, 1fr));
    }
}
@container (max-width:560px) {
    .metrics {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
</style>
