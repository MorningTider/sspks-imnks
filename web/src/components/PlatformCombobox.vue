<script setup lang="ts">
import { computed, nextTick, ref, useId, watch } from "vue";
import { useOptionPopup } from "../utils/useOptionPopup";

defineOptions({ inheritAttrs: false });

const props = defineProps<{
    options: readonly (readonly [value: string, label: string])[];
    disabled?: boolean;
}>();
const emit = defineEmits<{ keydown: [event: KeyboardEvent] }>();
const value = defineModel<string>({ required: true });
const listId = useId();
const input = ref<HTMLInputElement>();
const list = ref<HTMLElement>();
const open = ref(false);
const composing = ref(false);
const active = ref(-1);
const { target } = useOptionPopup(input, list, closeList);

const matches = computed(() => {
    const query = value.value.trim().toLowerCase();
    return props.options.filter(
        ([id, label]) =>
            id.toLowerCase().includes(query) ||
            label.toLowerCase().includes(query),
    );
});
const expanded = computed(
    () => open.value && !composing.value && matches.value.length > 0,
);

watch(() => props.disabled, closeList);
watch(matches, () => {
    active.value = -1;
    if (list.value) list.value.scrollTop = 0;
});

function optionId(index: number) {
    return `${listId}-option-${index}`;
}

function openList() {
    if (input.value?.matches(":enabled") && !input.value.readOnly)
        open.value = true;
}

function closeList() {
    open.value = false;
    active.value = -1;
}

function choose(index: number) {
    const option = matches.value[index];
    if (!option || !input.value?.matches(":enabled")) return;
    value.value = option[0];
    closeList();
}

function handleKey(event: KeyboardEvent) {
    if (event.isComposing || composing.value || event.keyCode === 229) return;
    if (event.key === "Escape" && expanded.value) {
        event.preventDefault();
        event.stopPropagation();
        closeList();
    } else if (event.key === "Enter" && expanded.value && active.value >= 0) {
        event.preventDefault();
        event.stopPropagation();
        choose(active.value);
    } else if (
        (event.key === "ArrowDown" || event.key === "ArrowUp") &&
        matches.value.length &&
        !input.value?.readOnly
    ) {
        event.preventDefault();
        openList();
        const last = matches.value.length - 1;
        active.value =
            event.key === "ArrowDown"
                ? Math.min(active.value + 1, last)
                : active.value < 0
                  ? last
                  : Math.max(0, active.value - 1);
        void nextTick(() => {
            list.value?.children[active.value]?.scrollIntoView({
                block: "nearest",
            });
        });
    } else {
        emit("keydown", event);
    }
}
</script>

<template>
    <div class="platform-combobox">
        <input
            ref="input"
            v-bind="$attrs"
            v-model="value"
            :disabled="disabled"
            role="combobox"
            autocomplete="off"
            aria-autocomplete="list"
            :aria-expanded="expanded"
            :aria-controls="expanded ? listId : undefined"
            :aria-activedescendant="
                expanded && matches[active] ? optionId(active) : undefined
            "
            @focus="openList"
            @click="openList"
            @blur="closeList"
            @input="openList"
            @compositionstart="composing = true"
            @compositionend="composing = false"
            @keydown="handleKey"
        />
        <Teleport v-if="expanded" :to="target">
            <ul
                :id="listId"
                ref="list"
                popover="manual"
                class="platform-combobox-options"
                role="listbox"
                aria-label="匹配选项"
                @mousedown.prevent
            >
                <li
                    v-for="([id, label], index) in matches"
                    :id="optionId(index)"
                    :key="id + '/' + index"
                    role="option"
                    :aria-selected="active === index"
                    @click="choose(index)"
                >
                    <span>{{ id }}</span>
                    <small v-if="label && label !== id">{{ label }}</small>
                </li>
            </ul>
        </Teleport>
    </div>
</template>

<style scoped>
.platform-combobox {
    min-inline-size: 0;
}
.platform-combobox input {
    width: 100%;
    min-width: 0;
}
.platform-combobox-options {
    position: fixed;
    z-index: 10000;
    inset: auto;
    box-sizing: border-box;
    overflow: auto;
    overscroll-behavior: contain;
    margin: 0;
    padding: 5px;
    border: 1px solid #c4d8d9;
    border-radius: 10px;
    background: #fff;
    color: #16343d;
    box-shadow: 0 8px 24px #183f4626;
    list-style: none;
    font-size: 14px;
    line-height: 1.45;
    text-align: left;
}
.platform-combobox-options li {
    display: grid;
    gap: 2px;
    padding: 7px 10px;
    border-radius: 5px;
    cursor: pointer;
    overflow-wrap: anywhere;
}
.platform-combobox-options li:hover {
    background: #eff8f6;
}
.platform-combobox-options li[aria-selected="true"] {
    background: #e1f3ef;
    color: #16554f;
}
.platform-combobox-options small {
    color: #4d6972;
}
@media (forced-colors: active) {
    .platform-combobox-options li:is(:hover, [aria-selected="true"]) {
        outline: 1px solid Highlight;
    }
}
</style>
