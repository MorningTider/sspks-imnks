<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { listAiProviders, type AiProvider } from "../api/aiProviders";
import {
    generateCanvasDraft,
    generateScriptDraft,
    listAiSkills,
    listMcpServers,
    type AiSkill,
    type CanvasDraft,
    type McpServer,
    type ScriptDraft,
} from "../api/aiWorkspace";
import type { WorkflowConfiguration } from "../api/upstreamWorkflow";
import type { ScriptRuntime } from "../api/scriptValidation";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{
    mode: "script" | "workflow";
    projectId?: string;
    runtime?: ScriptRuntime;
    context?: Record<string, unknown>;
}>();
const open = defineModel<boolean>({ required: true });
const emit = defineEmits<{
    script: [code: string];
    workflow: [configuration: WorkflowConfiguration];
}>();
const providers = ref<AiProvider[]>([]);
const skills = ref<AiSkill[]>([]);
const servers = ref<McpServer[]>([]);
const provider = ref("");
const model = ref("");
const prompt = ref("");
const chosenSkills = ref<string[]>([]);
const chosenServers = ref<string[]>([]);
const script = ref<ScriptDraft>();
const workflow = ref<CanvasDraft>();
const busy = ref(false);
const error = ref("");
const options = computed(() => {
    const selected = providers.value.find(
        (item) => item.name === provider.value,
    );
    return selected?.models?.length
        ? selected.models
        : selected
          ? [selected.model]
          : [];
});
function pickProvider() {
    model.value =
        providers.value.find((item) => item.name === provider.value)?.model ??
        "";
}
async function run(operation: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await operation();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "AI 生成失败";
    } finally {
        busy.value = false;
    }
}
watch(open, (visible) => {
    if (!visible) return;
    script.value = undefined;
    workflow.value = undefined;
    void run(async () => {
        const [configured, extensions, connected] = await Promise.all([
            listAiProviders(),
            listAiSkills(),
            listMcpServers(),
        ]);
        providers.value = (configured ?? []).filter(
            (item) => item.enabled && item.credentialConfigured,
        );
        skills.value = (extensions ?? []).filter((item) => !item.builtIn);
        servers.value = (connected ?? []).filter(
            (item) => item.allowedTools.length,
        );
        provider.value = providers.value.some(
            (item) => item.name === provider.value,
        )
            ? provider.value
            : (providers.value[0]?.name ?? "");
        if (!options.value.includes(model.value)) pickProvider();
        chosenSkills.value = chosenSkills.value.filter((name) =>
            skills.value.some((item) => item.name === name),
        );
        chosenServers.value = chosenServers.value.filter((name) =>
            servers.value.some((item) => item.name === name),
        );
    });
});

function generate() {
    return run(async () => {
        script.value = undefined;
        workflow.value = undefined;
        const draft = {
            projectId: props.projectId || undefined,
            runtime: props.runtime,
            context: props.context,
            provider: provider.value,
            model: model.value,
            prompt: prompt.value.trim(),
            skills: chosenSkills.value,
            mcpServers: chosenServers.value,
        };
        if (props.mode === "script") {
            script.value = (await generateScriptDraft(draft)) ?? undefined;
        } else {
            workflow.value = (await generateCanvasDraft(draft)) ?? undefined;
        }
    });
}
function apply() {
    if (script.value) emit("script", script.value.code);
    else if (workflow.value?.configuration)
        emit("workflow", workflow.value.configuration);
    open.value = false;
}
</script>

<template>
    <AdminFormDialog
        v-model="open"
        :title="mode === 'workflow' ? 'AI 生成流水线' : 'AI 生成脚本'"
        wide
        :busy="busy"
    >
        <form class="ai-draft" @submit.prevent="generate">
            <div class="ai-model-fields">
                <label
                    >AI 服务<select
                        v-model="provider"
                        required
                        :disabled="busy"
                        @change="pickProvider"
                    >
                        <option
                            v-for="item in providers"
                            :key="item.name"
                            :value="item.name"
                        >
                            {{ item.name }}
                        </option>
                    </select></label
                >
                <label
                    >模型<select v-model="model" required :disabled="busy">
                        <option v-for="id in options" :key="id" :value="id">
                            {{ id }}
                        </option>
                    </select></label
                >
            </div>
            <p v-if="!providers.length && !busy && !error">
                请先在「AI 配置 → 模型服务」启用带凭证的服务。
            </p>
            <label
                >{{
                    mode === "workflow"
                        ? "描述来源、目标和发布规则"
                        : "描述脚本要完成的任务"
                }}
                <textarea
                    v-model="prompt"
                    rows="4"
                    required
                    maxlength="4000"
                    :disabled="busy"
                />
            </label>
            <details v-if="skills.length || servers.length">
                <summary>选择补充 Skill 和 MCP 工具</summary>
                <fieldset :disabled="busy">
                    <label v-for="skill in skills" :key="'skill-' + skill.name"
                        ><input
                            v-model="chosenSkills"
                            type="checkbox"
                            :value="skill.name"
                        />
                        Skill · {{ skill.name }}</label
                    >
                    <label
                        v-for="server in servers"
                        :key="'server-' + server.name"
                        ><input
                            v-model="chosenServers"
                            type="checkbox"
                            :value="server.name"
                        />
                        MCP · {{ server.name }}（{{
                            server.allowedTools.length
                        }}
                        个工具）</label
                    >
                </fieldset>
            </details>
            <div class="action-row">
                <button
                    type="submit"
                    :disabled="busy || !prompt.trim() || !provider || !model"
                >
                    {{ busy ? "处理中…" : "生成草稿" }}
                </button>
                <button
                    v-if="script || workflow?.configuration"
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="apply"
                >
                    {{ mode === "workflow" ? "应用到画布" : "应用到编辑器" }}
                </button>
            </div>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <pre v-if="script" class="draft-code">{{ script.code }}</pre>
        <template v-if="workflow">
            <p v-if="workflow.validationError" class="error" role="alert">
                {{ workflow.validationError }}
            </p>
            <ul v-if="workflow.missing.length">
                <li v-for="item in workflow.missing" :key="item">{{ item }}</li>
            </ul>
            <ol v-if="workflow.configuration">
                <li v-for="step in workflow.configuration.steps" :key="step.id">
                    {{ step.name || step.kind }}
                </li>
            </ol>
        </template>
        <p v-if="(script?.toolsUsed ?? workflow?.toolsUsed)?.length">
            已调用 {{ (script?.toolsUsed ?? workflow?.toolsUsed)?.join("、") }}
        </p>
    </AdminFormDialog>
</template>

<style scoped>
.ai-draft,
.ai-draft label {
    display: grid;
    gap: 8px;
}
.ai-model-fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 12rem), 1fr));
    gap: 12px;
}
.ai-draft fieldset label {
    display: flex;
    align-items: center;
    margin: 5px 0;
}
.draft-code {
    background-color: #142634;
    color: #e7f4ff;
    padding: 12px;
    border-radius: 8px;
    max-height: 300px;
    overflow: auto;
    white-space: pre-wrap;
}
</style>
