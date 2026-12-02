<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import { request } from "../api/request";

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
            edit(saved);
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
        <div class="section-head">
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
        <p v-if="!credentials.length && !busy && !error">暂无 Git 凭证。</p>
        <ul v-else class="credential-list">
            <li v-for="credential in credentials" :key="credential.id">
                <div>
                    <strong>{{ credential.name }}</strong>
                    <small
                        >{{ credential.origin }} ·
                        {{ credential.enabled ? "已启用" : "已停用" }}</small
                    >
                </div>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="edit(credential)"
                >
                    编辑
                </button>
            </li>
        </ul>
    </section>
    <section class="card">
        <h2>{{ editing ? "编辑凭证" : "新建凭证" }}</h2>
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
        <p v-if="notice" role="status">{{ notice }}</p>
    </section>
</template>

<style scoped>
.credential-list {
    padding: 0;
    list-style: none;
}
.credential-list li {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    padding: 10px 0;
    border-bottom: 1px solid var(--admin-border);
    overflow-wrap: anywhere;
}
.credential-list small {
    display: block;
}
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
