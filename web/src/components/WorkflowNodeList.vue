<script setup lang="ts">
import { ref, watch, computed } from "vue";
import type { WorkflowRun } from "../api/upstreamWorkflow";
import { formatDateTime } from "../utils/dateTime";
import { rejectedNode } from "../utils/workflowTrace";
const props = defineProps<{
    run: WorkflowRun;
    active: string;
    title: (id: string) => string;
    status: (index: number) => string;
}>();
const emit = defineEmits<{ select: [id: string] }>();
const rail = ref<HTMLOListElement>();
const items = computed(() => {
    const byId = new Map(props.run.nodes.map((n) => [n.id, n]));
    return props.run.steps.map((step, index) => {
        const node = byId.get(step.id);
        return {
            id: step.id,
            title: props.title(step.id),
            status: props.status(index) || "待执行",
            state:
                node && rejectedNode(props.run, node)
                    ? "REJECTED"
                    : node?.state,
            attempts: node?.attempts ?? 0,
            time: node?.completedAt ? formatDateTime(node.completedAt) : "",
            events: node?.log.length ?? 0,
        };
    });
});
function reveal() {
    const box = rail.value;
    const row = box?.querySelector<HTMLElement>('[aria-current="step"]');
    if (!box || !row) return;
    const area = box.getBoundingClientRect(),
        rect = row.getBoundingClientRect();
    if (rect.top < area.top || rect.bottom > area.bottom)
        box.scrollTop +=
            rect.top - area.top - (box.clientHeight - rect.height) / 2;
}
watch([() => props.active, rail], reveal, { flush: "post" });
</script>
<template>
    <nav aria-label="本次执行节点">
        <header>
            <strong>执行节点</strong><span>{{ items.length }} 个节点</span>
        </header>
        <ol ref="rail">
            <li
                v-for="(item, i) in items"
                :key="item.id"
                :data-state="item.state"
            >
                <button
                    class="secondary"
                    type="button"
                    :aria-current="active === item.id ? 'step' : undefined"
                    @click="emit('select', item.id)"
                >
                    <span class="order">{{
                        String(i + 1).padStart(2, "0")
                    }}</span>
                    <span class="name">{{ item.title }}</span>
                    <span class="state">{{ item.status }}</span>
                    <small
                        ><time v-if="item.time" :title="item.time + ' 结束'">{{
                            item.time.slice(-8)
                        }}</time
                        ><span v-if="item.attempts"
                            >执行 {{ item.attempts }} 次</span
                        ><span>{{ item.events }} 条事件</span></small
                    >
                </button>
            </li>
        </ol>
    </nav>
</template>
<style scoped>
nav {
    padding: 0;
    min-width: 0;
    display: flex;
    flex-direction: column;
    background: #f6f9fa;
    border-right: 1px solid #d9e4e9;
}
header {
    margin: 0;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 15px 16px 10px;
    font-size: 0.91rem;
}
header span,
small {
    color: #546b7c;
    font-size: 0.75rem;
}
ol {
    list-style: none;
    margin: 0;
    padding: 2px 9px 12px;
    overflow: auto;
    max-height: calc(var(--workflow-panel-height) - 3rem);
}
li {
    position: relative;
    --ink: #54677a;
    --tint: #e6edf2;
}
li[data-state="FAILED"],
li[data-state="REJECTED"] {
    --ink: #ab2535;
    --tint: #ffe1e5;
}
li[data-state="RUNNING"] {
    --ink: #1059b0;
    --tint: #e0efff;
}
li[data-state="SUCCEEDED"] {
    --ink: #096b4b;
    --tint: #daf4e8;
}
li[data-state="WAITING"],
li[data-state="STALE"] {
    --ink: #8a4c00;
    --tint: #ffedc7;
}
li:not(:last-child)::before {
    content: "";
    position: absolute;
    left: 21px;
    top: 28px;
    bottom: -16px;
    border-left: 1px dashed #b3c8d2;
}
li button.secondary {
    position: relative;
    display: grid;
    gap: 5px 9px;
    align-items: center;
    text-align: left;
    white-space: normal;
    width: 100%;
    grid-template-columns: 24px minmax(0, 1fr) auto;
    padding: 10px 9px;
    background: transparent;
    color: #1d3948;
    border: 1px solid transparent;
}
li button.secondary:hover {
    background: #eaf1f4;
}
li button.secondary[aria-current] {
    background: white;
    box-shadow:
        inset 3px 0 #0b8176,
        0 2px 5px #123f4a0c;
    border-color: #68b5af;
}
.order,
.state {
    color: var(--ink);
    background: var(--tint);
    font-size: 0.74rem;
    text-align: center;
    font-weight: 650;
    line-height: 22px;
}
.order {
    border-radius: 50%;
    line-height: 24px;
    font-variant-numeric: tabular-nums;
}
.state {
    padding: 0 6px;
    border-radius: 5px;
}
.name {
    overflow-wrap: anywhere;
    font-size: 0.88rem;
    line-height: 1.45;
    font-weight: 620;
}
small {
    grid-column: 2/-1;
    display: flex;
    gap: 4px 10px;
    flex-wrap: wrap;
}
@container (max-width:850px) {
    nav {
        border-right: none;
        border-bottom: 1px solid #d9e4e9;
    }
    ol {
        max-height: 11rem;
    }
    header {
        padding: 9px 14px;
    }
    li button.secondary {
        padding-block: 6px;
    }
}
</style>
