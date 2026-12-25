<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { WorkflowChange } from "../api/workflowLibrary";
const props = defineProps<{
    changes: WorkflowChange[];
    total?: number;
    truncated?: boolean;
}>();
const labels = {
    ADD: "新增",
    REMOVE: "删除",
    CHANGE: "修改",
    ADDED: "新增",
    REMOVED: "删除",
    CHANGED: "修改",
};
const limit = ref(25);
const visible = computed(() => props.changes.slice(0, limit.value));
watch(
    () => props.changes,
    () => (limit.value = 25),
);
function more() {
    limit.value += 50;
}
</script>
<template>
    <div class="changes">
        <p v-if="!changes.length">没有可显示的差异。</p>
        <template v-else>
            <p>
                共 {{ total ?? changes.length }} 项变化<span
                    v-if="truncated || (total && total > changes.length)"
                    >，显示前 {{ changes.length }} 项</span
                >
            </p>
            <ul>
                <li v-for="(change, i) in visible" :key="i">
                    <strong :data-kind="labels[change.kind]">{{
                        labels[change.kind]
                    }}</strong><code>{{ change.path || "整份工作流" }}</code>
                </li>
            </ul>
            <button
                type="button"
                class="secondary"
                v-if="limit < changes.length"
                @click="more"
            >
                查看更多变化
            </button>
        </template>
    </div>
</template>
<style scoped>
.changes ul {
    padding: 0;
    list-style: none;
    max-height: 20rem;
    overflow: auto;
}
.changes li {
    display: flex;
    gap: 10px;
    padding: 6px 0;
    border-bottom: 1px solid #e3ecee;
}
.changes strong {
    flex: none;
    color: #885516;
}
.changes [data-kind="新增"] {
    color: #067457;
}
.changes [data-kind="删除"] {
    color: #ab2638;
}
.changes code {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
