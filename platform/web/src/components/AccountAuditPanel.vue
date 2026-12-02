<script setup lang="ts">
import { onMounted, ref } from "vue";
import { getAccountAudit, type AccountAuditEvent } from "../api/adminAccount";

const events = ref<AccountAuditEvent[]>([]);
const loading = ref(true);
const error = ref("");
const actionLabels: Record<string, string> = {
    LOGIN_SUCCEEDED: "登录成功",
    LOGIN_FAILED: "登录失败",
    LOGOUT: "退出登录",
    PASSWORD_CHANGED: "修改密码",
};
const timeFormat = new Intl.DateTimeFormat("zh-CN", {
    dateStyle: "medium",
    timeStyle: "medium",
});

async function loadAudit() {
    loading.value = true;
    error.value = "";
    try {
        events.value = (await getAccountAudit()) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法加载账号审计。";
    } finally {
        loading.value = false;
    }
}

onMounted(loadAudit);
</script>

<template>
    <section class="card">
        <div class="section-head">
            <h2>最近的账号操作</h2>
            <button
                type="button"
                class="secondary"
                :disabled="loading"
                @click="loadAudit"
            >
                刷新
            </button>
        </div>
        <p v-if="loading" role="status">正在加载审计记录…</p>
        <p v-else-if="error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="!events.length">暂无审计记录。</p>
        <table v-else>
            <thead>
                <tr>
                    <th scope="col">时间</th>
                    <th scope="col">账号</th>
                    <th scope="col">操作</th>
                </tr>
            </thead>
            <tbody>
                <tr v-for="event in events" :key="event.id">
                    <td>{{ timeFormat.format(event.occurredAt) }}</td>
                    <td>{{ event.username ?? "未知账号" }}</td>
                    <td>{{ actionLabels[event.action] ?? event.action }}</td>
                </tr>
            </tbody>
        </table>
    </section>
</template>
