<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";

export type ContextAction = {
    id: string;
    title: string;
    shortcut?: string;
    disabled?: boolean;
    danger?: boolean;
};

const props = defineProps<{
    position?: { x: number; y: number };
    trigger?: HTMLElement;
    actions: ContextAction[];
    label: string;
    dark?: boolean;
}>();
const emit = defineEmits<{
    select: [id: string];
    dismiss: [restoreFocus: boolean];
}>();
const menu = ref<HTMLElement>();
const placement = ref({ left: "0px", top: "0px" });

function buttons() {
    return [
        ...(menu.value?.querySelectorAll<HTMLButtonElement>(
            "button:not(:disabled)",
        ) ?? []),
    ];
}

watch(
    () => props.position,
    async (position) => {
        if (!position) return;
        await nextTick();
        const box = menu.value?.getBoundingClientRect();
        if (!box) return;
        const anchor = props.trigger?.getBoundingClientRect();
        const x = anchor ? anchor.right - box.width : position.x;
        const y =
            anchor && position.y + box.height + 6 > window.innerHeight
                ? anchor.top - box.height - 4
                : position.y;
        placement.value = {
            left:
                Math.max(6, Math.min(x, window.innerWidth - box.width - 6)) +
                "px",
            top:
                Math.max(6, Math.min(y, window.innerHeight - box.height - 6)) +
                "px",
        };
        (buttons()[0] ?? menu.value)?.focus({ preventScroll: true });
    },
);

function dismissOutside(event: PointerEvent) {
    if (
        props.position &&
        event.target instanceof Node &&
        !props.trigger?.contains(event.target) &&
        !menu.value?.contains(event.target)
    ) {
        emit("dismiss", false);
    }
}

function dismissForResize() {
    if (props.position) emit("dismiss", false);
}

function dismissOnScroll(event: Event) {
    if (props.trigger && event.target !== menu.value) emit("dismiss", false);
}

function navigate(event: KeyboardEvent) {
    if (event.key === "Escape" || event.key === "Tab") {
        event.preventDefault();
        event.stopPropagation();
        emit("dismiss", true);
        return;
    }
    if (!["ArrowUp", "ArrowDown", "Home", "End"].includes(event.key)) return;
    const items = buttons();
    if (!items.length) return;
    const active = items.indexOf(document.activeElement as HTMLButtonElement);
    const next =
        event.key === "Home"
            ? 0
            : event.key === "End"
              ? items.length - 1
              : (active + (event.key === "ArrowDown" ? 1 : -1) + items.length) %
                items.length;
    event.preventDefault();
    items[next]?.focus();
}

onMounted(() => {
    document.addEventListener("pointerdown", dismissOutside, true);
    document.addEventListener("scroll", dismissOnScroll, true);
    window.addEventListener("resize", dismissForResize);
});

onBeforeUnmount(() => {
    document.removeEventListener("pointerdown", dismissOutside, true);
    document.removeEventListener("scroll", dismissOnScroll, true);
    window.removeEventListener("resize", dismissForResize);
});
</script>

<template>
    <div
        v-if="position"
        ref="menu"
        class="context-actions"
        :class="{ dark }"
        :style="placement"
        role="menu"
        tabindex="-1"
        :aria-label="label"
        @contextmenu.prevent
        @keydown="navigate"
    >
        <button
            v-for="action in actions"
            :key="action.id"
            type="button"
            class="secondary"
            :class="{ danger: action.danger }"
            role="menuitem"
            tabindex="-1"
            :disabled="action.disabled"
            @click="emit('select', action.id)"
        >
            <span>{{ action.title }}</span>
            <small v-if="action.shortcut">{{ action.shortcut }}</small>
        </button>
    </div>
</template>

<style scoped>
.context-actions {
    position: fixed;
    z-index: 150;
    display: grid;
    min-width: min(11.5rem, calc(100vw - 12px));
    max-width: calc(100vw - 12px);
    max-height: calc(100vh - 12px);
    overflow: auto;
    padding: 4px;
    border: 1px solid #c3d5d6;
    border-radius: 8px;
    background: #fff;
    box-shadow: 0 8px 24px #172b3d26;
    color: #214951;
}
.context-actions.dark {
    border-color: #536678;
    background: #233140;
    color: #e1edf5;
}
.context-actions button.secondary {
    display: flex;
    justify-content: space-between;
    gap: 18px;
    min-height: 32px;
    padding: 4px 9px;
    border: 0;
    border-radius: 5px;
    background: transparent;
    color: inherit;
    text-align: left;
    font-size: 0.82rem;
}
.context-actions button.secondary:not(:disabled):is(:hover, :focus-visible) {
    background: #eaf5f2;
}
.context-actions.dark
    button.secondary:not(:disabled):is(:hover, :focus-visible) {
    background: #395469;
}
.context-actions button.secondary:disabled {
    background: transparent !important;
    color: inherit;
    opacity: 0.5;
    cursor: default;
}
.context-actions button.secondary.danger {
    color: #a33b34;
}
.context-actions small {
    opacity: 0.8;
    white-space: nowrap;
}
</style>
