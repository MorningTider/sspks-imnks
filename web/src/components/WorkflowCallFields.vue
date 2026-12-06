<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { readWorkflow, workflowOutputs } from "../api/upstreamWorkflow";
import type {
    WorkflowCall,
    WorkflowConfiguration,
    WorkflowKind,
    WorkflowValueBinding,
    WorkflowValueType,
} from "../api/upstreamWorkflow";

type Option = {
    stepId: string;
    name: string;
    label: string;
    type: WorkflowValueType;
};
const props = defineProps<{
    kind: WorkflowKind;
    projects: { id: string; name: string }[];
    sources: Option[];
}>();
const call = defineModel<WorkflowCall | null>();
const subflow = ref<WorkflowConfiguration>();
const loading = ref(false);
const error = ref("");
const argument = ref("");
const inputs = computed(() =>
    props.sources.filter(
        (source) => props.kind !== "FOR_EACH" || source.type === "JSON",
    ),
);
const outputs = computed(() =>
    (subflow.value?.steps ?? []).flatMap((step) =>
        workflowOutputs(step).map((port) => ({
            stepId: step.id,
            name: port.name,
            type: port.type,
            label: (step.name || step.id) + " → " + port.name,
        })),
    ),
);

function key(value?: WorkflowValueBinding | null) {
    return value ? value.stepId + "/" + value.output : "";
}
function keyOf(option: Option) {
    return option.stepId + "/" + option.name;
}
function binding(value: string, options: Option[]) {
    const result = options.find((option) => keyOf(option) === value);
    return result ? { stepId: result.stepId, output: result.name } : null;
}

watch(
    () => call.value?.projectId,
    async (id, _, cleanup) => {
        let cancelled = false;
        cleanup(() => {
            cancelled = true;
        });
        subflow.value = undefined;
        loading.value = Boolean(id);
        error.value = "";
        if (!id) return;
        try {
            const configuration = await readWorkflow(id);
            if (cancelled) return;
            if (!configuration?.revision) {
                error.value = "请先保存这条独立流水线。";
                return;
            }
            subflow.value = configuration;
            if (call.value && !call.value.revision)
                call.value.revision = configuration.revision;
        } catch (failure) {
            if (!cancelled)
                error.value =
                    failure instanceof Error
                        ? failure.message
                        : "无法读取子流水线。";
        } finally {
            if (!cancelled) loading.value = false;
        }
    },
    { immediate: true },
);

watch(
    () => call.value?.argument,
    (value) => {
        if (value === undefined || value === null) argument.value = "";
        else if (typeof value === "string") {
            if (argument.value !== value)
                argument.value = JSON.stringify(value);
        } else if (JSON.stringify(value) !== argument.value.trim()) {
            argument.value = JSON.stringify(value);
        }
    },
    { immediate: true },
);

function changeProject(event: Event) {
    const id = (event.target as HTMLSelectElement).value;
    call.value = id
        ? {
              ...call.value,
              projectId: id,
              revision: null,
              output: null,
              untilTrue: false,
          }
        : null;
}
function useLatest() {
    if (!call.value || !subflow.value) return;
    call.value.revision = subflow.value.revision;
    if (
        !outputs.value.some(
            (option) => keyOf(option) === key(call.value?.output),
        )
    ) {
        call.value.output = null;
        call.value.untilTrue = false;
    }
}
function changeInput(event: Event) {
    if (call.value)
        call.value.input = binding(
            (event.target as HTMLSelectElement).value,
            inputs.value,
        );
}
function changeOutput(event: Event) {
    if (!call.value) return;
    const output = binding(
        (event.target as HTMLSelectElement).value,
        outputs.value,
    );
    call.value.output = output;
    if (
        outputs.value.find((item) => keyOf(item) === key(output))?.type !==
        "BOOLEAN"
    ) {
        call.value.untilTrue = false;
    }
}
function changeArgument(event: Event) {
    if (!call.value) return;
    argument.value = (event.target as HTMLTextAreaElement).value;
    try {
        call.value.argument = argument.value.trim()
            ? JSON.parse(argument.value)
            : null;
    } catch {
        call.value.argument = argument.value;
    }
}
</script>

<template>
    <fieldset class="call-fields">
        <legend>调用配置</legend>
        <label>
            <span>子流水线</span>
            <select :value="call?.projectId ?? ''" @change="changeProject">
                <option value="">选择已保存的独立流水线</option>
                <option
                    v-for="project in projects"
                    :key="project.id"
                    :value="project.id"
                >
                    {{ project.name }}
                </option>
            </select>
        </label>
        <small v-if="!projects.length"
            >先新建并保存一条独立流水线，作为可复用的执行体。</small
        >
        <p v-if="loading" role="status">正在读取子流水线…</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <template v-if="call">
            <small v-if="call.revision"
                >固定修订 {{ call.revision.slice(0, 8) }}</small
            >
            <button
                v-if="subflow?.revision && subflow.revision !== call.revision"
                type="button"
                class="secondary"
                @click="useLatest"
            >
                改用子流水线最新修订
            </button>
            <label>
                {{ kind === "FOR_EACH" ? "数据列表" : "传入值" }}
                <select :value="key(call.input)" @change="changeInput">
                    <option value="">填写固定值</option>
                    <option
                        v-for="source in inputs"
                        :key="keyOf(source)"
                        :value="keyOf(source)"
                    >
                        {{ source.label }}
                    </option>
                </select>
            </label>
            <label v-if="!call.input">
                {{
                    kind === "FOR_EACH" ? "JSON 数组" : "固定值（JSON 或文本）"
                }}
                <textarea
                    :value="argument"
                    rows="2"
                    spellcheck="false"
                    :placeholder="
                        kind === 'FOR_EACH'
                            ? '[1, 2, 3]'
                            : '{&quot;mode&quot;: &quot;release&quot;}'
                    "
                    @input="changeArgument"
                ></textarea>
            </label>
            <label v-if="kind === 'FOR_EACH'">
                并发数
                <input
                    v-model.number="call.concurrency"
                    type="number"
                    min="1"
                    max="16"
                    placeholder="1（顺序执行）"
                />
            </label>
            <label v-if="kind === 'REPEAT'">
                最多执行次数
                <input
                    v-model.number="call.times"
                    type="number"
                    min="1"
                    max="256"
                    placeholder="1"
                />
            </label>
            <label>
                子流程返回值
                <select :value="key(call.output)" @change="changeOutput">
                    <option value="">不返回结果</option>
                    <option
                        v-if="
                            call.output &&
                            !outputs.some(
                                (item) => keyOf(item) === key(call?.output),
                            )
                        "
                        :value="key(call.output)"
                    >
                        已固定 · {{ call.output.output }}
                    </option>
                    <option
                        v-for="output in outputs"
                        :key="keyOf(output)"
                        :value="keyOf(output)"
                    >
                        {{ output.label }}
                    </option>
                </select>
            </label>
            <label
                v-if="
                    kind === 'REPEAT' &&
                    (call.untilTrue ||
                        outputs.some(
                            (item) =>
                                keyOf(item) === key(call?.output) &&
                                item.type === 'BOOLEAN',
                        ))
                "
                class="flow-toggle"
            >
                <input v-model="call.untilTrue" type="checkbox" /> 返回 true
                时提前结束
            </label>
            <small
                >执行体通过 SPK_INPUTS 接收 input、item、index、count 和
                previous。</small
            >
        </template>
    </fieldset>
</template>

<style scoped>
.call-fields {
    display: grid;
    gap: 10px;
    min-width: 0;
    margin: 0;
    padding: 10px;
    border: 1px solid #c7d9db;
    border-radius: 8px;
}
.call-fields label {
    display: grid;
    gap: 6px;
    min-width: 0;
}
.call-fields select,
.call-fields textarea {
    width: 100%;
    min-width: 0;
}
.call-fields .flow-toggle {
    display: flex;
    align-items: center;
    gap: 8px;
}
.call-fields legend {
    padding: 0 4px;
}
.call-fields small {
    color: #47666a;
    overflow-wrap: anywhere;
}
.call-fields p {
    margin: 0;
}
</style>
