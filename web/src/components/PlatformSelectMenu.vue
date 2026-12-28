<script setup lang="ts">
import {
    computed,
    nextTick,
    onMounted,
    onUnmounted,
    ref,
    shallowRef,
} from "vue";
import { useOptionPopup } from "../utils/useOptionPopup";

// 保留原控件作为唯一表单值和焦点来源。显式列表框和多选框不弹出菜单。
const anchor = shallowRef<HTMLSelectElement>();
const menu = ref<HTMLElement>();
const { target } = useOptionPopup(anchor, menu, close);
const items = shallowRef<ReturnType<typeof readOptions>>([]);
const active = ref(-1);
const selected = ref(-1);
const menuId = "platform-select-menu";
let observer: MutationObserver | undefined;
let frame = 0;
let prefix = "";
let typedAt = 0;
const enabled = computed(() => items.value.filter((item) => !item.disabled));
function dropdown(el: EventTarget | null): el is HTMLSelectElement {
    return (
        el instanceof HTMLSelectElement &&
        el.size <= 1 &&
        !el.multiple &&
        !el.matches(":disabled")
    );
}
function readOptions(select: HTMLSelectElement) {
    let previous: HTMLOptGroupElement | null = null;
    return Array.from(select.options).flatMap((option) => {
        const group = option.closest("optgroup");
        if (option.hidden || group?.hidden) return [];
        const heading = group !== previous ? group?.label : undefined;
        previous = group;
        return [
            {
                index: option.index,
                label: option.label,
                heading,
                disabled: option.matches(":disabled") || !!group?.disabled,
            },
        ];
    });
}
function close() {
    const el = anchor.value;
    if (!el) return;
    observer?.disconnect();
    cancelAnimationFrame(frame);
    el.removeAttribute("aria-controls");
    el.removeAttribute("aria-expanded");
    el.removeAttribute("aria-activedescendant");
    anchor.value = undefined;
    prefix = "";
    items.value = [];
}
function highlight(index: number, scroll = true) {
    active.value = index;
    if (index < 0) {
        anchor.value?.removeAttribute("aria-activedescendant");
        return;
    }
    const id = menuId + "-" + index;
    anchor.value?.setAttribute("aria-activedescendant", id);
    if (scroll)
        void nextTick(() =>
            document.getElementById(id)?.scrollIntoView({ block: "nearest" }),
        );
}
function synchronize() {
    const el = anchor.value;
    if (!el || !dropdown(el)) return close();
    items.value = readOptions(el);
    selected.value = el.selectedIndex;
    highlight(
        enabled.value.find((item) => item.index === selected.value)?.index ??
            enabled.value[0]?.index ??
            -1,
    );
}
// v-model 更新 selectedIndex 时不产生 DOM 属性变更，仅展开期间核对当前选中项。
function checkSelection() {
    const el = anchor.value;
    if (!el || !el.isConnected || !dropdown(el)) return close();
    if (el.selectedIndex !== selected.value) synchronize();
    frame = requestAnimationFrame(checkSelection);
}
function open(el: HTMLSelectElement) {
    close();
    el.focus({ preventScroll: true });
    anchor.value = el;
    el.setAttribute("aria-controls", menuId);
    el.setAttribute("aria-expanded", "true");
    synchronize();
    frame = requestAnimationFrame(checkSelection);
    observer = new MutationObserver(synchronize);
    observer.observe(el, {
        childList: true,
        subtree: true,
        characterData: true,
        attributes: true,
        attributeFilter: [
            "hidden",
            "disabled",
            "selected",
            "label",
            "multiple",
            "size",
        ],
    });
}
function choose(index: number) {
    const el = anchor.value;
    if (!el || !dropdown(el)) return close();
    const option = el.options[index];
    if (!option || option.matches(":disabled") || option.closest("[hidden]"))
        return;
    close();
    if (el.selectedIndex === index) return;
    el.selectedIndex = index;
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
}
function dismiss(event: Event) {
    if (
        anchor.value &&
        event.target !== anchor.value &&
        !menu.value?.contains(event.target as Node)
    )
        close();
}
function preventNative(event: MouseEvent) {
    if (event.button !== 0 || !dropdown(event.target)) return;
    event.preventDefault();
    event.target.focus({ preventScroll: true });
}
function toggle(event: MouseEvent) {
    if (!dropdown(event.target) || event.button !== 0) return;
    event.preventDefault();
    if (event.target === anchor.value) close();
    else open(event.target);
}
function keydown(event: KeyboardEvent) {
    const el = event.target;
    if (!dropdown(el) || event.isComposing || event.metaKey || event.ctrlKey)
        return;
    const key = event.key;
    const expanded = el === anchor.value;
    if (key === "Tab") return close();
    const confirm = key === "Enter" || key === " ";
    const toggleKey =
        key === "F4" ||
        (event.altKey && (key === "ArrowUp" || key === "ArrowDown"));
    const steps: Record<string, number> = {
        ArrowUp: -1,
        ArrowDown: 1,
        ArrowLeft: -1,
        ArrowRight: 1,
        PageUp: -8,
        PageDown: 8,
        Home: -Infinity,
        End: Infinity,
    };
    const character = key.length === 1 && !event.altKey;
    if (
        !(key === "Escape" && expanded) &&
        !toggleKey &&
        !confirm &&
        !Object.hasOwn(steps, key) &&
        !character
    )
        return;
    event.preventDefault();
    event.stopPropagation();
    if (key === "Escape" || (expanded && toggleKey)) return close();
    if (!expanded) open(el);
    if (confirm || toggleKey) {
        if (expanded && active.value >= 0) choose(active.value);
        return;
    }
    const rows = enabled.value;
    if (!rows.length) return;
    const current = rows.findIndex((item) => item.index === active.value);
    if (character) {
        const letter = key.toLocaleLowerCase();
        prefix =
            event.timeStamp - typedAt > 650 || prefix === letter
                ? letter
                : prefix + letter;
        typedAt = event.timeStamp;
        const offset = current + (prefix.length === 1 ? 1 : 0);
        const match = [...rows.slice(offset), ...rows.slice(0, offset)].find(
            (row) => row.label.toLocaleLowerCase().startsWith(prefix),
        );
        if (match) highlight(match.index);
        return;
    }
    highlight(
        rows[Math.max(0, Math.min(rows.length - 1, current + steps[key]))]
            .index,
    );
}
function blur(event: FocusEvent) {
    if (event.target === anchor.value) close();
}
onMounted(() => {
    document.addEventListener("pointerdown", dismiss, true);
    document.addEventListener("mousedown", preventNative, true);
    document.addEventListener("click", toggle, true);
    document.addEventListener("keydown", keydown, true);
    document.addEventListener("focusout", blur, true);
    window.addEventListener("blur", close);
});
onUnmounted(() => {
    close();
    document.removeEventListener("pointerdown", dismiss, true);
    document.removeEventListener("mousedown", preventNative, true);
    document.removeEventListener("click", toggle, true);
    document.removeEventListener("keydown", keydown, true);
    document.removeEventListener("focusout", blur, true);
    window.removeEventListener("blur", close);
});
</script>
<template>
    <Teleport v-if="anchor" :to="target">
        <div
            :id="menuId"
            ref="menu"
            popover="manual"
            class="platform-select-options"
            role="listbox"
            aria-label="可选项"
            @mousedown.prevent
        >
            <div v-if="!items.length" class="heading">暂无选项</div>
            <template v-for="item in items" :key="item.index">
                <div v-if="item.heading" class="heading">
                    {{ item.heading }}
                </div>
                <div
                    role="option"
                    :id="menuId + '-' + item.index"
                    :aria-selected="item.index === selected"
                    :aria-disabled="item.disabled"
                    :class="{ active: item.index === active }"
                    @pointermove="
                        !item.disabled && highlight(item.index, false)
                    "
                    @click.stop="choose(item.index)"
                >
                    {{ item.label }}
                    <svg
                        v-if="item.index === selected"
                        width="16"
                        height="16"
                        viewBox="0 0 16 16"
                        fill="none"
                        aria-hidden="true"
                    >
                        <path
                            d="M3 8l3.2 3.3L13 4.5"
                            stroke="currentColor"
                            stroke-width="1.8"
                            stroke-linecap="round"
                            stroke-linejoin="round"
                        />
                    </svg>
                </div>
            </template>
        </div>
    </Teleport>
</template>
<style scoped>
.platform-select-options {
    position: fixed;
    z-index: 10000;
    inset: auto;
    margin: 0;
    box-sizing: border-box;
    overflow: auto;
    overscroll-behavior: contain;
    padding: 5px;
    border: 1px solid #c4d8d9;
    border-radius: 10px;
    background: white;
    color: #16343d;
    box-shadow: 0 8px 24px #183f4626;
    text-align: left;
    font-size: 14px;
    line-height: 1.45;
    overflow-wrap: anywhere;
}
.heading {
    font-size: 12px;
    color: #516a74;
    padding: 8px 10px 4px;
    font-weight: 600;
}
[role="option"] {
    position: relative;
    min-height: 34px;
    box-sizing: border-box;
    padding: 7px 34px 7px 10px;
    border-radius: 5px;
    cursor: pointer;
}
[role="option"].active {
    background: #eff8f6;
    box-shadow: inset 0 0 0 1px #99cfc7;
}
[role="option"][aria-selected="true"] {
    background: #e1f3ef;
    color: #16554f;
    font-weight: 600;
}
[role="option"][aria-disabled="true"] {
    color: #81929a;
    cursor: not-allowed;
}
svg {
    position: absolute;
    right: 10px;
    top: calc(50% - 8px);
}
@media (forced-colors: active) {
    [role="option"].active {
        outline: 1px solid Highlight;
    }
}
</style>
