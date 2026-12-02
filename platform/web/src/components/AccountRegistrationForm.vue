<script setup lang="ts">
import { ref } from "vue";
import { registerAccount } from "../api/adminAccount";

defineProps<{ firstRegistration: boolean }>();

const emit = defineEmits<{ registered: [username: string] }>();
const username = ref("");
const password = ref("");
const confirmation = ref("");
const token = ref("");
const busy = ref(false);
const error = ref("");

async function register() {
    if (busy.value) return;
    error.value = "";
    if (password.value !== confirmation.value) {
        error.value = "两次输入的密码不一致。";
        return;
    }
    busy.value = true;
    try {
        await registerAccount(username.value, password.value, token.value);
        password.value = "";
        confirmation.value = "";
        token.value = "";
        emit("registered", username.value);
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "注册失败";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <form class="card login" @submit.prevent="register">
        <h2>注册用户</h2>
        <label
            >账号<input
                v-model.trim="username"
                autocomplete="username"
                required
                pattern="[a-zA-Z0-9_.\-]{3,64}"
                :disabled="busy"
        /></label>
        <label
            >密码<input
                v-model="password"
                type="password"
                autocomplete="new-password"
                required
                minlength="12"
                maxlength="72"
                :disabled="busy"
        /></label>
        <label
            >确认密码<input
                v-model="confirmation"
                type="password"
                autocomplete="new-password"
                required
                :disabled="busy"
        /></label>
        <label v-if="firstRegistration"
            >初始化令牌<input
                v-model.trim="token"
                type="password"
                autocomplete="off"
                required
                minlength="64"
                maxlength="64"
                :disabled="busy"
        /></label>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <button type="submit" :disabled="busy">
            {{ busy ? "正在注册…" : "注册并前往登录" }}
        </button>
    </form>
</template>
