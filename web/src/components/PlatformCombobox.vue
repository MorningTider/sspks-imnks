<script setup lang="ts">
import { computed, nextTick, ref, useId } from "vue";

defineOptions({ inheritAttrs: false });

const props = defineProps<{
    options: readonly (readonly [value: string, label: string])[];
}>();
const value = defineModel<string>({ required: true });
const listId = useId();
const list = ref<HTMLElement>();
const open = ref(false);
const active = ref(-1);

const matches = computed(() => {
    const query = value.value.trim().toLowerCase();
    return props.options.filter(
        ([id, label]) =>
            id.toLowerCase().includes(query) ||
            label.toLowerCase().includes(query),
    );
});
const expanded = computed(() => open.value && matches.value.length > 0);

function optionId(index: number) {
    return `${listId}-option-${index}`;
}

function openList() {
    open.value = true;
}

function closeList() {
    open.value = false;
    active.value = -1;
}

function updateSuggestions() {
    active.value = -1;
    openList();
}

function choose(index: number) {
    const option = matches.value[index];
    if (!option) return;
    value.value = option[0];
    closeList();
}

function handleKey(event: KeyboardEvent) {
    if (event.isComposing) return;
    if (event.key === "Escape" && expanded.value) {
        event.preventDefault();
        event.stopPropagation();
        closeList();
    } else if (event.key === "Enter" && expanded.value && active.value >= 0) {
        event.preventDefault();
        choose(active.value);
    } else if (
        (event.key === "ArrowDown" || event.key === "ArrowUp") &&
        matches.value.length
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
    }
}
</script>

<template>
    <div class="platform-combobox">
        <input
            v-bind="$attrs"
            v-model="value"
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
            @input="updateSuggestions"
            @keydown="handleKey"
        />
        <ul
            v-if="expanded"
            :id="listId"
            ref="list"
            class="platform-combobox-options"
            role="listbox"
            aria-label="匹配选项"
        >
            <li
                v-for="([id, label], index) in matches"
                :id="optionId(index)"
                :key="id"
                role="option"
                :aria-selected="active === index"
                @mousedown.prevent
                @click="choose(index)"
            >
                <span>{{ id }}</span>
                <small v-if="label">{{ label }}</small>
            </li>
        </ul>
    </div>
</template>

<style scoped>
.platform-combobox {
    position: relative;
    min-inline-size: 0;
}
.platform-combobox-options {
    position: absolute;
    z-index: 4;
    inset: calc(100% + 4px) 0 auto;
    display: grid;
    max-block-size: min(16rem, 40dvh);
    overflow: auto;
    margin: 0;
    padding: 4px;
    border: 1px solid #c4d8d9;
    border-radius: 9px;
    background: #fff;
    color: #16343d;
    box-shadow: 0 8px 24px #183f4626;
    list-style: none;
}
.platform-combobox-options li {
    display: grid;
    gap: 2px;
    padding: 7px 10px;
    border-radius: 5px;
    cursor: pointer;
    overflow-wrap: anywhere;
}
.platform-combobox-options li:is(:hover, [aria-selected="true"]) {
    background: #e1f3ef;
    color: #16554f;
}
.platform-combobox-options small {
    color: #4d6972;
}
</style>
