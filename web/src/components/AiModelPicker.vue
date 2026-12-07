<script setup lang="ts">
import { computed, ref } from "vue";
import type { AiModelOption } from "../api/aiProviders";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{
    models: AiModelOption[];
    initial: string[];
    loading: boolean;
    error: string;
}>();
const open = defineModel<boolean>({ required: true });
const emit = defineEmits<{ refresh: []; apply: [ids: string[]] }>();
const query = ref("");
const selectedOnly = ref(false);
const selected = ref(new Set(props.initial));
const options = computed(() => {
    const list = new Map(props.models.map((model) => [model.id, model]));
    for (const id of selected.value)
        if (!list.has(id))
            list.set(id, { id, label: null, owner: null, contextLength: null });
    return [...list.values()];
});
const visible = computed(() => {
    const search = query.value.trim().toLowerCase();
    return options.value.filter(
        (item) =>
            (!selectedOnly.value || selected.value.has(item.id)) &&
            [item.id, item.label, item.owner].some((value) =>
                value?.toLowerCase().includes(search),
            ),
    );
});

function toggle(id: string) {
    if (selected.value.has(id)) selected.value.delete(id);
    else selected.value.add(id);
}
function selectAll() {
    for (const item of visible.value) selected.value.add(item.id);
}
function clear() {
    selected.value.clear();
}
function apply() {
    emit("apply", [...selected.value]);
}
</script>

<template>
    <AdminFormDialog v-model="open" title="选择模型" :busy="loading">
        <div class="model-controls">
            <input
                v-model="query"
                type="search"
                aria-label="搜索模型"
                placeholder="搜索模型"
            />
            <button
                type="button"
                class="secondary"
                :disabled="loading"
                aria-label="刷新模型目录"
                title="刷新模型目录"
                @click="emit('refresh')"
            >
                ⟳
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="!visible.length"
                @click="selectAll"
            >
                全选当前列表
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="!selected.size"
                @click="clear"
            >
                全不选
            </button>
        </div>
        <div class="model-controls model-count">
            <span>已选 {{ selected.size }} / 共 {{ options.length }}</span>
            <label
                ><input v-model="selectedOnly" type="checkbox" />
                只看已选</label
            >
        </div>
        <p v-if="loading" role="status">正在刷新模型目录…</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <div v-if="visible.length" class="model-options">
            <label v-for="item in visible" :key="item.id">
                <input
                    type="checkbox"
                    :checked="selected.has(item.id)"
                    @change="toggle(item.id)"
                />
                <span
                    ><strong>{{ item.label || item.id }}</strong
                    ><small v-if="item.label && item.label !== item.id">{{
                        item.id
                    }}</small></span
                >
                <small>{{
                    [item.contextLength?.toLocaleString(), item.owner]
                        .filter(Boolean)
                        .join(" · ")
                }}</small>
            </label>
        </div>
        <p v-else-if="!loading && !error">没有符合条件的模型。</p>
        <div class="model-actions">
            <button type="button" class="secondary" @click="open = false">
                取消
            </button>
            <button type="button" :disabled="loading" @click="apply">
                应用
            </button>
        </div>
    </AdminFormDialog>
</template>

<style scoped>
.model-controls,
.model-actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
}
.model-controls input[type="search"] {
    flex: 1 1 12rem;
    min-width: 0;
}
.model-count {
    justify-content: space-between;
    margin: 12px 0;
}
.model-options {
    max-height: min(48vh, 26rem);
    overflow: auto;
    border: 1px solid var(--admin-border);
    border-radius: 8px;
}
.model-options label {
    padding: 10px 12px;
    display: grid;
    grid-template-columns: auto minmax(0, 1fr) auto;
    align-items: center;
    gap: 10px;
    overflow-wrap: anywhere;
}
.model-options label + label {
    border-top: 1px solid var(--admin-border);
}
.model-options label:has(input:checked) {
    background: #eff8f6;
}
.model-options span small {
    display: block;
    color: #526872;
}
.model-actions {
    justify-content: flex-end;
    margin-top: 16px;
}
</style>
