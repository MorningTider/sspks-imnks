<script setup lang="ts">
import { onMounted, ref } from "vue";
import { request } from "../api/request";

interface PlatformSettings {
    publicBaseUrl: string;
    storageDirectory: string;
    maxFileBytes: number;
    maxRequestBytes: number;
}

const settings = ref<PlatformSettings | null>(null);
const loading = ref(true);
const error = ref("");

function formatLimit(bytes: number) {
    return bytes < 0 ? "无限制" : bytes.toLocaleString("zh-CN") + " 字节";
}

async function load() {
    loading.value = true;
    error.value = "";
    try {
        settings.value = await request<PlatformSettings>(
            "/api/admin/platform/settings",
        );
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取系统设置。";
    } finally {
        loading.value = false;
    }
}

onMounted(load);
</script>

<template>
    <section class="card">
        <div class="section-head">
            <h2>当前部署设置</h2>
            <button
                type="button"
                class="secondary"
                :disabled="loading"
                @click="load"
            >
                刷新
            </button>
        </div>
        <p v-if="loading" role="status">正在读取系统设置…</p>
        <p v-else-if="error" class="error" role="alert">{{ error }}</p>
        <dl v-else-if="settings">
            <dt>套件源公开地址</dt>
            <dd>{{ settings.publicBaseUrl || "未配置" }}</dd>
            <dt>安装包存储目录</dt>
            <dd>{{ settings.storageDirectory }}</dd>
            <dt>单个文件上传上限</dt>
            <dd>{{ formatLimit(settings.maxFileBytes) }}</dd>
            <dt>单次上传请求上限</dt>
            <dd>{{ formatLimit(settings.maxRequestBytes) }}</dd>
        </dl>
        <p>修改部署配置后重启服务生效。</p>
    </section>
</template>

<style scoped>
dd {
    overflow-wrap: anywhere;
}
</style>
