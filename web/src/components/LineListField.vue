<script setup lang="ts">
import { computed, nextTick, ref, useId, watch } from "vue";

const props = defineProps<{
    label: string;
    modelValue: string;
    placeholder?: string;
    maxRows?: number;
    maxlength?: number;
    disabled?: boolean;
    required?: boolean;
}>();
const emit = defineEmits<{
    "update:modelValue": [value: string];
    change: [value: string];
}>();
const titleId = useId();
const field = ref<HTMLElement>();
const error = ref("");
let sequence = 0;
function row(value: string) {
    return { id: sequence++, value };
}
function parse(value: string) {
    const lines = value.split(/\r\n?|\n/).filter((line) => line.trim());
    return lines.length ? lines.map(row) : [row("")];
}
// 空白行只留在编辑器内。输入、删除中间项时保留其他输入框的身份和焦点。
const rows = ref(parse(props.modelValue));
const filled = computed(() => rows.value.filter((item) => item.value.trim()));
const count = computed(() =>
    rows.value.length === 1 && !filled.value.length ? 0 : rows.value.length,
);
function serialize() {
    return filled.value.map((item) => item.value).join("\n");
}
watch(
    () => props.modelValue,
    (value) => {
        // 部分表单将每项去掉首尾空格后回传，不应打断正在输入的参数。
        if (
            value === serialize() ||
            value === filled.value.map((item) => item.value.trim()).join("\n")
        )
            return;
        rows.value = parse(value);
        error.value = "";
    },
);

async function focusRow(index: number) {
    await nextTick();
    field.value?.querySelectorAll("input")[index]?.focus();
}
function add() {
    rows.value.push(row(""));
    error.value = "";
    focusRow(rows.value.length - 1);
}
function input() {
    error.value = "";
    emit("update:modelValue", serialize());
}
function commit() {
    emit("change", serialize());
}
function remove(index: number) {
    if (rows.value.length === 1) rows.value[0].value = "";
    else rows.value.splice(index, 1);
    input();
    commit();
    focusRow(Math.min(index, rows.value.length - 1));
}
function preventSubmit(event: KeyboardEvent) {
    if (!event.isComposing) event.preventDefault();
}
function paste(event: ClipboardEvent, index: number) {
    const text = event.clipboardData?.getData("text/plain");
    if (!text) return;
    const multiline = /[\r\n]/.test(text);
    if (!multiline && !props.maxlength) return;
    // 兼容整段旧配置。阻止单行输入框把多项拼在一起，超限时保留原值。
    if (multiline) event.preventDefault();
    const target = event.target as HTMLInputElement;
    const lines = multiline
        ? text.split(/\r\n?|\n/).filter((line) => line.trim())
        : [text];
    if (!lines.length) return;
    lines[0] = target.value.slice(0, target.selectionStart ?? 0) + lines[0];
    lines[lines.length - 1] += target.value.slice(
        target.selectionEnd ?? target.value.length,
    );
    if (props.maxRows && rows.value.length - 1 + lines.length > props.maxRows) {
        error.value = "最多可添加 " + props.maxRows + " 项，本次未粘贴。";
        return;
    }
    const limit = props.maxlength;
    if (limit && lines.some((line) => line.length > limit)) {
        event.preventDefault();
        error.value = "每项最多 " + limit + " 个字符，本次未粘贴。";
        return;
    }
    if (!multiline) return;
    rows.value.splice(index, 1, ...lines.map(row));
    input();
    commit();
    focusRow(index + lines.length - 1);
}
</script>

<template>
    <div ref="field" class="line-list" role="group" :aria-labelledby="titleId">
        <div class="list-head">
            <span :id="titleId">{{ label }}</span>
            <small v-if="maxRows">{{ count }} / {{ maxRows }}</small>
            <button
                type="button"
                class="secondary add"
                :aria-label="'添加' + label"
                :title="'添加' + label"
                :disabled="
                    disabled || (maxRows != null && rows.length >= maxRows)
                "
                @click="add"
            >
                <svg
                    aria-hidden="true"
                    width="18"
                    height="18"
                    viewBox="0 0 18 18"
                >
                    <path d="M3 9h12M9 3v12" />
                </svg>
            </button>
        </div>
        <div class="list-body">
            <div v-for="(item, index) in rows" :key="item.id" class="list-row">
                <input
                    v-model="item.value"
                    type="text"
                    :aria-label="label + ' 第 ' + (index + 1) + ' 项'"
                    :placeholder="placeholder"
                    :maxlength="maxlength"
                    :required="required && !index && !filled.length"
                    :disabled="disabled"
                    spellcheck="false"
                    autocomplete="off"
                    @input="input"
                    @change="commit"
                    @keydown.enter="preventSubmit"
                    @paste="paste($event, index)"
                />
                <button
                    class="secondary remove"
                    type="button"
                    :disabled="disabled || (rows.length === 1 && !item.value)"
                    :aria-label="'移除' + label + ' 第 ' + (index + 1) + ' 项'"
                    :title="'移除第 ' + (index + 1) + ' 项'"
                    @click="remove(index)"
                >
                    <svg
                        aria-hidden="true"
                        width="18"
                        height="18"
                        viewBox="0 0 18 18"
                    >
                        <path d="M3 9h12" />
                    </svg>
                </button>
            </div>
        </div>
        <small v-if="error" role="alert">{{ error }}</small>
    </div>
</template>

<style scoped>
.line-list,
.list-body,
.list-row {
    display: grid;
    min-width: 0;
    gap: 8px;
    align-content: start;
    font-size: 14px;
    font-weight: 400;
}
.list-body {
    max-height: min(20rem, 45vh);
    overflow-y: auto;
    margin: -5px;
    padding: 5px;
}
.list-head {
    display: flex;
    align-items: center;
    gap: 8px;
    font-weight: 600;
    overflow-wrap: anywhere;
}
.list-head small {
    color: #506973;
    font-size: 12px;
    white-space: nowrap;
    font-weight: 400;
}
.list-row {
    grid-template-columns: minmax(0, 1fr) auto;
}
@media (max-width: 400px) {
    .list-row input[type="text"] {
        padding-inline: 6px;
        letter-spacing: -0.15px;
    }
}
.line-list button.secondary {
    width: var(--admin-control-height, 40px);
    flex: none;
    padding: 0;
}
.line-list .add {
    margin-left: auto;
    color: #076b63;
    background: #e9f6f3;
    border-color: #9acbc3;
}
.line-list .remove:enabled:hover {
    color: #9d3530;
    background: #fff4f2;
    border-color: #e0aaa5;
}
svg {
    stroke: currentColor;
    stroke-width: 2;
    stroke-linecap: round;
}
[role="alert"] {
    color: #9d3530;
}
</style>
