<script setup lang="ts">
import { confirmAdmin } from "../utils/adminConfirmation";
import { onMounted, ref, watch } from "vue";
import {
    checkAiProvider,
    checkAiJsonOutput,
    checkAiToolCalls,
    listAiProviders,
    refreshAiModels,
    deleteAiProvider,
    saveAiProvider,
    type AiProvider,
    type AiProviderProtocol,
    type AiProviderSettings,
    type AiModelOption,
} from "../api/aiProviders";
import AdminFormDialog from "./AdminFormDialog.vue";
import AiModelPicker from "./AiModelPicker.vue";
import SecretInput from "./SecretInput.vue";

interface ProviderForm extends AiProviderSettings {
    name: string;
    apiKey: string;
    models: string[];
}

const providers = ref<AiProvider[]>([]);
const form = ref<ProviderForm>(newForm());
const editing = ref(false);
const editorOpen = ref(false);
const busy = ref(false);
const error = ref("");
const notice = ref("");
const pickerOpen = ref(false);
const catalog = ref<AiModelOption[]>([]);
const catalogBusy = ref(false);
const catalogError = ref("");
const hasSavedKey = ref(false);

watch(editorOpen, (open) => {
    if (!open) {
        pickerOpen.value = false;
        form.value.apiKey = "";
    }
});

function resetCatalog() {
    catalog.value = [];
    catalogError.value = "";
    form.value.model = "";
    form.value.models = [];
}

function changeProtocol() {
    form.value.apiKey = "";
    resetCatalog();
}

async function refreshCatalog() {
    if (catalogBusy.value) return;
    catalogBusy.value = true;
    catalogError.value = "";
    try {
        const { name, baseUrl, protocol, timeoutSeconds, apiKey } = form.value;
        catalog.value =
            (await refreshAiModels({
                savedProvider: editing.value ? name : undefined,
                baseUrl,
                protocol,
                timeoutSeconds,
                apiKey: apiKey || undefined,
            })) ?? [];
    } catch (failure) {
        catalogError.value =
            failure instanceof Error ? failure.message : "刷新模型目录失败";
    } finally {
        catalogBusy.value = false;
    }
}

function openPicker(refresh = false) {
    pickerOpen.value = true;
    if (refresh || !catalog.value.length) void refreshCatalog();
}

function applyModels(ids: string[]) {
    form.value.models = ids;
    if (!ids.includes(form.value.model)) form.value.model = ids[0] ?? "";
    pickerOpen.value = false;
}

const protocols: Record<AiProviderProtocol, string> = {
    OPENAI_COMPATIBLE: "OpenAI 兼容",
    ANTHROPIC_MESSAGES: "Anthropic Messages",
};

const providerPresets = {
    DeepSeek: {
        baseUrl: "https://api.deepseek.com",
        protocol: "OPENAI_COMPATIBLE",
    },
    OpenRouter: {
        baseUrl: "https://openrouter.ai/api/v1",
        protocol: "OPENAI_COMPATIBLE",
    },
    Anthropic: {
        baseUrl: "https://api.anthropic.com/v1",
        protocol: "ANTHROPIC_MESSAGES",
    },
} as const;

function applyPreset(name: keyof typeof providerPresets) {
    const preset = providerPresets[name];
    if (
        form.value.baseUrl !== preset.baseUrl ||
        form.value.protocol !== preset.protocol
    ) {
        form.value.baseUrl = preset.baseUrl;
        form.value.protocol = preset.protocol;
        form.value.apiKey = "";
        resetCatalog();
    }
    form.value.name ||= name;
}

function newForm(): ProviderForm {
    return {
        name: "",
        baseUrl: "",
        protocol: "OPENAI_COMPATIBLE",
        model: "",
        models: [],
        timeoutSeconds: 10,
        enabled: true,
        apiKey: "",
    };
}

function startNew() {
    editing.value = false;
    form.value = newForm();
    resetCatalog();
    hasSavedKey.value = false;
    error.value = "";
    notice.value = "";
    editorOpen.value = true;
}

function edit(provider: AiProvider) {
    editing.value = true;
    editorOpen.value = true;
    resetCatalog();
    hasSavedKey.value = provider.credentialConfigured;
    form.value = {
        name: provider.name,
        baseUrl: provider.baseUrl,
        protocol: provider.protocol ?? "OPENAI_COMPATIBLE",
        model: provider.model,
        models: provider.models?.length
            ? [...provider.models]
            : [provider.model],
        timeoutSeconds: provider.timeoutSeconds,
        enabled: provider.enabled,
        apiKey: "",
    };
    error.value = "";
    notice.value = "";
}

async function run(operation: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        await operation();
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "操作失败";
    } finally {
        busy.value = false;
    }
}

async function refresh() {
    providers.value = (await listAiProviders()) ?? [];
}

function save() {
    return run(async () => {
        const {
            name,
            baseUrl,
            model,
            timeoutSeconds,
            enabled,
            apiKey,
            protocol,
            models,
        } = form.value;
        if (
            !editing.value &&
            providers.value.some((provider) => provider.name === name)
        ) {
            throw new Error("服务名称已存在，请从列表编辑该服务。");
        }
        if (!models.length) throw new Error("请先刷新目录并选择至少一个模型。");
        const saved = await saveAiProvider(name, {
            baseUrl,
            model,
            models,
            timeoutSeconds,
            enabled,
            protocol,
            apiKey: apiKey || undefined,
        });
        form.value.apiKey = "";
        if (saved) {
            providers.value = [
                ...providers.value.filter(
                    (provider) => provider.name !== saved.name,
                ),
                saved,
            ].sort((left, right) => left.name.localeCompare(right.name));
        }
        editorOpen.value = false;
        notice.value = "配置已保存。";
    });
}

async function remove(provider: AiProvider) {
    if (
        !(await confirmAdmin({
            title: "删除 AI 服务",
            message: `删除 AI 服务「${provider.name}」？使用此服务的项目将移除这条配置。`,
            confirmLabel: "删除服务",
        }))
    )
        return;
    return run(async () => {
        await deleteAiProvider(provider.name);
        providers.value = providers.value.filter(
            (item) => item.name !== provider.name,
        );
        notice.value = "AI 服务已删除。";
    });
}

function check(provider: AiProvider) {
    return run(async () => {
        const result = await checkAiProvider(provider.name);
        if (!result) throw new Error("未收到模型检查结果。");
        if (provider.protocol === "ANTHROPIC_MESSAGES") {
            notice.value = result.available
                ? `已验证模型 ${result.model}。`
                : `未找到模型 ${result.model}。`;
            return;
        }
        notice.value = result.available
            ? `${provider.name} 的模型目录中已找到 ${result.model}。`
            : `${provider.name} 已连接，列表中未找到模型 ${result.model}。`;
    });
}

function checkJson(provider: AiProvider) {
    return run(async () => {
        const result = await checkAiJsonOutput(provider.name);
        if (!result) throw new Error("未收到 JSON 检查结果。");
        notice.value = result.available
            ? `${result.model} 返回了预期的 JSON 对象。`
            : `${result.model} 未返回预期的 JSON 对象。`;
    });
}

function checkTools(provider: AiProvider) {
    return run(async () => {
        const result = await checkAiToolCalls(provider.name);
        if (!result) throw new Error("未收到工具调用检查结果。");
        notice.value = result.available
            ? `${result.model} 返回了预期的工具名和参数。`
            : `${result.model} 未返回预期的工具调用。`;
    });
}

onMounted(() => run(refresh));
</script>

<template>
    <section class="card">
        <div class="section-head config-list-header">
            <h2>AI 服务</h2>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="startNew"
            >
                新增服务
            </button>
        </div>
        <p v-if="error && !editorOpen" class="error" role="alert">
            {{ error }}
        </p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy" role="status">正在处理…</p>
        <p v-if="!providers.length && !busy" class="empty">暂无 AI 服务。</p>
        <div v-if="providers.length" class="provider-list">
            <table>
                <thead>
                    <tr>
                        <th>名称</th>
                        <th>协议</th>
                        <th>模型</th>
                        <th>状态</th>
                        <th>操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="provider in providers" :key="provider.name">
                        <td data-label="名称">
                            <strong>{{ provider.name }}</strong>
                        </td>
                        <td data-label="协议">
                            {{
                                protocols[
                                    provider.protocol ?? "OPENAI_COMPATIBLE"
                                ]
                            }}
                        </td>
                        <td data-label="模型">
                            {{ provider.model }}
                            <small v-if="(provider.models?.length ?? 0) > 1">
                                · 已选 {{ provider.models?.length }} 个</small
                            >
                        </td>
                        <td data-label="状态">
                            {{ provider.enabled ? "已启用" : "已停用" }} ·
                            {{
                                provider.credentialConfigured
                                    ? "已配置凭证"
                                    : "无凭证"
                            }}
                        </td>
                        <td data-label="操作">
                            <div class="provider-actions">
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="edit(provider)"
                                >
                                    编辑
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="
                                        busy ||
                                        !provider.enabled ||
                                        (!provider.credentialConfigured &&
                                            !provider.publicModelCatalog)
                                    "
                                    @click="check(provider)"
                                >
                                    {{
                                        provider.protocol ===
                                        "ANTHROPIC_MESSAGES"
                                            ? "检查模型"
                                            : "检查模型目录"
                                    }}
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="
                                        busy ||
                                        !provider.enabled ||
                                        !provider.credentialConfigured
                                    "
                                    title="会发送一次简短的生成请求"
                                    @click="checkJson(provider)"
                                >
                                    检查 JSON 输出
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="
                                        busy ||
                                        !provider.enabled ||
                                        !provider.credentialConfigured
                                    "
                                    title="会发送一次简短的生成请求"
                                    @click="checkTools(provider)"
                                >
                                    检查工具调用
                                </button>
                                <button
                                    type="button"
                                    class="secondary danger"
                                    :disabled="busy"
                                    @click="remove(provider)"
                                >
                                    删除
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
    <AdminFormDialog
        v-model="editorOpen"
        :title="editing ? '编辑服务' : '新增服务'"
        :busy="busy"
    >
        <form class="provider-form" @submit.prevent="save">
            <fieldset :disabled="busy">
                <div
                    v-if="!editing"
                    class="provider-actions"
                    aria-label="常用服务"
                >
                    <button
                        v-for="(_, name) in providerPresets"
                        :key="name"
                        type="button"
                        class="secondary"
                        @click="applyPreset(name)"
                    >
                        {{ name }}
                    </button>
                </div>
                <label
                    >服务名称<input
                        v-model.trim="form.name"
                        required
                        maxlength="80"
                        :readonly="editing"
                /></label>
                <label>
                    接口协议
                    <select v-model="form.protocol" @change="changeProtocol">
                        <option
                            v-for="(label, value) in protocols"
                            :key="value"
                            :value="value"
                        >
                            {{ label }}
                        </option>
                    </select>
                </label>
                <label
                    >HTTPS 服务地址<input
                        v-model.trim="form.baseUrl"
                        type="url"
                        required
                        maxlength="512"
                        placeholder="https://api.deepseek.com"
                        @change="resetCatalog"
                /></label>
                <div class="api-key-field">
                    <span>API Key</span>
                    <SecretInput
                        v-model="form.apiKey"
                        :placeholder="
                            hasSavedKey ? '••••••••••••••••' : '输入 API Key'
                        "
                    />
                    <small v-if="hasSavedKey">留空沿用已保存的密钥。</small>
                </div>
                <label
                    >超时（秒）<input
                        v-model.number="form.timeoutSeconds"
                        type="number"
                        required
                        min="1"
                        max="30"
                /></label>
                <div class="api-key-field">
                    <span>模型 ID</span>
                    <div class="provider-actions">
                        <button
                            type="button"
                            class="secondary"
                            :disabled="!form.baseUrl"
                            @click="openPicker()"
                        >
                            {{
                                form.models.length
                                    ? `已选 ${form.models.length} 个模型`
                                    : "选择模型"
                            }}
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            aria-label="刷新模型"
                            title="刷新模型"
                            :disabled="!form.baseUrl || catalogBusy"
                            @click="openPicker(true)"
                        >
                            ⟳
                        </button>
                    </div>
                    <label v-if="form.models.length"
                        >默认模型
                        <select v-model="form.model">
                            <option
                                v-for="id in form.models"
                                :key="id"
                                :value="id"
                            >
                                {{ id }}
                            </option>
                        </select>
                    </label>
                </div>
                <label class="enabled"
                    ><input
                        v-model="form.enabled"
                        type="checkbox"
                    />启用此服务</label
                >
                <button type="submit">保存配置</button>
            </fieldset>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
    </AdminFormDialog>
    <AiModelPicker
        v-if="pickerOpen"
        v-model="pickerOpen"
        :models="catalog"
        :initial="form.models"
        :loading="catalogBusy"
        :error="catalogError"
        @refresh="refreshCatalog"
        @apply="applyModels"
    />
</template>

<style scoped>
.provider-list {
    container-type: inline-size;
}

.provider-list td {
    overflow-wrap: anywhere;
}

.provider-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
}

@container (max-width: 700px) {
    .provider-list table,
    .provider-list tbody {
        display: block;
    }

    .provider-list thead {
        position: absolute;
        width: 1px;
        height: 1px;
        clip-path: inset(50%);
        overflow: hidden;
    }

    .provider-list tr {
        display: grid;
        grid-template-columns: repeat(auto-fit, minmax(min(100%, 8rem), 1fr));
        gap: 10px 12px;
        padding: 12px;
        margin-bottom: 10px;
        border: 1px solid var(--admin-border);
        border-radius: 8px;
    }

    .provider-list td {
        min-width: 0;
        padding: 0;
        border: 0;
    }

    .provider-list td::before {
        content: attr(data-label);
        display: block;
        margin-bottom: 4px;
        color: #546d76;
        font-size: 12px;
    }

    .provider-list td:last-child {
        grid-column: 1 / -1;
    }
}
.provider-form fieldset {
    display: grid;
    gap: 12px;
    max-width: 38rem;
    border: 0;
    padding: 0;
    margin: 0;
}
.provider-form label {
    display: grid;
    gap: 5px;
}
.api-key-field {
    display: grid;
    gap: 5px;
}
.provider-form .enabled {
    display: flex;
    align-items: center;
}
.provider-form button {
    justify-self: start;
}
</style>
