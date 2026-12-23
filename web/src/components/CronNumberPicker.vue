<script setup lang="ts">
import { computed } from "vue";
import { weekdays } from "../utils/workflowCron";

const props = defineProps<{
    label: string;
    field: "hour" | "minute" | "day" | "month" | "weekday";
    modelValue: string;
    disabled: boolean;
}>();
const emit = defineEmits<{ "update:modelValue": [value: string] }>();
const sizes = { hour: 24, minute: 60, day: 31, month: 12, weekday: 7 };
const clock = computed(
    () => props.field === "hour" || props.field === "minute",
);
const selected = computed(() => props.modelValue.split(",").map(Number));
const options = computed(() =>
    Array.from({ length: sizes[props.field] }, (_, i) =>
        clock.value ? i : i + 1,
    ),
);
function title(n: number) {
    if (props.field === "weekday") return "周" + weekdays[n - 1];
    return clock.value ? String(n).padStart(2, "0") : String(n);
}
function toggle(n: number) {
    const values = new Set(selected.value);
    if (values.has(n)) values.delete(n);
    else values.add(n);
    if (values.size)
        emit("update:modelValue", [...values].sort((a, b) => a - b).join(","));
}
</script>

<template>
    <details class="number-picker" :open="field === 'weekday'">
        <summary>{{ label }} · {{ selected.map(title).join("、") }}</summary>
        <div
            class="choices"
            :class="{ week: field === 'weekday' }"
            role="group"
            :aria-label="label"
        >
            <button
                v-for="n in options"
                :key="n"
                type="button"
                class="secondary"
                :aria-pressed="selected.includes(n)"
                :disabled="
                    disabled || (selected.length === 1 && selected[0] === n)
                "
                @click="toggle(n)"
            >
                {{ title(n) }}
            </button>
        </div>
        <small>可多选，至少保留一项。</small>
    </details>
</template>

<style scoped>
.number-picker {
    min-width: 0;
    padding: 7px 9px;
    border: 1px solid #c8dbdc;
    border-radius: 8px;
    font-size: 0.875rem;
    overflow-wrap: anywhere;
}
.number-picker summary {
    cursor: pointer;
    color: #28575b;
}
.choices {
    margin: 8px 0;
    display: grid;
    grid-template-columns: repeat(6, minmax(0, 1fr));
    gap: 3px;
}
.choices.week {
    grid-template-columns: repeat(7, minmax(0, 1fr));
}
.choices button {
    font-size: 0.8125rem;
    padding: 5px 0;
    min-height: 30px;
    min-width: 0;
}
.choices button[aria-pressed="true"] {
    background: #0c746b;
    color: white;
    opacity: 1;
}
</style>
