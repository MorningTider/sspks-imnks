<script setup lang="ts">
import { confirmAdmin } from "../utils/adminConfirmation";
import { onMounted, ref, watch } from "vue";
import {
    listMcpServers,
    discoverMcpTools,
    saveMcpServer,
    deleteMcpServer,
    type McpServer,
    type McpTool,
} from "../api/aiWorkspace";
import AdminFormDialog from "./AdminFormDialog.vue";
import SecretInput from "./SecretInput.vue";

const servers = ref<McpServer[]>([]);
const tools = ref<McpTool[]>([]);
const busy = ref(false);
const editor = ref(false);
const editing = ref(false);
const error = ref("");
const name = ref("");
const endpoint = ref("");
const token = ref("");
const authorized = ref<string[]>([]);
const hasToken = ref(false);
watch(editor, (open) => {
    if (!open) token.value = "";
});

async function run(operation: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await operation();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "MCP 操作失败";
    } finally {
        busy.value = false;
    }
}

async function reload() {
    servers.value = (await listMcpServers()) ?? [];
}
function edit(server?: McpServer) {
    editing.value = !!server;
    name.value = server?.name ?? "";
    endpoint.value = server?.endpoint ?? "";
    authorized.value = [...(server?.allowedTools ?? [])];
    hasToken.value = !!server?.credentialConfigured;
    token.value = "";
    tools.value = [];
    error.value = "";
    editor.value = true;
}
function resetTools() {
    tools.value = [];
    authorized.value = [];
}
function settings() {
    return {
        endpoint: endpoint.value,
        token: token.value || undefined,
        allowedTools: authorized.value,
    };
}
function discover() {
    return run(async () => {
        tools.value =
            (await discoverMcpTools(
                editing.value ? name.value : "",
                settings(),
            )) ?? [];
    });
}
function save() {
    return run(async () => {
        if (
            !editing.value &&
            servers.value.some((item) => item.name === name.value)
        )
            throw new Error("服务名称已存在，请从列表编辑。");
        await saveMcpServer(name.value, settings());
        await reload();
        editor.value = false;
    });
}
async function remove(server: McpServer) {
    if (
        !(await confirmAdmin({
            title: "删除 MCP 服务",
            message: `删除 MCP 服务「${server.name}」？`,
            confirmLabel: "删除服务",
        }))
    )
        return;
    return run(async () => {
        await deleteMcpServer(server.name);
        await reload();
    });
}

onMounted(() => run(reload));
</script>

<template>
    <section class="card">
        <div class="section-head">
            <h2>MCP 服务</h2>
            <button type="button" :disabled="busy" @click="edit()">
                新增服务
            </button>
        </div>
        <p v-if="error && !editor" class="error" role="alert">{{ error }}</p>
        <p v-if="!servers.length && !busy">暂无 MCP 服务。</p>
        <ul v-else class="tool-list">
            <li v-for="server in servers" :key="server.name">
                <div>
                    <strong>{{ server.name }}</strong>
                    <p>{{ server.endpoint }}</p>
                    <small
                        >已授权
                        {{ server.allowedTools.length }} 个只读工具</small
                    >
                </div>
                <div class="action-row">
                    <button
                        type="button"
                        class="secondary"
                        @click="edit(server)"
                    >
                        编辑</button
                    ><button
                        type="button"
                        class="secondary danger"
                        :disabled="busy"
                        @click="remove(server)"
                    >
                        删除
                    </button>
                </div>
            </li>
        </ul>
    </section>
    <AdminFormDialog
        v-model="editor"
        :title="editing ? '编辑 MCP 服务' : '新增 MCP 服务'"
        :busy="busy"
    >
        <form class="tool-form" @submit.prevent="save">
            <label
                >服务名称
                <input
                    v-model.trim="name"
                    :readonly="editing"
                    pattern="[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}"
                    required
            /></label>
            <label
                >Streamable HTTP 地址
                <input
                    v-model.trim="endpoint"
                    type="url"
                    placeholder="https://example.com/mcp"
                    required
                    @change="resetTools"
            /></label>
            <div>
                Bearer Token（可选）<SecretInput
                    v-model="token"
                    label="访问令牌"
                    :placeholder="
                        hasToken ? '已保存凭证，留空沿用' : '输入访问令牌'
                    "
                />
            </div>
            <button
                type="button"
                class="secondary"
                :disabled="busy || !endpoint"
                @click="discover"
            >
                刷新工具目录
            </button>
            <fieldset v-if="tools.length" :disabled="busy">
                <legend>允许模型使用的工具</legend>
                <label v-for="tool in tools" :key="tool.name"
                    ><input
                        v-model="authorized"
                        type="checkbox"
                        :value="tool.name"
                    />
                    {{ tool.name }} <small>{{ tool.description }}</small></label
                >
            </fieldset>
            <p v-else-if="authorized.length">
                已授权 {{ authorized.join("、") }}。刷新目录可调整选择。
            </p>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <button type="submit" :disabled="busy">保存 MCP 服务</button>
        </form>
    </AdminFormDialog>
</template>

<style scoped>
.tool-list {
    list-style: none;
    padding: 0;
}
.tool-list li {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    padding: 12px 0;
    border-bottom: 1px solid var(--admin-border);
    overflow-wrap: anywhere;
}
.tool-list p {
    margin: 3px 0;
}
.tool-form {
    display: grid;
    gap: 12px;
}
.tool-form > label {
    display: grid;
    gap: 4px;
}
.tool-form small {
    display: block;
    margin: 4px 0 8px 24px;
}
.tool-form button {
    justify-self: start;
}
</style>
