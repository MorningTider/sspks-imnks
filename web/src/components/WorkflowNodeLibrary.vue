<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";

const props = defineProps<{
    items: {
        key: string;
        title: string;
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
const spkOpen = ref(false);
const groups = computed(() => {
    const search = query.value.trim().toLocaleLowerCase();
    return [
        { key: "general", title: "通用节点" },
        { key: "custom", title: "自定义节点" },
        { key: "spk", title: "SPK 专用" },
    ]
        .map((group) => ({
            ...group,
            items: props.items.filter(
                (item) =>
                    item.group === group.key &&
                    (!search ||
                        item.title.toLocaleLowerCase().includes(search)),
            ),
        }))
        .filter((group) => group.items.length);
});

function toggleSpk() {
    spkOpen.value = !spkOpen.value;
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
            <p>拖到画布，或点击添加</p>
        </header>
        <slot />
        <input
            v-model="query"
            class="library-search"
            type="search"
            placeholder="搜索节点"
            aria-label="搜索节点"
        />
        <button
            type="button"
            class="secondary library-create"
            :disabled="disabled"
            @click="emit('create')"
        >
            ＋ 自定义节点
        </button>
        <p v-if="!groups.length" role="status">没有匹配的节点。</p>
        <div v-for="group in groups" :key="group.key" class="library-group">
            <button
                v-if="group.key === 'spk'"
                type="button"
                class="secondary library-group-toggle"
                :aria-expanded="spkOpen || Boolean(query.trim())"
                @click="toggleSpk"
            >
                {{ group.title }}
                <span aria-hidden="true">{{
                    spkOpen || query.trim() ? "▾" : "▸"
                }}</span>
            </button>
            <h4 v-else>{{ group.title }}</h4>
            <ul v-if="group.key !== 'spk' || spkOpen || query.trim()">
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
                        :title="'添加 ' + item.title"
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
    padding: 14px 10px;
    background: #f7fbfb;
    border-inline-end: 1px solid #d4e0e1;
}
.node-library header {
    display: block;
    margin: 0;
    padding: 0 2px;
}
.node-library h3 {
    margin: 0;
    font-size: 0.95rem;
}
.node-library p {
    margin: 5px 0 12px;
    color: #496970;
    font-size: 0.76rem;
}
.node-library ul {
    list-style: none;
    display: grid;
    gap: 5px;
    padding: 0;
    margin: 0;
}
.library-row {
    display: flex;
    min-width: 0;
    background: #fff;
    border: 1px solid #cfdfdf;
    border-radius: 7px;
}
.library-row:hover {
    border-color: #689e97;
}
.node-library .library-row button {
    border: 0;
    background: transparent;
    color: #214951;
    padding: 7px 8px;
}
.library-item {
    display: flex;
    align-items: center;
    gap: 6px;
    flex: 1;
    min-width: 0;
    min-height: 34px;
    cursor: grab;
    touch-action: none;
    user-select: none;
    font-size: 0.77rem;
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
    width: 6px;
    height: 16px;
    flex: 0 0 6px;
    border-radius: 2px;
    background: #36788d;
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
    font-size: 0.8rem;
}
.library-group h4,
.library-group-toggle {
    margin: 0;
    padding: 11px 2px 5px;
    font-size: 0.77rem;
    color: #47666a;
}
.node-library button.library-group-toggle {
    width: 100%;
    display: flex;
    justify-content: space-between;
    min-height: 28px;
    border: 0;
    background: transparent;
}
.library-create {
    width: 100%;
    margin-top: 7px;
    padding: 6px;
    font-size: 0.78rem;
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
