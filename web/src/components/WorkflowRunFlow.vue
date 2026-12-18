<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref, useId, watch } from "vue";
import type { WorkflowRun } from "../api/upstreamWorkflow";
import { traceDiagram } from "../utils/workflowTrace";
const props = defineProps<{
    run: WorkflowRun;
    active: string;
    title: (id: string) => string;
    status: (index: number) => string;
}>();
const emit = defineEmits<{ select: [id: string] }>();
const marker = useId();
const viewport = ref<HTMLElement>();
const width = ref(0);
const diagram = computed(() => traceDiagram(props.run, width.value));
const styles: Record<string, { label: string; color: string }> = {
    passed: { label: "已流转", color: "#098166" },
    running: { label: "流转中", color: "#136dcc" },
    failed: { label: "到达失败节点", color: "#d43a4d" },
    waiting: { label: "等待中", color: "#ad6509" },
    rejected: { label: "审批拒绝", color: "#ac5a15" },
    unused: { label: "未经过", color: "#94a6b5" },
    pending: { label: "未执行", color: "#94a6b5" },
    unknown: { label: "路径未记录", color: "#8c849c" },
};
const legend = computed(() =>
    Object.keys(styles).filter((key) =>
        diagram.value.edges.some((edge) => edge.state === key),
    ),
);
const showFlow = ref(true);
const zoom = ref<number | null>();
const scale = computed(() => {
    const fit = Math.min(
        1,
        (width.value || diagram.value.extent) / diagram.value.extent,
        226 / diagram.value.totalHeight,
    );
    return zoom.value === null ? fit : (zoom.value ?? Math.max(0.85, fit));
});
const isDragging = ref(false);
let drag:
    { id: number; x: number; y: number; left: number; top: number } | undefined;
function setZoom(delta: number) {
    zoom.value = delta
        ? Math.max(
              0.25,
              Math.min(2, Math.round((scale.value + delta) * 100) / 100),
          )
        : null;
}
function startDrag(e: PointerEvent) {
    const area = viewport.value;
    if (
        !area ||
        e.button !== 0 ||
        e.pointerType === "touch" ||
        (e.target as HTMLElement).closest("button")
    )
        return;
    drag = {
        id: e.pointerId,
        x: e.clientX,
        y: e.clientY,
        left: area.scrollLeft,
        top: area.scrollTop,
    };
    area.setPointerCapture(e.pointerId);
    isDragging.value = true;
}
function pan(e: PointerEvent) {
    if (!drag || drag.id !== e.pointerId || !viewport.value) return;
    viewport.value.scrollTo(
        drag.left + drag.x - e.clientX,
        drag.top + drag.y - e.clientY,
    );
}
function endDrag() {
    drag = undefined;
    isDragging.value = false;
}

let observer: ResizeObserver;
onMounted(() => {
    observer = new ResizeObserver(([entry]) => {
        width.value = entry.contentRect.width;
    });
    if (viewport.value) observer.observe(viewport.value);
});
onBeforeUnmount(() => observer?.disconnect());
function reveal() {
    const area = viewport.value;
    const selected = diagram.value.nodes.find((n) => n.id === props.active);
    if (!area || !selected || !showFlow.value) return;
    const x = selected.x * scale.value,
        y = selected.y * scale.value;
    const nodeWidth = diagram.value.width * scale.value,
        height = diagram.value.height * scale.value;
    if (
        x < area.scrollLeft ||
        x + nodeWidth > area.scrollLeft + area.clientWidth
    )
        area.scrollLeft = x - (area.clientWidth - nodeWidth) / 2;
    if (y < area.scrollTop || y + height > area.scrollTop + area.clientHeight)
        area.scrollTop = y - (area.clientHeight - height) / 2;
}
watch([width, scale, () => props.active, showFlow], reveal, { flush: "post" });
function toggleFlow() {
    showFlow.value = !showFlow.value;
}
function edgeTitle(edge: ReturnType<typeof traceDiagram>["edges"][number]) {
    return [
        props.title(edge.from) + " → " + props.title(edge.to),
        edge.branch,
        styles[edge.state].label,
    ]
        .filter(Boolean)
        .join(" · ");
}
</script>
<template>
    <section class="run-flow" aria-label="本次运行流转图">
        <div class="flow-tools">
            <button
                type="button"
                class="secondary"
                :aria-expanded="showFlow"
                @click="toggleFlow"
            >
                <span aria-hidden="true">{{ showFlow ? "▾" : "▸" }}</span>
                流转路径
            </button>
            <span
                v-for="key in legend"
                v-show="showFlow"
                :key="key"
                :data-state="key"
            >
                <i :style="{ color: styles[key].color }"></i
                >{{ styles[key].label }}
            </span>
            <div
                class="zoom"
                v-if="showFlow"
                role="group"
                aria-label="流转图缩放"
            >
                <button
                    type="button"
                    class="secondary"
                    aria-label="缩小流程图"
                    @click="setZoom(-0.15)"
                    :disabled="scale <= 0.25"
                >
                    −
                </button>
                <button
                    type="button"
                    class="secondary"
                    title="恢复原始大小"
                    @click="zoom = 1"
                >
                    {{ Math.round(scale * 100) }}%
                </button>
                <button
                    type="button"
                    class="secondary"
                    aria-label="放大流程图"
                    @click="setZoom(0.15)"
                    :disabled="scale >= 2"
                >
                    ＋
                </button>
                <button type="button" class="secondary" @click="setZoom(0)">
                    适应画布
                </button>
            </div>
            <button
                v-if="
                    showFlow &&
                    (diagram.extent * scale > width ||
                        diagram.totalHeight * scale > 226)
                "
                type="button"
                class="secondary locate"
                @click="reveal"
            >
                定位所选节点
            </button>
        </div>
        <div
            ref="viewport"
            class="viewport"
            :class="{ dragging: isDragging }"
            @pointerdown="startDrag"
            @pointermove="pan"
            @lostpointercapture="endDrag"
            v-show="showFlow"
            tabindex="0"
            aria-label="流程图，选择节点查看日志"
        >
            <div
                class="scaled-frame"
                :style="{
                    width: diagram.extent * scale + 'px',
                    height: diagram.totalHeight * scale + 'px',
                }"
            >
                <div
                    class="flow-map"
                    :style="{
                        transform: 'scale(' + scale + ')',
                        width: diagram.extent + 'px',
                        height: diagram.totalHeight + 'px',
                    }"
                >
                    <svg
                        :width="diagram.extent"
                        :height="diagram.totalHeight"
                        aria-label="节点流转方向"
                    >
                        <defs>
                            <marker
                                v-for="key in legend"
                                :id="marker + key"
                                :key="key"
                                viewBox="0 0 10 10"
                                markerUnits="userSpaceOnUse"
                                markerWidth="10"
                                markerHeight="10"
                                refX="9"
                                refY="5"
                                orient="auto"
                            >
                                <path
                                    d="M 0 0 L 10 5 L 0 10 L 2 5 Z"
                                    :fill="styles[key].color"
                                />
                            </marker>
                        </defs>
                        <path
                            v-for="edge in diagram.edges"
                            :key="edge.from + '/' + edge.to"
                            class="route"
                            :data-state="edge.state"
                            :d="edge.d"
                            :stroke="styles[edge.state].color"
                            :marker-end="'url(#' + marker + edge.state + ')'"
                        >
                            <title>{{ edgeTitle(edge) }}</title>
                        </path>
                    </svg>
                    <button
                        v-for="node in diagram.nodes"
                        :key="node.id"
                        class="secondary flow-node"
                        type="button"
                        :data-state="node.state"
                        :style="{
                            left: node.x + 'px',
                            top: node.y + 'px',
                            width: diagram.width + 'px',
                            height: diagram.height + 'px',
                        }"
                        :aria-pressed="node.id === active"
                        :title="title(node.id) + ' · ' + status(node.index)"
                        @click="emit('select', node.id)"
                    >
                        <span class="flow-name">{{ title(node.id) }}</span>
                        <span class="flow-state"
                            ><i />{{ status(node.index) || "待执行"
                            }}<em v-if="node.branch">
                                · {{ node.branch }}</em
                            ></span
                        >
                    </button>
                </div>
            </div>
        </div>
    </section>
</template>
<style scoped>
.run-flow {
    margin-top: 10px;
    padding-top: 7px;
    border-top: 1px solid #e1eaee;
}
.flow-tools,
.flow-tools > span {
    display: flex;
    align-items: center;
    gap: 4px 14px;
    flex-wrap: wrap;
}
.flow-tools > span {
    font-size: 0.75rem;
    color: #506579;
    gap: 6px;
}
.flow-tools i {
    width: 21px;
    border-top: 2px solid;
    position: relative;
}
.flow-tools i:after {
    content: "";
    position: absolute;
    right: -1px;
    top: -5px;
    border: 4px solid transparent;
    border-left-color: currentColor;
    border-right: 0;
}
.flow-tools :is([data-state="unused"], [data-state="pending"]) i {
    border-top-style: dashed;
}
.flow-tools [data-state="unknown"] i {
    border-top-style: dotted;
}
.flow-tools button.secondary {
    min-height: 24px;
    padding: 0 4px;
    background: none;
    border: 0;
    color: #234053;
}
.flow-tools button.locate {
    margin-left: auto;
    color: #096d63;
    font-size: 0.76rem;
}
.flow-tools button:hover {
    text-decoration: underline;
}
.zoom {
    margin-left: auto;
    display: flex;
    align-items: center;
    gap: 4px;
    border: 1px solid #d2dfe6;
    border-radius: 6px;
    padding: 2px;
}
.flow-tools .zoom button.secondary {
    color: #18526a;
    min-width: 28px;
    font-weight: 600;
    font-size: 0.79rem;
}
.flow-tools .zoom button.secondary:hover {
    background: #e6f3f2;
    text-decoration: none;
}
.flow-tools .zoom + button.locate {
    margin-left: 0;
}
.scaled-frame {
    overflow: clip;
    margin-inline: auto;
}
.viewport.dragging {
    cursor: grabbing;
}
.viewport {
    cursor: grab;
    user-select: none;
    overflow: auto;
    max-height: 230px;
    padding-block: 2px;
    scrollbar-width: thin;
}
.flow-map {
    transform-origin: top left;
    position: relative;
    margin-inline: auto;
}
.route {
    stroke-width: 2.7;
    fill: none;
    stroke-linejoin: round;
}
.route:is([data-state="unused"], [data-state="pending"]) {
    stroke-width: 1.8;
    stroke-dasharray: 5 4;
}
.route[data-state="unknown"] {
    stroke-width: 2;
    stroke-dasharray: 2 4;
}
.route[data-state="running"] {
    stroke-width: 3.5;
    stroke-dasharray: 9 5;
}
@media (prefers-reduced-motion: no-preference) {
    .route[data-state="running"] {
        animation: flow 0.75s linear infinite;
    }
    @keyframes flow {
        to {
            stroke-dashoffset: -14;
        }
    }
}
.flow-map .flow-node {
    --tone: #667a8b;
    position: absolute;
    display: grid;
    justify-content: normal;
    align-content: center;
    grid-template-columns: minmax(0, 1fr);
    text-align: left;
    gap: 3px;
    padding: 6px 12px;
    border: 1px solid #cbd8df;
    background: #f6f9fb;
    color: #394f62;
}
.flow-map .flow-node[data-state="SUCCEEDED"] {
    --tone: #0a775a;
    background: #ecf9f3;
    border-color: #a6dacc;
}
.flow-map .flow-node[data-state="FAILED"] {
    --tone: #b3233b;
    background: #fff0f1;
    border-color: #f3a8ae;
}
.flow-map .flow-node[data-state="RUNNING"] {
    --tone: #145fb8;
    background: #ecf5ff;
    border-color: #9bc6f6;
}
.flow-map
    .flow-node:is(
        [data-state="WAITING"],
        [data-state="REJECTED"],
        [data-state="STALE"]
    ) {
    --tone: #935505;
    background: #fff7dd;
    border-color: #e9c98f;
}
.flow-map .flow-node:is(:hover, [aria-pressed="true"]) {
    box-shadow: 0 0 0 2px var(--tone);
    border-color: white;
}
.flow-name,
.flow-state {
    overflow: hidden;
    text-overflow: ellipsis;
}
.flow-name {
    font-size: 0.87rem;
    color: #1f384b;
}
.flow-state {
    font-size: 0.75rem;
    color: var(--tone);
}
.flow-state i {
    display: inline-block;
    width: 7px;
    height: 7px;
    background: var(--tone);
    border-radius: 50%;
    vertical-align: 1px;
    margin-right: 6px;
}
.flow-state em {
    font-style: normal;
    font-weight: 500;
}
@container (max-width:560px) {
    .flow-tools {
        gap: 3px 8px;
    }
    .flow-tools i {
        width: 15px;
    }
}
</style>
