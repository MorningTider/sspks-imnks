<script setup lang="ts">
import { ref } from "vue";
import { changeAdminPassword } from "../api/adminAccount";

const emit = defineEmits<{ changed: [] }>();
const currentPassword = ref("");
const newPassword = ref("");
const confirmation = ref("");
const busy = ref(false);
const error = ref("");

async function save() {
    if (busy.value) return;
    error.value = "";
    if (newPassword.value !== confirmation.value) {
        error.value = "两次输入的新密码不一致。";
        return;
    }
    if (new TextEncoder().encode(newPassword.value).length > 72) {
        error.value = "新密码不能超过 72 字节。";
        return;
    }
    busy.value = true;
    try {
        await changeAdminPassword(currentPassword.value, newPassword.value);
        currentPassword.value = "";
        newPassword.value = "";
        confirmation.value = "";
        emit("changed");
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "修改密码失败";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <form class="card login" @submit.prevent="save">
        <h2>修改密码</h2>
        <p>保存后当前会话将退出，请使用新密码登录。</p>
        <label
            >当前密码<input
                v-model="currentPassword"
                type="password"
                autocomplete="current-password"
                required
                :disabled="busy"
        /></label>
        <label
            >新密码<input
                v-model="newPassword"
                type="password"
                autocomplete="new-password"
                required
                minlength="12"
                maxlength="72"
                :disabled="busy"
        /></label>
        <label
            >确认新密码<input
                v-model="confirmation"
                type="password"
                autocomplete="new-password"
                required
                minlength="12"
                maxlength="72"
                :disabled="busy"
        /></label>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <button type="submit" :disabled="busy">
            {{ busy ? "正在保存…" : "保存并退出" }}
        </button>
    </form>
</template>
