<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from "vue";
import { request } from "../api/request";
import AdminFormDialog from "./AdminFormDialog.vue";

import {
    GITHUB_API_ORIGIN,
    gitCredentialsUrl as endpoint,
    listGitCredentials,
    probeGithubCredential,
    type GitCredential,
} from "../api/gitCredentials";
import { formatDateTime } from "../utils/dateTime";

const credentials = ref<GitCredential[]>([]);
const editing = ref<string | null>(null);
const editorOpen = ref(false);
const form = reactive({
    name: "",
    origin: "",
    username: "",
    enabled: true,
    secret: "",
});
const busy = ref(false);
const error = ref("");
const notice = ref("");

const bound = computed(() =>
    credentials.value.some((c) => c.id === editing.value && c.githubApiBound),
);
const probing = ref("");
watch(editorOpen, (open) => {
    if (!open) form.secret = "";
});

async function probe(credential: GitCredential) {
    busy.value = true;
    probing.value = credential.id;
    error.value = "";
    notice.value = "";
    try {
        const result = await probeGithubCredential(credential.id);
        if (!result) throw new Error("未收到 GitHub 测试结果");
        const parts = [credential.name, "GitHub API 认证成功"];
        if (result.remaining != null && result.limit != null)
            parts.push("剩余额度 " + result.remaining + " / " + result.limit);
        if (result.resetAt != null)
            parts.push(
                "重置时间 " + formatDateTime(result.resetAt) + "（北京时间）",
            );
        notice.value = parts.join(" · ");
        if (!result.usernameMatches)
            error.value =
                "令牌所属账号与已填的 Git 用户名不一致，请核对后再使用。";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "GitHub 连接测试失败";
    } finally {
        probing.value = "";
        busy.value = false;
    }
}

function edit(credential?: GitCredential) {
    editing.value = credential?.id ?? null;
    form.name = credential?.name ?? "";
    form.origin = credential?.origin ?? "";
    form.username = credential?.username ?? "";
    form.enabled = credential?.enabled ?? true;
    form.secret = "";
    notice.value = "";
    error.value = "";
    editorOpen.value = true;
}

function startGitHubApi() {
    edit();
    form.name = "GitHub 公开版本检查";
    form.origin = GITHUB_API_ORIGIN;
}

function startNew() {
    edit();
}

async function load() {
    busy.value = true;
    try {
        credentials.value = await listGitCredentials();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "读取凭证失败";
    } finally {
        busy.value = false;
    }
}

async function save() {
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        const saved = await request<GitCredential>(
            editing.value
                ? endpoint + "/" + encodeURIComponent(editing.value)
                : endpoint,
            {
                method: editing.value ? "PUT" : "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ ...form, secret: form.secret || null }),
            },
        );
        if (saved) {
            credentials.value = [
                ...credentials.value.filter(
                    (credential) => credential.id !== saved.id,
                ),
                saved,
            ].sort((left, right) => left.name.localeCompare(right.name));
            form.secret = "";
            editorOpen.value = false;
            notice.value = "凭证已保存";
        }
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "保存凭证失败";
    } finally {
        busy.value = false;
    }
}

onMounted(load);
</script>

<template>
    <section class="card">
        <div class="section-head config-list-header">
            <h2>已保存凭证</h2>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="startGitHubApi"
            >
                新建 GitHub API 凭证
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="startNew"
            >
                新建凭证
            </button>
        </div>
        <p v-if="error && !editorOpen" role="alert" class="error">
            {{ error }}
        </p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy && !editorOpen && !probing" role="status">
            正在读取凭证…
        </p>
        <p v-else-if="!credentials.length && !error" class="empty">
            暂无 Git 凭证。
        </p>
        <div v-if="credentials.length" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">凭证名称</th>
                        <th scope="col">凭证主机</th>
                        <th scope="col">Git 用户名</th>
                        <th scope="col">状态</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="credential in credentials" :key="credential.id">
                        <th scope="row">{{ credential.name }}</th>
                        <td>{{ credential.origin }}</td>
                        <td>{{ credential.username }}</td>
                        <td>
                            {{ credential.enabled ? "已启用" : "已停用"
                            }}<small v-if="credential.githubApiBound">
                                · 已绑定上游检查</small
                            >
                        </td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="edit(credential)"
                            >
                                编辑
                            </button>
                            <button
                                v-if="credential.origin === GITHUB_API_ORIGIN"
                                type="button"
                                class="secondary"
                                :disabled="busy || !credential.enabled"
                                @click="probe(credential)"
                            >
                                {{
                                    probing === credential.id
                                        ? "测试中…"
                                        : "测试连接"
                                }}
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
    <AdminFormDialog
        v-model="editorOpen"
        :title="editing ? '编辑凭证' : '新建凭证'"
        :busy="busy"
    >
        <form class="credential-form" @submit.prevent="save">
            <label
                >凭证名称<input
                    v-model="form.name"
                    required
                    maxlength="120"
                    :disabled="busy"
            /></label>
            <label
                >凭证主机<input
                    v-model="form.origin"
                    type="url"
                    placeholder="https://git.example.com"
                    required
                    maxlength="255"
                    :disabled="busy || bound"
            /></label>
            <label
                >Git 用户名<input
                    v-model="form.username"
                    required
                    maxlength="255"
                    :disabled="busy"
            /></label>
            <p v-if="bound && !form.enabled" role="alert" class="error">
                停用后 GitHub 版本检查将失败。可先在「构建与上游 →
                定时检查与发现」切换为其他凭证或匿名查询。
            </p>
            <p v-else-if="bound" class="muted">
                上游检查正在使用该凭证。更换令牌后，请保存并测试连接。更换主机前需先在「定时检查与发现」中解除绑定。
            </p>
            <p class="muted" v-else-if="form.origin === GITHUB_API_ORIGIN">
                请使用仅可读取公开仓库的专用令牌。在「定时检查与发现」设置平台默认凭证，或在「编辑项目」里为
                GitHub 仓库单独选择。
            </p>
            <label
                >Token 或密码<input
                    v-model="form.secret"
                    type="password"
                    autocomplete="new-password"
                    :required="!editing"
                    maxlength="4096"
                    :disabled="busy"
                />
                <small v-if="editing"
                    >留空保留现有值。<template v-if="!bound"
                        >修改主机时须填写新凭证。</template
                    ></small
                >
            </label>
            <label class="credential-enabled"
                ><input
                    v-model="form.enabled"
                    type="checkbox"
                    :disabled="busy"
                />
                启用凭证</label
            >
            <div>
                <button type="submit" :disabled="busy">
                    {{ busy ? "处理中…" : "保存凭证" }}
                </button>
            </div>
        </form>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
    </AdminFormDialog>
</template>

<style scoped>
.credential-form {
    display: grid;
    gap: 14px;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 17rem), 1fr));
}
.credential-form label:not(.credential-enabled) {
    display: grid;
    gap: 6px;
    align-content: start;
}
.credential-enabled {
    display: flex;
    align-items: center;
    gap: 6px;
}
</style>
