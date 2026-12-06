<script setup lang="ts">
import { computed } from "vue";
import type {
    WorkflowComparison,
    WorkflowDecision,
    WorkflowValueType,
} from "../api/upstreamWorkflow";

const props = defineProps<{
    sources: {
        stepId: string;
        name: string;
        label: string;
        type: WorkflowValueType;
    }[];
}>();
const decision = defineModel<WorkflowDecision | null>();
const sources = computed(() =>
    props.sources.filter(({ type }) =>
        ["STRING", "NUMBER", "BOOLEAN"].includes(type),
    ),
);
const selected = computed(() =>
    sources.value.find(
        ({ stepId, name }) =>
            decision.value?.source.stepId === stepId &&
            decision.value.source.output === name,
    ),
);
const comparisons: {
    id: WorkflowComparison;
    title: string;
    type?: WorkflowValueType;
}[] = [
    { id: "EQ", title: "等于" },
    { id: "NE", title: "不等于" },
    { id: "CONTAINS", title: "包含", type: "STRING" },
    { id: "GT", title: "大于", type: "NUMBER" },
    { id: "GE", title: "大于或等于", type: "NUMBER" },
    { id: "LT", title: "小于", type: "NUMBER" },
    { id: "LE", title: "小于或等于", type: "NUMBER" },
];
const operators = computed(() =>
    comparisons.filter(
        (item) => !item.type || item.type === selected.value?.type,
    ),
);

function sourceKey(source?: { stepId: string; name: string }) {
    return source ? source.stepId + "/" + source.name : "";
}
function chooseSource(event: Event) {
    const value = (event.target as HTMLSelectElement).value;
    const source = sources.value.find((item) => sourceKey(item) === value);
    decision.value = source
        ? {
              source: { stepId: source.stepId, output: source.name },
              comparison: "EQ",
              expected: source.type === "BOOLEAN" ? true : null,
          }
        : null;
}
function chooseComparison(event: Event) {
    if (decision.value)
        decision.value.comparison = (event.target as HTMLSelectElement)
            .value as WorkflowComparison;
}
function chooseExpected(event: Event) {
    if (!selected.value || !decision.value) return;
    const input = event.target as HTMLInputElement;
    switch (selected.value.type) {
        case "NUMBER":
            decision.value.expected = Number.isFinite(input.valueAsNumber)
                ? input.valueAsNumber
                : null;
            break;
        case "BOOLEAN":
            decision.value.expected = input.value === "true";
            break;
        default:
            decision.value.expected = input.value;
    }
}
</script>

<template>
    <fieldset class="decision-config">
        <legend>比较规则</legend>
        <p v-if="!sources.length">
            连接声明了文本、数字或布尔输出的节点，然后选择要判断的值。
        </p>
        <template v-else>
            <label>
                前置输出
                <select :value="sourceKey(selected)" @change="chooseSource">
                    <option value="">选择输出</option>
                    <option
                        v-for="source in sources"
                        :key="sourceKey(source)"
                        :value="sourceKey(source)"
                    >
                        {{ source.label }}
                    </option>
                </select>
            </label>
            <template v-if="decision && selected">
                <label>
                    比较方式
                    <select
                        :value="decision.comparison"
                        @change="chooseComparison"
                    >
                        <option
                            v-for="item in operators"
                            :key="item.id"
                            :value="item.id"
                        >
                            {{ item.title }}
                        </option>
                    </select>
                </label>
                <label>
                    比较值
                    <select
                        v-if="selected.type === 'BOOLEAN'"
                        :value="String(decision.expected)"
                        @change="chooseExpected"
                    >
                        <option value="true">是（true）</option>
                        <option value="false">否（false）</option>
                    </select>
                    <input
                        v-else
                        :type="selected.type === 'NUMBER' ? 'number' : 'text'"
                        step="any"
                        :value="decision.expected ?? ''"
                        @input="chooseExpected"
                    />
                </label>
            </template>
        </template>
    </fieldset>
</template>

<style scoped>
.decision-config,
.decision-config label {
    min-width: 0;
    display: grid;
    gap: 8px;
}
.decision-config {
    border: 1px solid #c7d9db;
    border-radius: 8px;
    margin: 0;
    padding: 10px;
    gap: 12px;
}
.decision-config legend {
    padding: 0 4px;
}
.decision-config select {
    width: 100%;
    min-width: 0;
}
.decision-config p {
    margin: 0;
    color: #47666a;
    font-size: 0.8125rem;
}
</style>
