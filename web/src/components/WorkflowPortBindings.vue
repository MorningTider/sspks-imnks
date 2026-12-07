<script setup lang="ts">
import type {
    WorkflowScriptValues,
    WorkflowValueBinding,
    WorkflowValuePort,
} from "../api/upstreamWorkflow";
import { workflowValueTypeLabels } from "../api/upstreamWorkflow";

const props = defineProps<{
    inputs: WorkflowValuePort[];
    sources: (WorkflowValuePort & { stepId: string; label: string })[];
    choices?: Record<string, { label: string; value: string }[]>;
    hints?: Record<string, string>;
}>();
const emit = defineEmits<{ connect: [stepId: string] }>();
const values = defineModel<WorkflowScriptValues | null | undefined>();

function input(name: string) {
    return values.value?.inputs.find((item) => item.name === name);
}

function sourceKey(binding?: WorkflowValueBinding) {
    return binding ? binding.stepId + "/" + binding.output : "";
}

function available(port: WorkflowValuePort) {
    return props.sources.filter((source) => source.type === port.type);
}

function update(
    port: WorkflowValuePort,
    binding?: WorkflowValueBinding,
    literal = "",
) {
    const { name, type } = port;
    const inputs = (values.value?.inputs ?? []).filter(
        (item) => item.name !== name,
    );
    if (binding) {
        emit("connect", binding.stepId);
        inputs.push({ name, type, binding });
    } else if (type === "STRING") {
        inputs.push({ name, type, literal });
    }
    values.value = { inputs, outputs: [] };
}

function select(port: WorkflowValuePort, event: Event) {
    const key = (event.target as HTMLSelectElement).value;
    const source = available(port).find(
        (candidate) => candidate.stepId + "/" + candidate.name === key,
    );
    update(port, source && { stepId: source.stepId, output: source.name });
}

function setLiteral(port: WorkflowValuePort, event: Event) {
    const target = event.target as HTMLInputElement | HTMLSelectElement;
    update(port, undefined, target.value.trim());
}
</script>

<template>
    <fieldset v-if="inputs.length" class="port-fields">
        <legend>输入端口</legend>
        <div v-for="port in inputs" :key="port.name" class="port-field">
            <label>
                {{ hints?.[port.name] ?? port.name }} ·
                {{ workflowValueTypeLabels[port.type] }}
                <select
                    :value="sourceKey(input(port.name)?.binding ?? undefined)"
                    @change="select(port, $event)"
                >
                    <option value="">
                        {{
                            port.type === "STRING"
                                ? "固定值"
                                : port.optional
                                  ? "由 Worker 获取源码"
                                  : "选择上游输出"
                        }}
                    </option>
                    <option
                        v-for="source in available(port)"
                        :key="source.stepId + '/' + source.name"
                        :value="source.stepId + '/' + source.name"
                    >
                        {{ source.label }}
                    </option>
                </select>
            </label>
            <template
                v-if="port.type === 'STRING' && !input(port.name)?.binding"
            >
                <select
                    v-if="choices?.[port.name]"
                    :aria-label="(hints?.[port.name] ?? port.name) + '固定值'"
                    :value="input(port.name)?.literal ?? ''"
                    @change="setLiteral(port, $event)"
                >
                    <option value="" disabled>选择固定值</option>
                    <option
                        v-for="choice in choices[port.name]"
                        :key="choice.value"
                        :value="choice.value"
                    >
                        {{ choice.label }}
                    </option>
                </select>
                <input
                    v-else
                    :aria-label="(hints?.[port.name] ?? port.name) + '固定值'"
                    :value="input(port.name)?.literal ?? ''"
                    @change="setLiteral(port, $event)"
                />
            </template>
        </div>
    </fieldset>
</template>

<style scoped>
.port-fields,
.port-field {
    display: grid;
    min-width: 0;
    gap: 8px;
}
</style>
