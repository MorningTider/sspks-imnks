<script setup lang="ts">
import { ref, watch } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import { workflowValueTypeLabels } from "../api/upstreamWorkflow";
import type {
    WorkflowScriptValues,
    WorkflowValue,
    WorkflowValueBinding,
    WorkflowValuePort,
    WorkflowValueType,
} from "../api/upstreamWorkflow";

const props = defineProps<{
    sources: {
        stepId: string;
        name: string;
        label: string;
        type: WorkflowValueType;
    }[];
    usedOutputs: string[];
    template?: boolean;
}>();
const values = defineModel<WorkflowScriptValues | null | undefined>({
    required: true,
});
const open = defineModel<boolean>("open", { required: true });

type InputDraft = {
    name: string;
    type: WorkflowValueType;
    source: string;
    text: string;
};
const inputs = ref<InputDraft[]>([]);
const outputs = ref<WorkflowValuePort[]>([]);
const error = ref("");
const types: { value: WorkflowValueType; label: string }[] = [
    { value: "STRING", label: "字符串" },
    { value: "NUMBER", label: "数字" },
    { value: "BOOLEAN", label: "布尔值" },
    { value: "JSON", label: "JSON" },
];
const referenceTypes = ["RELEASE", "ARCHIVE", "SOURCE_ARCHIVE"] as const;
const inputTypes = [
    ...types,
    ...referenceTypes.map((value) => ({
        value,
        label: workflowValueTypeLabels[value],
    })),
];
const unbound = "-";
const validName = /^[a-zA-Z][a-zA-Z0-9_-]{0,31}$/;

function bindingKey(binding: WorkflowValueBinding) {
    return binding.stepId + "/" + binding.output;
}

function sourceKey(source: { stepId: string; name: string }) {
    return bindingKey({ stepId: source.stepId, output: source.name });
}

watch(
    open,
    (visible) => {
        if (!visible) return;
        error.value = "";
        inputs.value = (values.value?.inputs ?? []).map((input) => ({
            name: input.name,
            type: input.type,
            source: input.binding
                ? bindingKey(input.binding)
                : input.literal === undefined
                  ? unbound
                  : "",
            text:
                input.type === "STRING"
                    ? String(input.literal ?? "")
                    : JSON.stringify(input.literal ?? null, null, 2),
        }));
        outputs.value = (values.value?.outputs ?? []).map((port) => ({
            ...port,
        }));
    },
    { immediate: true },
);

function nextName(prefix: string, existing: { name: string }[]) {
    let index = 1;
    while (existing.some((port) => port.name === prefix + index)) index++;
    return prefix + index;
}

function addInput() {
    inputs.value.push({
        name: nextName("input", inputs.value),
        type: "STRING",
        source: props.template ? unbound : "",
        text: "",
    });
}

function addOutput() {
    outputs.value.push({
        name: nextName("output", outputs.value),
        type: "STRING",
    });
}

function changeType(input: InputDraft) {
    input.source = isReference(input.type) || props.template ? unbound : "";
    input.text =
        input.type === "BOOLEAN" ? "false" : input.type === "JSON" ? "{}" : "";
}

function isReference(type: WorkflowValueType) {
    return referenceTypes.some((reference) => reference === type);
}

function options(type: WorkflowValueType) {
    return props.sources.filter(
        (source) => type === "JSON" || type === source.type,
    );
}

function parseLiteral(input: InputDraft): WorkflowValue {
    if (input.type === "STRING") return input.text;
    const value = JSON.parse(input.text) as WorkflowValue;
    if (
        (input.type === "NUMBER" &&
            (typeof value !== "number" || !Number.isFinite(value))) ||
        (input.type === "BOOLEAN" && typeof value !== "boolean")
    )
        throw new Error();
    return value;
}

function applyValues() {
    for (const group of [inputs.value, outputs.value]) {
        const names = group.map(({ name }) => name);
        if (
            new Set(names).size !== names.length ||
            names.some((name) => !validName.test(name))
        ) {
            error.value =
                "端口名须以英文字母开头，最多 32 个字符。同一组内名称不能重复。";
            return;
        }
    }
    const draft: WorkflowScriptValues = {
        inputs: [],
        outputs: outputs.value.map((port) => ({ ...port })),
    };
    for (const input of inputs.value) {
        if (input.source === unbound) {
            draft.inputs.push({ name: input.name, type: input.type });
        } else if (input.source) {
            const source = options(input.type).find(
                (port) => sourceKey(port) === input.source,
            );
            if (!source) {
                error.value = "输入「" + input.name + "」没有可用的上游输出。";
                return;
            }
            draft.inputs.push({
                name: input.name,
                type: input.type,
                binding: { stepId: source.stepId, output: source.name },
            });
        } else {
            try {
                draft.inputs.push({
                    name: input.name,
                    type: input.type,
                    literal: parseLiteral(input),
                });
            } catch {
                error.value =
                    "输入「" + input.name + "」的固定值与所选类型不符。";
                return;
            }
        }
    }
    values.value = draft.inputs.length || draft.outputs.length ? draft : null;
    open.value = false;
}
</script>

<template>
    <AdminFormDialog
        v-model="open"
        :title="template ? '定义节点值端口' : '配置结构化输入与输出'"
        wide
    >
        <form class="value-form" @submit.prevent="applyValues">
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <section class="value-group">
                <div class="value-heading">
                    <h3>输入</h3>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="inputs.length >= 16"
                        @click="addInput"
                    >
                        添加输入值
                    </button>
                </div>
                <p v-if="template">
                    可为输入保存默认值，或让调用方添加节点后绑定上游输出。
                </p>
                <p v-else>
                    脚本通过 <code>$SPK_INPUTS</code> 读取
                    JSON。可填固定值，或选择已连接的前置节点输出。
                </p>
                <div
                    v-for="(input, index) in inputs"
                    :key="index"
                    class="value-row"
                >
                    <label
                        >输入名
                        <input
                            v-model.trim="input.name"
                            required
                            maxlength="32"
                    /></label>
                    <label
                        >类型
                        <select
                            v-model="input.type"
                            @change="changeType(input)"
                        >
                            <option
                                v-for="type in inputTypes"
                                :key="type.value"
                                :value="type.value"
                            >
                                {{ type.label }}
                            </option>
                        </select>
                    </label>
                    <label
                        >来源
                        <select v-model="input.source">
                            <option :value="unbound">
                                {{ template ? "添加节点后配置" : "待配置" }}
                            </option>
                            <option v-if="!isReference(input.type)" value="">
                                {{ template ? "默认值" : "固定值" }}
                            </option>
                            <option
                                v-for="source in template
                                    ? []
                                    : options(input.type)"
                                :key="sourceKey(source)"
                                :value="sourceKey(source)"
                            >
                                {{ source.label }}
                            </option>
                        </select>
                    </label>
                    <label v-if="!input.source"
                        >{{ template ? "默认值" : "固定值" }}
                        <textarea
                            v-if="input.type === 'JSON'"
                            v-model="input.text"
                            rows="4"
                            required
                        ></textarea>
                        <select
                            v-else-if="input.type === 'BOOLEAN'"
                            v-model="input.text"
                        >
                            <option value="true">true</option>
                            <option value="false">false</option>
                        </select>
                        <input
                            v-else
                            v-model="input.text"
                            :inputmode="
                                input.type === 'NUMBER' ? 'decimal' : 'text'
                            "
                        />
                    </label>
                    <button
                        type="button"
                        class="secondary"
                        @click="inputs.splice(index, 1)"
                    >
                        移除
                    </button>
                </div>
            </section>
            <section class="value-group">
                <div class="value-heading">
                    <h3>输出</h3>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="outputs.length >= 16"
                        @click="addOutput"
                    >
                        声明输出值
                    </button>
                </div>
                <p>
                    脚本把与声明匹配的 JSON 对象写到
                    <code>$SPK_OUTPUTS</code>。已被下游引用的输出需先解除绑定。
                </p>
                <div
                    v-for="(port, index) in outputs"
                    :key="index"
                    class="value-row output-row"
                >
                    <label
                        >输出名
                        <input
                            v-model.trim="port.name"
                            required
                            maxlength="32"
                            :disabled="usedOutputs.includes(port.name)"
                        />
                    </label>
                    <label
                        >类型
                        <select
                            v-model="port.type"
                            :disabled="usedOutputs.includes(port.name)"
                        >
                            <option
                                v-for="type in types"
                                :key="type.value"
                                :value="type.value"
                            >
                                {{ type.label }}
                            </option>
                        </select>
                    </label>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="usedOutputs.includes(port.name)"
                        @click="outputs.splice(index, 1)"
                    >
                        移除
                    </button>
                </div>
            </section>
            <button type="submit" class="apply-values">
                {{ template ? "应用端口定义" : "应用到节点" }}
            </button>
        </form>
    </AdminFormDialog>
</template>

<style scoped>
.value-form,
.value-group,
.value-row label {
    display: grid;
    gap: 10px;
    min-width: 0;
}
.value-form {
    gap: 16px;
}
.value-group {
    padding: 12px;
    border: 1px solid #d4e0e1;
    border-radius: 8px;
}
.value-heading {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
}
.value-group h3,
.value-group p {
    margin: 0;
}
.value-group p {
    font-size: 0.9rem;
    color: #506770;
}
.value-row {
    display: grid;
    grid-template-columns:
        minmax(7rem, 1fr) minmax(5rem, 0.7fr) minmax(8rem, 1.25fr)
        minmax(8rem, 1.3fr) auto;
    gap: 8px;
    align-items: end;
}
.value-row.output-row {
    grid-template-columns: minmax(7rem, 1fr) minmax(5rem, 1fr) auto;
}
.value-row label {
    gap: 4px;
}
.value-row textarea {
    min-width: 0;
    font-family: ui-monospace, monospace;
}
.apply-values {
    justify-self: start;
}
@media (max-width: 720px) {
    .value-row,
    .value-row.output-row {
        grid-template-columns: repeat(auto-fit, minmax(8rem, 1fr));
    }
}
</style>
