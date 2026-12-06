<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { listWorkflowConnections } from "../api/upstreamWorkflow";
import type {
    WorkflowAction,
    WorkflowConnection,
    WorkflowHttpMethod,
} from "../api/upstreamWorkflow";

const props = defineProps<{
    notification: boolean;
    sources: { stepId: string; name: string; label: string }[];
}>();
const action = defineModel<WorkflowAction | null>();
const targets = ref<WorkflowConnection[]>([]);
const loading = ref(true);
const error = ref("");
const body = ref("");
const selected = computed(() =>
    targets.value.find((target) => target.id === action.value?.target),
);
const activeBinding = computed(() =>
    action.value?.input
        ? action.value.input.stepId + "/" + action.value.input.output
        : "",
);

onMounted(async () => {
    try {
        targets.value = (await listWorkflowConnections()) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取连接。";
    } finally {
        loading.value = false;
    }
});
watch(
    () => action.value?.body,
    (value) => {
        if (value == null) body.value = "";
        else if (typeof value === "string") body.value = value;
        else if (
            props.notification &&
            !Array.isArray(value) &&
            typeof value === "object" &&
            Object.keys(value).length === 1 &&
            typeof value.text === "string"
        )
            body.value = value.text;
        else {
            try {
                if (
                    JSON.stringify(JSON.parse(body.value)) !==
                    JSON.stringify(value)
                ) {
                    body.value = JSON.stringify(value, null, 2);
                }
            } catch {
                body.value = JSON.stringify(value, null, 2);
            }
        }
    },
    { immediate: true },
);

function pickTarget(event: Event) {
    const target = (event.target as HTMLSelectElement).value;
    action.value = target
        ? {
              ...action.value,
              target,
              method: props.notification
                  ? "POST"
                  : (action.value?.method ?? "GET"),
              path: targets.value.find((item) => item.id === target)?.allowPath
                  ? action.value?.path
                  : null,
          }
        : null;
}
function pickMethod(event: Event) {
    if (!action.value) return;
    action.value.method = (event.target as HTMLSelectElement)
        .value as WorkflowHttpMethod;
    if (action.value.method === "GET") {
        action.value.input = null;
        action.value.body = null;
    }
}
function pickBody(event: Event) {
    if (!action.value) return;
    const key = (event.target as HTMLSelectElement).value;
    const selected = props.sources.find(
        (source) => source.stepId + "/" + source.name === key,
    );
    action.value.input = selected
        ? { stepId: selected.stepId, output: selected.name }
        : null;
    if (selected) action.value.body = null;
}
function changeBody(event: Event) {
    if (!action.value) return;
    const value = (event.target as HTMLTextAreaElement).value;
    body.value = value;
    if (!value.trim()) {
        action.value.body = null;
        return;
    }
    try {
        action.value.body = JSON.parse(value);
    } catch {
        action.value.body = props.notification ? { text: value } : value;
    }
}
</script>

<template>
    <fieldset class="http-fields">
        <legend>{{ notification ? "消息投递" : "HTTP 请求" }}</legend>
        <p v-if="loading" role="status">正在读取连接…</p>
        <p v-else-if="error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="!targets.length">
            还没有可用的 HTTP 连接。请在部署环境配置 SPK_WORKFLOW_HTTP_TARGETS。
        </p>
        <label>
            连接
            <select
                :value="action?.target ?? ''"
                :disabled="loading"
                @change="pickTarget"
            >
                <option value="">选择连接</option>
                <option v-if="action && !selected" :value="action.target">
                    {{ action.target }}（不可用）
                </option>
                <option
                    v-for="target in targets"
                    :key="target.id"
                    :value="target.id"
                >
                    {{ target.id }}
                </option>
            </select>
        </label>
        <template v-if="action">
            <label v-if="!notification">
                方法
                <select :value="action.method" @change="pickMethod">
                    <option
                        v-for="method in [
                            'GET',
                            'POST',
                            'PUT',
                            'PATCH',
                            'DELETE',
                        ]"
                        :key="method"
                        :value="method"
                    >
                        {{ method }}
                    </option>
                </select>
            </label>
            <label v-if="selected?.allowPath">
                相对路径（可选）
                <input
                    v-model.trim="action.path"
                    placeholder="例如 tickets/42"
                    maxlength="1024"
                />
            </label>
            <template v-if="action.method !== 'GET'">
                <label>
                    正文来源
                    <select :value="activeBinding" @change="pickBody">
                        <option value="">填写正文</option>
                        <option
                            v-for="source in sources"
                            :key="source.stepId + '/' + source.name"
                            :value="source.stepId + '/' + source.name"
                        >
                            {{ source.label }}
                        </option>
                    </select>
                </label>
                <label v-if="!action.input">
                    {{ notification ? "消息正文" : "请求正文" }}
                    <textarea
                        rows="4"
                        :value="body"
                        spellcheck="false"
                        @input="changeBody"
                    />
                    <small>{{
                        notification
                            ? '可填写 JSON，普通文本自动包装为 {"text": "..."}。'
                            : "支持 JSON，普通文本作为 JSON 字符串发送。"
                    }}</small>
                </label>
            </template>
            <small>下游可读取 status 和 body。重试沿用本次节点的幂等键。</small>
        </template>
    </fieldset>
</template>

<style scoped>
.http-fields,
.http-fields label {
    display: grid;
    gap: 8px;
    min-width: 0;
}
.http-fields {
    margin: 0;
    padding: 10px;
    border: 1px solid #c7d9db;
    border-radius: 8px;
}
.http-fields input,
.http-fields select,
.http-fields textarea {
    width: 100%;
    min-width: 0;
}
.http-fields legend {
    padding: 0 4px;
}
.http-fields p {
    margin: 0;
}
.http-fields small {
    color: #47666a;
}
</style>
