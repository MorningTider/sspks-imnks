<script setup lang="ts">
import { computed, ref } from "vue";
import type { WorkflowNodeRun } from "../api/upstreamWorkflow";
import { splitTimedLog } from "../utils/dateTime";
import { logLevel } from "../utils/buildLog";
import PlatformDateTime from "./PlatformDateTime.vue";
import LogText from "./LogText.vue";

const props = defineProps<{
    nodes: WorkflowNodeRun[];
    title?: (id: string) => string;
    initialKeyword?: string;
}>();
const emit = defineEmits<{ select: [id: string] }>();
const keyword = ref(props.initialKeyword ?? "");
const nodeFilter = ref("");
const issuesOnly = ref(false);
const newest = ref(!!props.title);
const logs = computed(() =>
    props.nodes
        .flatMap((node) =>
            node.log.map((line, i) => {
                const event = splitTimedLog(line);
                return {
                    ...event,
                    original: line,
                    node: node.id,
                    key: node.id + "/" + i,
                    level: logLevel(event.message),
                };
            }),
        )
        .sort(
            (a, b) =>
                (Date.parse(a.at ?? "") || 0) - (Date.parse(b.at ?? "") || 0),
        ),
);
const filtered = computed(() => {
    const query = keyword.value.trim().toLowerCase();
    const rows = logs.value.filter(
        (line) =>
            (!nodeFilter.value || line.node === nodeFilter.value) &&
            (!issuesOnly.value || ["warning", "error"].includes(line.level)) &&
            (!query ||
                line.original.toLowerCase().includes(query) ||
                props.title?.(line.node).toLowerCase().includes(query)),
    );
    return newest.value ? rows.reverse() : rows;
});
function switchOrder() {
    newest.value = !newest.value;
}
</script>
<template>
    <section class="events" :aria-label="title ? '运行事件' : '节点日志'">
        <div class="controls">
            <strong
                >{{ title ? "运行事件" : "节点日志" }} · {{ filtered.length }} /
                {{ logs.length }}</strong
            >
            <select v-if="title" v-model="nodeFilter" aria-label="筛选节点">
                <option value="">全部节点</option>
                <option v-for="item in nodes" :key="item.id" :value="item.id">
                    {{ title(item.id) }}
                </option>
            </select>
            <input
                v-model="keyword"
                type="search"
                aria-label="搜索事件"
                placeholder="搜索事件或报错"
                maxlength="240"
            />
            <label
                ><input
                    v-model="issuesOnly"
                    type="checkbox"
                />只看报错和警告</label
            >
            <button class="secondary" type="button" @click="switchOrder">
                {{ newest ? "最新在前" : "最早在前" }}
            </button>
        </div>
        <ol v-if="filtered.length" tabindex="0">
            <li
                v-for="line in filtered"
                :key="line.key"
                :data-level="line.level"
            >
                <span class="stamp"
                    ><PlatformDateTime v-if="line.at" :value="line.at" /><span
                        v-else
                        >时间未记录</span
                    >
                    <button
                        v-if="title"
                        type="button"
                        class="secondary"
                        @click="emit('select', line.node)"
                    >
                        {{ title(line.node) }}
                    </button></span
                >
                <LogText
                    :text="
                        keyword.trim() &&
                        !line.message
                            .toLowerCase()
                            .includes(keyword.trim().toLowerCase())
                            ? line.original
                            : line.message
                    "
                    :keyword="keyword"
                />
            </li>
        </ol>
        <p v-else>
            {{
                logs.length
                    ? "没有匹配的事件，请调整筛选条件。"
                    : "此节点尚无日志。"
            }}
        </p>
    </section>
</template>
<style scoped>
.events {
    min-width: 0;
    container-type: inline-size;
}
.controls,
.stamp {
    display: flex;
    align-items: center;
    gap: 6px 12px;
    flex-wrap: wrap;
    font-size: 0.82rem;
}
.controls {
    margin: 6px 0 10px;
}
.controls label {
    display: flex;
    align-items: center;
    gap: 5px;
}
.controls input[type="checkbox"] {
    width: auto;
    margin: 0;
}
.controls :is(select, input[type="search"], button) {
    min-width: 0;
    max-width: 100%;
}
.controls select {
    flex: 0 1 12rem;
}
.controls input[type="search"] {
    flex: 1 1 13rem;
    max-width: 28rem;
}
ol {
    margin: 0;
    list-style: none;
    max-height: 45vh;
    overflow: auto;
    border: 1px solid #d5e2e7;
    border-radius: 8px;
    padding: 0;
    background: white;
}
li {
    display: grid;
    grid-template-columns: 10rem minmax(0, 1fr);
    gap: 4px 16px;
    padding: 8px 12px;
    border-left: 3px solid transparent;
    align-items: baseline;
}
li + li {
    border-top: 1px solid #e2eaef;
}
li[data-level="error"] {
    border-left-color: #cc3943;
    background: #fff4f4;
}
li[data-level="warning"] {
    border-left-color: #d89422;
    background: #fff9ed;
}
.stamp {
    color: #516b7d;
    font-variant-numeric: tabular-nums;
    font-size: 0.77rem;
    align-self: start;
    margin-top: 5px;
}
.stamp button.secondary {
    white-space: normal;
    min-height: 0;
    border: 0;
    background: transparent;
    color: #076963;
    padding: 0;
    text-align: left;
    font-weight: 650;
    overflow-wrap: anywhere;
}
.stamp button:hover {
    text-decoration: underline;
}
@container (max-width:520px) {
    .controls strong {
        flex-basis: 100%;
    }
    .controls select,
    .controls input[type="search"] {
        flex: 1 1 12rem;
        max-width: 100%;
    }
    li {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
