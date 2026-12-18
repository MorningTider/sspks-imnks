<script setup lang="ts">
import { computed } from "vue";
import type { WorkflowRun } from "../api/upstreamWorkflow";
import { formatElapsedTime, formatDateTime } from "../utils/dateTime";
import { nodeDurations } from "../utils/traceMetrics";
const props = defineProps<{
    run: WorkflowRun;
    title: (id: string) => string;
    status: (index: number) => string;
    active: string;
}>();
const emit = defineEmits<{ select: [id: string] }>();
const rows = computed(() => nodeDurations(props.run, Date.now()));
</script>
<template>
    <details class="timeline">
        <summary>节点耗时</summary>
        <p>
            按北京时间排列，包含等待与重试。≈
            表示从最早保留的事件起算，缺少时间记录时显示 —。
        </p>
        <button
            v-for="(row, index) in rows"
            :key="row.id"
            type="button"
            class="secondary duration"
            :data-state="row.state"
            :aria-pressed="row.id === active"
            @click="emit('select', row.id)"
        >
            <span>{{ title(row.id) }} · {{ status(index) }}</span>
            <span
                class="axis"
                :title="
                    formatDateTime(row.start) + ' → ' + formatDateTime(row.end)
                "
                ><i
                    v-if="row.span != null"
                    :style="{ left: row.left + '%', width: row.width + '%' }"
            /></span>
            <strong
                >{{ row.estimate && row.span != null ? "≈ " : ""
                }}{{ formatElapsedTime(row.span) }}</strong
            >
        </button>
    </details>
</template>
<style scoped>
summary {
    cursor: pointer;
    color: #06675d;
    font-weight: 600;
}
p {
    margin: 10px 0;
    color: #58717d;
}
details[open] {
    flex-basis: 100%;
    min-width: 0;
}
button.duration {
    display: grid;
    grid-template-columns: minmax(100px, 24%) 1fr minmax(98px, 16%);
    gap: 12px;
    align-items: center;
    width: 100%;
    text-align: left;
    color: #234458;
    border: 0;
    border-radius: 4px;
    padding: 6px 8px;
    font-size: 0.8rem;
    background: #fff;
}
button.duration:hover,
button.duration[aria-pressed="true"] {
    background: #edf6f6;
}
button strong {
    text-align: right;
}
.axis {
    display: block;
    height: 10px;
    position: relative;
    background: #e8eff3;
    border-radius: 3px;
    overflow: hidden;
}
.axis i {
    position: absolute;
    top: 0;
    height: 100%;
    background: #0b8979;
    min-width: 3px;
    border-radius: 3px;
}
[data-state="FAILED"] i {
    background: #cf3e4e;
}
[data-state="WAITING"] i {
    background: #bb7403;
}
[data-state="RUNNING"] i {
    background: #246bcc;
}
@media (max-width: 600px) {
    button.duration {
        grid-template-columns: 1fr auto;
        gap: 4px;
    }
    .axis {
        grid-area: 2/1/3/3;
    }
}
</style>
