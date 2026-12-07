<script setup lang="ts">
import type { WorkflowScript } from "../api/upstreamWorkflow";
import { defineAsyncComponent } from "vue";

const ScriptCodeEditor = defineAsyncComponent(
    () => import("./ScriptCodeEditor.vue"),
);

defineProps<{
    disabled?: boolean;
    projectId?: string;
    context?: Record<string, unknown>;
}>();
const script = defineModel<WorkflowScript>({ required: true });

function changeRuntime(event: Event) {
    const runtime = (event.target as HTMLSelectElement).value as NonNullable<
        WorkflowScript["runtime"]
    >;
    script.value = { ...script.value, runtime };
}
</script>

<template>
    <div class="workflow-script-fields">
        <div class="script-environment">
            <label>
                执行方式
                <select
                    :value="script.runtime ?? 'shell'"
                    :disabled="disabled"
                    @change="changeRuntime"
                >
                    <option value="shell">Bash / Shell</option>
                    <option value="python">Python 3</option>
                    <option value="npm">npm 脚本</option>
                </select>
            </label>
            <label>
                镜像摘要
                <input
                    v-model.trim="script.image"
                    placeholder="仓库镜像@sha256:…"
                    maxlength="512"
                    :disabled="disabled"
                    required
                />
            </label>
            <label>
                源码内工作目录
                <input
                    v-model.trim="script.workDirectory"
                    maxlength="160"
                    :disabled="disabled"
                    required
                />
            </label>
        </div>
        <ScriptCodeEditor
            v-model="script.command"
            :runtime="script.runtime ?? 'shell'"
            :label="
                script.runtime === 'npm' ? 'package.json 脚本名' : '脚本内容'
            "
            :disabled="disabled"
            :ai-project-id="projectId"
            :ai-context="{ workDirectory: script.workDirectory, ...context }"
        />
    </div>
</template>

<style scoped>
.workflow-script-fields,
.workflow-script-fields label {
    display: grid;
    min-width: 0;
    gap: 7px;
}
.workflow-script-fields {
    gap: 15px;
    container-type: inline-size;
}
.script-environment {
    display: grid;
    grid-template-columns: minmax(8.5rem, 0.8fr) minmax(12rem, 2fr) minmax(
            9rem,
            1fr
        );
    gap: 12px;
}
@container (max-width: 36rem) {
    .script-environment {
        grid-template-columns: 1fr;
    }
}
</style>
