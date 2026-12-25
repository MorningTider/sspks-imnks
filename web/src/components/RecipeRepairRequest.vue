<script setup lang="ts">
import { ref } from "vue";
import { listAiProviders, type AiProvider } from "../api/aiProviders";
import {
    recipePolicy,
    repairRecipe,
    type BuildTask,
    type RecipePolicy,
} from "../api/buildTasks";

const props = defineProps<{ task: BuildTask }>();
const emit = defineEmits<{ generated: [id: string] }>();
const expanded = ref(false);
const busy = ref(false);
const excerpt = ref("");
const policy = ref<RecipePolicy | null>(null);
const providers = ref<AiProvider[]>([]);
const selected = ref("");
const message = ref("");

async function open() {
    busy.value = true;
    message.value = "";
    selected.value = "";
    try {
        policy.value = await recipePolicy(props.task.projectId);
        if (!policy.value) {
            providers.value = ((await listAiProviders()) ?? []).filter(
                (provider) => provider.enabled && provider.credentialConfigured,
            );
        }
        expanded.value = true;
    } catch (failure) {
        message.value =
            failure instanceof Error ? failure.message : "无法读取模型策略。";
    } finally {
        busy.value = false;
    }
}

async function generate() {
    if (
        busy.value ||
        !excerpt.value.trim() ||
        (!policy.value && !selected.value)
    )
        return;
    busy.value = true;
    message.value = "";
    try {
        const result = await repairRecipe(
            props.task.projectId,
            props.task.id,
            props.task.commitSha,
            policy.value ? null : selected.value,
            excerpt.value.trim(),
        );
        if (!result) throw new Error("没有收到修复记录，请刷新后核对。");
        excerpt.value = "";
        expanded.value = false;
        emit("generated", result.repairId);
    } catch (failure) {
        message.value =
            failure instanceof Error ? failure.message : "生成修复建议失败。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <button
        v-if="!expanded"
        type="button"
        class="secondary"
        :disabled="busy"
        @click="open"
    >
        为本次失败生成修复建议
    </button>
    <fieldset v-else :disabled="busy">
        <legend>AI 修复建议</legend>
        <p v-if="task.scriptRepairable">
            独立脚本只允许调整工作目录。请勿粘贴完整脚本或凭据。
        </p>
        <p v-if="policy">
            项目模型顺序为 {{ policy.providers.join(" → ") }}，每日预算
            {{ policy.dailyCalls }} 次。
        </p>
        <p v-else-if="!providers.length">
            请先在 AI 配置中启用服务并配置密钥。
        </p>
        <label v-else>
            模型服务
            <select v-model="selected">
                <option value="">选择服务</option>
                <option
                    v-for="provider in providers"
                    :key="provider.name"
                    :value="provider.name"
                >
                    {{ provider.name }} · {{ provider.model }}
                </option>
            </select>
        </label>
        <label>
            发送给模型的失败日志片段
            <textarea v-model="excerpt" maxlength="1200" rows="3" />
        </label>
        <p>
            模型会收到项目静态分析和所填片段。请先移除密钥、个人信息和业务数据。生成建议后需另行确认试构建。
        </p>
        <button
            type="button"
            :disabled="!excerpt.trim() || (!policy && !selected)"
            @click="generate"
        >
            {{ busy ? "正在生成…" : "生成建议" }}
        </button>
        <button
            type="button"
            class="secondary"
            @click="
                expanded = false;
                excerpt = '';
                message = '';
            "
        >
            取消
        </button>
    </fieldset>
    <p v-if="message" role="alert">{{ message }}</p>
</template>

<style scoped>
fieldset {
    min-width: 0;
    padding: 12px;
    border: 1px solid #cedddd;
    border-radius: 8px;
}
label {
    display: grid;
    gap: 6px;
    margin-block: 8px;
}
button + button {
    margin-left: 8px;
}
p[role="alert"] {
    color: #ad3030;
}
</style>
