<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";

const props = defineProps<{
    items: {
        key: string;
        title: string;
        description?: string;
        color: string;
        group: string;
        custom?: boolean;
    }[];
    disabled?: boolean;
}>();
const emit = defineEmits<{
    add: [key: string];
    drop: [key: string, clientX: number, clientY: number];
    dragging: [active: boolean];
    create: [];
    edit: [key: string];
}>();

const query = ref("");
const openGroups = ref(new Set(["source", "build", "spk"]));
const search = computed(() => query.value.trim().toLocaleLowerCase());
const groups = computed(() =>
    [
        { key: "source", title: "来源" },
        { key: "build", title: "构建与打包" },
        { key: "spk", title: "校验与发布" },
        { key: "dependencies", title: "依赖与归档" },
        { key: "control", title: "流程控制" },
        { key: "execution", title: "脚本与集成" },
        { key: "custom", title: "自定义节点" },
    ]
        .map((group) => ({
            ...group,
            items: props.items.filter(
                (item) =>
                    item.group === group.key &&
                    [item.title, item.description, group.title]
                        .join(" ")
                        .toLocaleLowerCase()
                        .includes(search.value),
            ),
        }))
        .filter((group) => group.items.length),
);

function toggleGroup(key: string) {
    if (openGroups.value.has(key)) openGroups.value.delete(key);
    else openGroups.value.add(key);
}

function groupIsOpen(key: string) {
    return Boolean(search.value) || openGroups.value.has(key);
}

const drag = ref<{
    key: string;
    title: string;
    pointer: number;
    startX: number;
    startY: number;
    x: number;
    y: number;
    active: boolean;
}>();

onMounted(() => {
    window.addEventListener("pointermove", move);
    window.addEventListener("pointerup", finish);
    window.addEventListener("pointercancel", cancel);
    window.addEventListener("blur", cancel);
});

onBeforeUnmount(() => {
    window.removeEventListener("pointermove", move);
    window.removeEventListener("pointerup", finish);
    window.removeEventListener("pointercancel", cancel);
    window.removeEventListener("blur", cancel);
    cancel();
});

function begin(event: PointerEvent, key: string, title: string) {
    if (event.button !== 0 || !event.isPrimary) return;
    (event.currentTarget as HTMLElement).setPointerCapture(event.pointerId);
    drag.value = {
        key,
        title,
        pointer: event.pointerId,
        startX: event.clientX,
        startY: event.clientY,
        x: event.clientX,
        y: event.clientY,
        active: false,
    };
}

function move(event: PointerEvent) {
    const gesture = drag.value;
    if (!gesture || gesture.pointer !== event.pointerId) return;
    if (
        !gesture.active &&
        Math.hypot(
            event.clientX - gesture.startX,
            event.clientY - gesture.startY,
        ) < 5
    )
        return;
    if (!gesture.active) emit("dragging", true);
    gesture.active = true;
    gesture.x = event.clientX;
    gesture.y = event.clientY;
}

function finish(event: PointerEvent) {
    const gesture = drag.value;
    if (!gesture || gesture.pointer !== event.pointerId) return;
    if (gesture.active) {
        emit("drop", gesture.key, event.clientX, event.clientY);
    } else {
        emit("add", gesture.key);
    }
    cancel();
}

function cancel() {
    if (drag.value?.active) emit("dragging", false);
    drag.value = undefined;
}
</script>

<template>
    <section class="node-library" aria-label="节点库">
        <header>
            <h3>节点库</h3>
            <button
                type="button"
                class="secondary library-create"
                :disabled="disabled"
                title="新建自定义节点"
                aria-label="新建自定义节点"
                @click="emit('create')"
            >
                ＋ 自定义
            </button>
        </header>
        <slot />
        <input
            v-model="query"
            class="library-search"
            type="search"
            placeholder="搜索节点"
            aria-label="搜索节点"
        />
        <p v-if="!groups.length" role="status">没有匹配的节点。</p>
        <div v-for="group in groups" :key="group.key" class="library-group">
            <button
                v-if="!search"
                type="button"
                class="secondary library-group-toggle"
                :aria-expanded="groupIsOpen(group.key)"
                @click="toggleGroup(group.key)"
            >
                <span aria-hidden="true">{{
                    groupIsOpen(group.key) ? "▾" : "▸"
                }}</span>
                <span>{{ group.title }}</span>
                <small>{{ group.items.length }}</small>
            </button>
            <h4 v-else>{{ group.title }}</h4>
            <ul v-if="groupIsOpen(group.key)">
                <li
                    v-for="item in group.items"
                    :key="item.key"
                    class="library-row"
                >
                    <button
                        type="button"
                        class="secondary library-item"
                        :data-library-key="item.key"
                        :disabled="disabled"
                        :title="item.description || item.title"
                        @pointerdown="begin($event, item.key, item.title)"
                        @click="$event.detail === 0 && emit('add', item.key)"
                    >
                        <span
                            class="marker"
                            :data-color="item.color"
                            aria-hidden="true"
                        ></span>
                        <span>{{ item.title }}</span>
                    </button>
                    <button
                        v-if="item.custom"
                        type="button"
                        class="secondary library-edit"
                        :disabled="disabled"
                        :aria-label="'编辑自定义节点 ' + item.title"
                        title="编辑自定义节点"
                        @click="emit('edit', item.key)"
                    >
                        <span aria-hidden="true">✎</span>
                    </button>
                </li>
            </ul>
        </div>
        <Teleport to="body">
            <div
                v-if="drag?.active"
                class="drag-preview"
                :style="{ left: drag.x + 'px', top: drag.y + 'px' }"
                aria-hidden="true"
            >
                {{ drag.title }}
            </div>
        </Teleport>
    </section>
</template>

<style scoped>
.node-library {
    min-width: 0;
    overflow: auto;
    padding: 17px 13px;
    background: #fff;
    border-inline-end: 1px solid #d4deea;
    overscroll-behavior: contain;
}
.node-library header {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 5px;
    margin: 0 0 12px;
}
.node-library h3 {
    margin: 0;
    font-size: 1.14rem;
    font-weight: 520;
    color: #1d3044;
}
.node-library p {
    margin: 5px 0 12px;
    color: #496970;
    font-size: 0.76rem;
}
.node-library ul {
    list-style: none;
    display: grid;
    gap: 2px;
    padding: 0 0 4px 10px;
    margin: 0;
}
.library-row {
    display: flex;
    min-width: 0;
    border: 1px solid transparent;
    border-radius: 7px;
}
.library-row:hover {
    background: #e9f3f0;
    border-color: #c7ddda;
}
.node-library .library-row button {
    border: 0;
    background: transparent;
    color: #253b50;
    font-weight: 500;
    padding: 7px 8px;
}
.library-item {
    display: flex;
    align-items: center;
    gap: 6px;
    flex: 1;
    min-width: 0;
    min-height: 30px;
    cursor: grab;
    touch-action: none;
    user-select: none;
    font-size: 0.84rem;
    text-align: left;
    white-space: normal;
}
.library-row .library-item {
    justify-content: flex-start;
}
.library-item span:last-child {
    overflow-wrap: anywhere;
}
.library-item:active {
    cursor: grabbing;
}
.library-edit {
    flex-shrink: 0;
    border-inline-start: 1px solid #e5eded !important;
}
.marker {
    width: 7px;
    height: 7px;
    flex: 0 0 7px;
    border-radius: 50%;
    background: #36788d;
}
.marker[data-color="purple"] {
    background: #775caf;
}
.marker[data-color="teal"] {
    background: #168374;
}
.marker[data-color="amber"] {
    background: #b77b23;
}
.library-search {
    width: 100%;
    min-width: 0;
    margin-bottom: 8px;
    font-size: 0.8rem;
}
.library-group h4 {
    margin: 0;
    padding: 8px 2px 5px;
    font-size: 0.77rem;
    color: #47666a;
}
.node-library button.library-group-toggle {
    width: 100%;
    display: grid;
    grid-template-columns: 10px minmax(0, 1fr) auto;
    align-items: center;
    gap: 5px;
    text-align: left;
    min-height: 34px;
    margin-block-start: 8px;
    padding: 5px 4px;
    font-size: 0.85rem;
    color: #536980;
    font-weight: 510;
    border: 0;
    background: transparent;
}
.node-library button.library-group-toggle:hover {
    background: #e9f3f0;
}
.library-group-toggle small {
    font-size: 0.7rem;
    color: #506970;
}
.library-create {
    min-height: 30px;
    padding: 4px 6px;
    font-size: 0.72rem;
    white-space: nowrap;
}
.drag-preview {
    position: fixed;
    z-index: 100;
    transform: translate(10px, 12px);
    pointer-events: none;
    border: 1px solid #258477;
    border-radius: 7px;
    background: #e8f6f2;
    color: #154e4d;
    padding: 9px 13px;
    font-size: 0.87rem;
    font-weight: 650;
    box-shadow: 0 4px 12px #143b3a26;
}
</style>
