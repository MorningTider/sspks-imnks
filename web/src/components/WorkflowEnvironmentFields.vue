<script setup lang="ts">
import { computed } from "vue";
import type {
    WorkflowDependency,
    WorkflowStep,
    WorkflowValuePort,
} from "../api/upstreamWorkflow";
import {
    dependencyPorts,
    dependencyTypes,
    resourceLabels,
    bindingChoices,
} from "../utils/workflowResources";
import WorkflowPortBindings from "./WorkflowPortBindings.vue";

const props = defineProps<{
    pythonDefaults: Record<string, string>;
    sources: (WorkflowValuePort & { stepId: string; label: string })[];
}>();
const step = defineModel<WorkflowStep>({ required: true });
const emit = defineEmits<{
    removePort: [name: string];
    renamePort: [from: string, to: string];
}>();
const dependencies = computed(() => step.value.settings?.dependencies ?? []);
const error = computed(
    () =>
        new Set(dependencies.value.map((item) => item.name)).size !==
        dependencies.value.length,
);
const kinds = Object.keys(dependencyTypes) as WorkflowDependency["kind"][];

function add() {
    let number = 1;
    while (
        dependencies.value.some((item) => item.name === "dependency" + number)
    )
        number++;
    const item: WorkflowDependency = {
        name: "dependency" + number,
        kind: "NPM",
    };
    step.value.settings = {
        ...step.value.settings,
        dependencies: [...dependencies.value, item],
    };
    addDefaults(item);
}

function addDefaults(item: WorkflowDependency) {
    const values = step.value.values?.inputs ?? [];
    const defaults: Record<string, string> =
        item.kind === "PYTHON"
            ? props.pythonDefaults
            : dependencyTypes[item.kind].defaults;
    step.value.values = {
        inputs: [
            ...values,
            ...Object.entries(defaults).map(([name, literal]) => ({
                name: item.name + "-" + name,
                type: "STRING" as const,
                literal,
            })),
        ],
        outputs: [],
    };
}

function remove(item: WorkflowDependency) {
    clearInputs(item);
    step.value.settings = {
        dependencies: dependencies.value.filter(
            (existing) => existing.name !== item.name,
        ),
    };
    emit("removePort", item.name);
}

function clearInputs(item: WorkflowDependency) {
    if (step.value.values)
        step.value.values.inputs = step.value.values.inputs.filter(
            (port) => !port.name.startsWith(item.name + "-"),
        );
}

function rename(item: WorkflowDependency, event: Event) {
    const field = event.target as HTMLInputElement;
    const name = field.value.trim();
    if (name === item.name) return;
    if (
        !/^[a-zA-Z][a-zA-Z0-9_]{0,14}$/.test(name) ||
        dependencies.value.some((other) => other.name === name)
    ) {
        field.setCustomValidity(
            "使用唯一名称，以字母开头，最多 15 个字母、数字或下划线。",
        );
        field.reportValidity();
        field.value = item.name;
        field.setCustomValidity("");
        return;
    }
    const oldName = item.name;
    for (const port of step.value.values?.inputs ?? []) {
        if (port.name.startsWith(oldName + "-"))
            port.name = name + port.name.slice(oldName.length);
    }
    item.name = name;
    emit("renamePort", oldName, name);
}

function changeKind(item: WorkflowDependency, event: Event) {
    clearInputs(item);
    item.kind = (event.target as HTMLSelectElement)
        .value as WorkflowDependency["kind"];
    addDefaults(item);
}

function labels(item: WorkflowDependency) {
    return Object.fromEntries(
        dependencyTypes[item.kind].inputs.map(({ name }) => [
            item.name + "-" + name,
            resourceLabels[name],
        ]),
    );
}

function choices(item: WorkflowDependency) {
    return Object.fromEntries(
        Object.entries(bindingChoices).map(([name, items]) => [
            item.name + "-" + name,
            items,
        ]),
    );
}
</script>

<template>
    <p v-if="error" role="alert">请为每项依赖使用唯一的名称。</p>
    <fieldset
        v-for="item in dependencies"
        :key="item.name"
        class="environment-row"
    >
        <legend>{{ item.name }}</legend>
        <label
            >依赖名称
            <input
                :value="item.name"
                maxlength="15"
                @change="rename(item, $event)"
        /></label>
        <label>
            依赖类型
            <select
                aria-label="依赖类型"
                :value="item.kind"
                @change="changeKind(item, $event)"
            >
                <option v-for="kind in kinds" :key="kind" :value="kind">
                    {{ dependencyTypes[kind].label }}
                </option>
            </select>
        </label>
        <p v-if="item.kind === 'PYTHON'" class="muted">
            新增时按流程架构及 Python 版本锁预填。请确认目标平台和 CPython
            ABI，未确定的值需手动指定或绑定输入。
        </p>
        <WorkflowPortBindings
            v-model="step.values"
            :inputs="dependencyPorts(item)"
            :sources="sources"
            :hints="labels(item)"
            :choices="choices(item)"
        />
        <button type="button" class="secondary" @click="remove(item)">
            移除依赖
        </button>
    </fieldset>
    <button
        type="button"
        class="secondary"
        :disabled="dependencies.length >= 6"
        @click="add"
    >
        添加依赖
    </button>
</template>

<style scoped>
.environment-row,
.environment-row label {
    display: grid;
    gap: 8px;
    min-width: 0;
}
.environment-row {
    border: 1px solid #c5d9dd;
    border-radius: 8px;
    margin: 0;
    padding: 10px;
}
</style>
