<script setup lang="ts">
import { ref } from "vue";
import { request } from "../api/request";

interface CatalogCredit {
    developer: string;
    developerUrl: string;
    publisher: string;
}

const props = defineProps<{ artifactId: string }>();
const path =
    "/api/admin/packages/" +
    encodeURIComponent(props.artifactId) +
    "/catalog-credit";
const credit = ref<CatalogCredit | null>(null);
const busy = ref(false);
const error = ref("");
const message = ref("");

async function load() {
    if (credit.value || busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        const data = await request<CatalogCredit>(path);
        if (!data) throw new Error("未返回目录署名");
        credit.value = data;
    } catch (cause) {
        error.value =
            cause instanceof Error ? cause.message : "无法加载目录署名";
    } finally {
        busy.value = false;
    }
}

async function save() {
    if (!credit.value || busy.value) return;
    busy.value = true;
    message.value = error.value = "";
    try {
        await request(path, {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(credit.value),
        });
        message.value = "目录署名已保存";
    } catch (cause) {
        error.value =
            cause instanceof Error ? cause.message : "无法保存目录署名";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <details class="credits" @toggle="load">
        <summary>补充目录署名</summary>
        <p>
            仅影响此版本在网页和群晖套件源中的展示，安装包保持原样。留空沿用包内声明，填写发布者后自动链接到平台套件页。
        </p>
        <form v-if="credit" @submit.prevent="save" @input="message = ''">
            <label
                >开发者<input
                    v-model.trim="credit.developer"
                    maxlength="120"
                    :disabled="busy"
            /></label>
            <label
                >开发者主页<input
                    v-model.trim="credit.developerUrl"
                    type="url"
                    maxlength="2048"
                    :disabled="busy"
                    placeholder="上游仓库地址"
            /></label>
            <label
                >发布者<input
                    v-model.trim="credit.publisher"
                    maxlength="120"
                    :disabled="busy"
            /></label>
            <button type="submit" class="secondary" :disabled="busy">
                保存署名
            </button>
        </form>
        <p v-if="busy" role="status">正在处理…</p>
        <p v-if="message" role="status">{{ message }}</p>
        <p v-if="error" role="alert">{{ error }}</p>
    </details>
</template>

<style scoped>
.credits {
    margin: 1rem 0;
}
summary {
    cursor: pointer;
    font-weight: 600;
}
form {
    display: flex;
    align-items: end;
    flex-wrap: wrap;
    gap: 12px;
}
label {
    display: grid;
    flex: 1 1 10rem;
    min-width: 0;
    gap: 4px;
}
label:nth-child(2) {
    flex-grow: 2;
}
input {
    min-width: 0;
    width: 100%;
}
</style>
