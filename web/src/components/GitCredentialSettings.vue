<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import { request } from "../api/request";
import AdminFormDialog from "./AdminFormDialog.vue";

interface GitCredential {
    id: string;
    name: string;
    origin: string;
    username: string;
    enabled: boolean;
}

const endpoint = "/api/admin/upstream/git-credentials";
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

function startNew() {
    edit();
}

async function load() {
    busy.value = true;
    try {
        credentials.value = (await request<GitCredential[]>(endpoint)) ?? [];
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
                @click="startNew"
            >
                新建凭证
            </button>
        </div>
        <p v-if="error && !editorOpen" role="alert" class="error">
            {{ error }}
        </p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="busy && !editorOpen" role="status">正在读取凭证…</p>
        <p v-else-if="!credentials.length && !error" class="empty">
            暂无 Git 凭证。
        </p>
        <div v-if="credentials.length" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">凭证名称</th>
                        <th scope="col">仓库主机</th>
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
                        <td>{{ credential.enabled ? "已启用" : "已停用" }}</td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="edit(credential)"
                            >
                                编辑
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
                >仓库主机<input
                    v-model="form.origin"
                    type="url"
                    placeholder="https://git.example.com"
                    required
                    maxlength="255"
                    :disabled="busy"
            /></label>
            <label
                >Git 用户名<input
                    v-model="form.username"
                    required
                    maxlength="255"
                    :disabled="busy"
            /></label>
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
                    >留空保留现有值。修改主机时须填写新凭证。</small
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
