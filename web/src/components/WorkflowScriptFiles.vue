<script setup lang="ts">
import { computed } from "vue";
import type { WorkflowScriptFiles } from "../api/upstreamWorkflow";

const props = defineProps<{
    sources: { id: string; label: string }[];
    outputLocked: boolean;
    template?: boolean;
}>();
const files = defineModel<WorkflowScriptFiles | null | undefined>();
const inputs = computed(() => files.value?.inputs ?? []);

function setOutput(event: Event) {
    const output = (event.target as HTMLInputElement).checked;
    files.value =
        output || inputs.value.length ? { output, inputs: inputs.value } : null;
}

function addInput() {
    const source = props.sources[0];
    if ((!source && !props.template) || inputs.value.length >= 4) return;
    let index = 1;
    while (inputs.value.some(({ name }) => name === "input-" + index)) index++;
    files.value = {
        output: files.value?.output ?? false,
        inputs: [
            ...inputs.value,
            { name: "input-" + index, stepId: source?.id ?? "" },
        ],
    };
}

function removeInput(index: number) {
    const remaining = inputs.value.filter((_, entry) => entry !== index);
    files.value =
        files.value?.output || remaining.length
            ? { output: files.value?.output ?? false, inputs: remaining }
            : null;
}
</script>

<template>
    <fieldset class="script-files">
        <legend>文件交接</legend>
        <label class="output-setting">
            <input
                type="checkbox"
                :checked="files?.output ?? false"
                :disabled="outputLocked"
                @change="setOutput"
            />
            生成输出文件
        </label>
        <p v-if="outputLocked" class="file-hint">下游节点正在使用此文件。</p>
        <p v-if="files?.output" class="file-hint">
            脚本把文件写到 <code>$SPK_OUTPUT</code>，最大 8 MiB。
        </p>
        <template v-for="(input, index) in inputs" :key="index">
            <div class="file-input">
                <label>
                    输入别名
                    <input
                        v-model.trim="input.name"
                        maxlength="32"
                        pattern="[a-z][a-z0-9\-]{0,31}"
                        required
                        placeholder="例如 version"
                    />
                </label>
                <label v-if="!template">
                    来源节点
                    <select v-model="input.stepId">
                        <option value="" disabled>选择前置脚本</option>
                        <option
                            v-for="source in sources"
                            :key="source.id"
                            :value="source.id"
                        >
                            {{ source.label }}
                        </option>
                    </select>
                </label>
                <code v-if="input.name" class="input-path"
                    >/stage-inputs/{{ input.name }}/file</code
                >
                <button
                    type="button"
                    class="secondary"
                    @click="removeInput(index)"
                >
                    移除输入
                </button>
            </div>
        </template>
        <button
            type="button"
            class="secondary"
            :disabled="(!template && !sources.length) || inputs.length >= 4"
            @click="addInput"
        >
            添加输入
        </button>
        <p v-if="template && inputs.length" class="file-hint">
            添加节点后，将输入别名绑定到当前流水线的前置脚本。
        </p>
        <p v-else-if="!template && !sources.length" class="file-hint">
            连接一个开启了输出文件的前置脚本，才能添加输入。
        </p>
    </fieldset>
</template>

<style scoped>
.script-files {
    display: grid;
    gap: 9px;
    min-width: 0;
    margin: 0;
    padding: 10px 12px;
    border: 1px solid #c9dada;
    border-radius: 8px;
}
.output-setting {
    display: flex;
    align-items: center;
    gap: 6px;
    font-size: 0.86rem;
}
.file-input {
    display: grid;
    gap: 7px;
    padding-block: 6px;
    border-top: 1px solid #dfe8e8;
}
.file-input label {
    display: grid;
    gap: 4px;
    font-size: 0.8rem;
}
.file-input button,
.script-files > button {
    justify-self: start;
}
.file-hint,
.input-path {
    margin: 0;
    color: #526973;
    overflow-wrap: anywhere;
    font-size: 0.76rem;
}
</style>
