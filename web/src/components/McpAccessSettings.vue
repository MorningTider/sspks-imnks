<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import {
    issueMcpAccessToken,
    listMcpAccessTokens,
    platformMcpPath,
    revokeMcpAccessToken,
    type McpAccessToken,
} from "../api/mcpAccess";
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatDateTime } from "../utils/dateTime";
import AdminFormDialog from "./AdminFormDialog.vue";

const projects = ref<BuildProject[]>([]);
const tokens = ref<McpAccessToken[]>([]);
const projectsById = computed(
    () => new Map(projects.value.map((project) => [project.id, project.name])),
);
const endpoint = new URL(platformMcpPath, window.location.origin).href;
const busy = ref(false);
const editorOpen = ref(false);
const secretOpen = ref(false);
const error = ref("");
const notice = ref("");
const name = ref("");
const projectId = ref("");
const triggerAllowed = ref(false);
const expiresInDays = ref(90);
const secret = ref("");
const copyNotice = ref("");

watch(secretOpen, (open) => {
    if (!open) {
        secret.value = "";
        copyNotice.value = "";
    }
});

async function run(operation: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        await operation();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "MCP 操作失败";
    } finally {
        busy.value = false;
    }
}

function reload() {
    return run(async () => {
        const [saved, availableProjects] = await Promise.all([
            listMcpAccessTokens(),
            listBuildProjects(),
        ]);
        tokens.value = saved ?? [];
        projects.value = availableProjects ?? [];
    });
}

function create() {
    name.value = "";
    projectId.value = "";
    triggerAllowed.value = false;
    expiresInDays.value = 90;
    error.value = "";
    editorOpen.value = true;
}

function issue() {
    return run(async () => {
        const issued = await issueMcpAccessToken({
            name: name.value.trim(),
            projectId: projectId.value,
            triggerAllowed: triggerAllowed.value,
            expiresInDays: expiresInDays.value,
        });
        if (!issued) throw new Error("平台未返回令牌");
        tokens.value = [issued.credential, ...tokens.value];
        editorOpen.value = false;
        secret.value = issued.token;
        secretOpen.value = true;
    });
}

async function revoke(token: McpAccessToken) {
    if (
        !(await confirmAdmin({
            title: "撤销 MCP 令牌",
            message: `撤销「${token.name}」后，使用它的客户端将立即失去访问权限。`,
            confirmLabel: "撤销令牌",
        }))
    ) {
        return;
    }
    await run(async () => {
        await revokeMcpAccessToken(token.id);
        tokens.value = (await listMcpAccessTokens()) ?? [];
        notice.value = "令牌已撤销。";
    });
}

function status(token: McpAccessToken) {
    if (token.revokedAt) return "已撤销";
    if (!projectsById.value.has(token.projectId)) return "项目已删除";
    if (token.expiresAt <= Date.now()) return "已过期";
    return "有效";
}

async function copy(value: string) {
    try {
        await navigator.clipboard.writeText(value);
        return "已复制。";
    } catch {
        return "浏览器未能访问剪贴板，请选中文本后手动复制。";
    }
}

async function copyEndpoint() {
    notice.value = await copy(endpoint);
}

async function copySecret() {
    copyNotice.value = await copy(secret.value);
}

onMounted(reload);
</script>

<template>
    <section class="panel mcp-access">
        <div class="section-head">
            <div>
                <h2>外部 AI 接入</h2>
                <p>
                    将 Streamable HTTP 地址填入客户端，使用
                    <code>Authorization: Bearer &lt;Token&gt;</code> 连接。
                </p>
            </div>
            <button
                type="button"
                :disabled="busy || !projects.length"
                @click="create"
            >
                生成令牌
            </button>
        </div>
        <div class="mcp-endpoint">
            <label>
                MCP 地址
                <input :value="endpoint" readonly />
            </label>
            <button type="button" class="secondary" @click="copyEndpoint">
                复制地址
            </button>
        </div>
        <p v-if="error && !editorOpen" class="error" role="alert">
            {{ error }}
        </p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy && !tokens.length">正在读取接入配置…</p>
        <div v-else-if="tokens.length" class="table-scroll">
            <table>
                <thead>
                    <tr>
                        <th scope="col">令牌名称</th>
                        <th scope="col">授权项目</th>
                        <th scope="col">权限</th>
                        <th scope="col">到期时间</th>
                        <th scope="col">状态</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="token in tokens" :key="token.id">
                        <th scope="row">{{ token.name }}</th>
                        <td>
                            {{
                                projectsById.get(token.projectId) ??
                                token.projectId
                            }}
                        </td>
                        <td>
                            {{
                                token.triggerAllowed
                                    ? "读取及触发流水线"
                                    : "只读"
                            }}
                        </td>
                        <td>{{ formatDateTime(token.expiresAt) }}</td>
                        <td>{{ status(token) }}</td>
                        <td>
                            <button
                                v-if="!token.revokedAt"
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="revoke(token)"
                            >
                                撤销
                            </button>
                            <span v-else>—</span>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <p v-else-if="!error">暂无接入令牌。</p>
        <p v-if="!busy && !projects.length && !error">
            创建项目后即可签发令牌。
        </p>
    </section>

    <AdminFormDialog v-model="editorOpen" title="生成 MCP 令牌" :busy="busy">
        <form class="mcp-token-form" @submit.prevent="issue">
            <label>
                令牌名称
                <input
                    v-model.trim="name"
                    required
                    maxlength="80"
                    placeholder="例如 Codex · BookOrbit"
                />
            </label>
            <label>
                授权项目
                <select v-model="projectId" required>
                    <option value="" disabled>选择一个项目</option>
                    <option
                        v-for="project in projects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <label>
                有效期（天）
                <input
                    v-model.number="expiresInDays"
                    type="number"
                    min="1"
                    max="365"
                    step="1"
                    required
                />
            </label>
            <label class="mcp-permission">
                <input v-model="triggerAllowed" type="checkbox" />
                允许触发流水线
            </label>
            <small
                >所有令牌均可读取授权项目的执行记录、日志和产物；允许触发时，现有自动发布节点也会照常执行。</small
            >
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <button type="submit" :disabled="busy">生成令牌</button>
        </form>
    </AdminFormDialog>

    <AdminFormDialog v-model="secretOpen" title="MCP 令牌已生成">
        <div class="mcp-token-form">
            <p>令牌明文只显示一次。请复制后保存到客户端的凭据配置。</p>
            <label>
                访问令牌
                <input
                    :value="secret"
                    readonly
                    autocomplete="off"
                    spellcheck="false"
                />
            </label>
            <button type="button" class="secondary" @click="copySecret">
                复制令牌
            </button>
            <small v-if="copyNotice" role="status">{{ copyNotice }}</small>
        </div>
    </AdminFormDialog>
</template>

<style scoped>
.mcp-access,
.mcp-token-form {
    display: grid;
    gap: 14px;
}
.mcp-access :is(p, h2),
.mcp-token-form p {
    margin: 0;
}
.mcp-endpoint {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 8px;
}
.mcp-endpoint label {
    flex: 1 1 16rem;
}
.mcp-endpoint label,
.mcp-token-form label {
    display: grid;
    gap: 6px;
}
.mcp-token-form .mcp-permission {
    display: flex;
    align-items: center;
}
.table-scroll {
    overflow-x: auto;
}
td:last-child {
    white-space: nowrap;
}
</style>
