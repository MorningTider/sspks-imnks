<script setup lang="ts">
import { computed, nextTick, ref } from "vue";
import type { NetworkMirror } from "../api/networkCatalog";
const props = defineProps<{
    mirror: NetworkMirror;
    mirrors: NetworkMirror[];
    managed: boolean;
    busy: boolean;
}>();
const emit = defineEmits<{ update: [ids: string[]] }>();
const list = ref<HTMLElement>();
const options = computed(() =>
    props.mirrors.filter(
        (item) =>
            item !== props.mirror &&
            item.id &&
            item.host &&
            item.host !== props.mirror.host,
    ),
);
const selected = computed(() => props.mirror.fallbacks);
const canAdd = computed(
    () =>
        selected.value.length < 8 &&
        !selected.value.includes("") &&
        options.value.some((item) => !selected.value.includes(item.id)),
);
function unavailable(id: string) {
    return id && !options.value.some((item) => item.id === id);
}
function set(index: number, event: Event) {
    const ids = selected.value.slice();
    ids[index] = (event.target as HTMLSelectElement).value;
    emit("update", ids);
}
async function update(ids: string[], focus: number) {
    emit("update", ids);
    await nextTick();
    const select = list.value?.querySelectorAll("select")[focus];
    (select ?? list.value?.querySelector<HTMLButtonElement>(".add"))?.focus();
}
function add() {
    void update([...selected.value, ""], selected.value.length);
}
function move(index: number, direction: number) {
    const ids = selected.value.slice();
    const target = index + direction;
    [ids[index], ids[target]] = [ids[target], ids[index]];
    void update(ids, target);
}
function remove(index: number) {
    const ids = selected.value.filter((_, i) => i !== index);
    void update(ids, Math.min(index, ids.length - 1));
}
</script>
<template>
    <div class="fallbacks" ref="list">
        <div class="bar">
            <strong>备用站顺序 · {{ selected.length }} / 8</strong>
            <button
                v-if="managed"
                class="secondary add"
                type="button"
                :disabled="busy || !canAdd"
                @click="add"
            >
                添加备用站
            </button>
        </div>
        <small v-if="!selected.length" class="muted">{{
            managed && !canAdd
                ? "请先添加另一个镜像站并填写标识和域名。"
                : "此站暂未配置自动切换。"
        }}</small>
        <div v-for="(id, i) in selected" :key="i" class="fallback">
            <label
                >备用站 {{ i + 1 }}
                <select
                    required
                    :value="id"
                    :disabled="busy || !managed"
                    @change="set(i, $event)"
                >
                    <option value="">请选择镜像站</option>
                    <option v-if="unavailable(id)" :value="id" disabled>
                        {{ id }}（不可用）
                    </option>
                    <option
                        v-for="(option, j) in options"
                        :key="j"
                        :value="option.id"
                        :disabled="
                            option.id !== id && selected.includes(option.id)
                        "
                    >
                        {{ option.id }} · {{ option.host }}
                    </option>
                </select>
            </label>
            <div class="bar" v-if="managed">
                <button
                    type="button"
                    class="secondary"
                    :aria-label="'上移备用站 ' + (i + 1)"
                    :disabled="busy || i === 0"
                    @click="move(i, -1)"
                >
                    上移
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-label="'下移备用站 ' + (i + 1)"
                    :disabled="busy || i === selected.length - 1"
                    @click="move(i, 1)"
                >
                    下移
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-label="'移除备用站 ' + (i + 1)"
                    :disabled="busy"
                    @click="remove(i)"
                >
                    移除
                </button>
            </div>
        </div>
    </div>
</template>
<style scoped>
.fallbacks {
    grid-column: 1/-1;
    display: grid;
    min-width: 0;
    gap: 0.5rem;
    font-size: 0.9rem;
}
.bar {
    display: flex;
    align-items: center;
    gap: 0.5rem;
    flex-wrap: wrap;
}
.fallback {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 0.5rem;
    align-items: end;
}
.fallback label {
    display: grid;
    gap: 0.35rem;
    min-width: 0;
}
.fallback select {
    width: 100%;
    min-width: 0;
}
@media (max-width: 600px) {
    .fallback {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
