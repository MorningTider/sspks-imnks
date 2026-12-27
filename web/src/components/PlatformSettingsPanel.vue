<script setup lang="ts">
import { onMounted, ref } from "vue";
import { request } from "../api/request";
import { formatLimit } from "../utils/formatLimit";

defineProps<{ links: { id: string; label: string }[] }>();
const emit = defineEmits<{ navigate: [section: string] }>();
interface PlatformSettings {
    publicBaseUrl: string;
    storageDirectory: string;
    maxFileBytes: number;
    maxRequestBytes: number;
    archiveRecoveryDays: number;
}

const settings = ref<PlatformSettings | null>(null);
const loading = ref(true);
const error = ref("");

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
        <dl v-else-if="settings" class="settings-list">
            <div class="setting-row">
                <dt>套件源公开地址</dt>
                <dd>
                    <code v-if="settings.publicBaseUrl">{{
                        settings.publicBaseUrl
                    }}</code><span v-else>未配置</span>
                </dd>
            </div>
            <div class="setting-row">
                <dt>安装包存储目录</dt>
                <dd>
                    <code>{{ settings.storageDirectory }}</code>
                </dd>
            </div>
            <div class="setting-row">
                <dt>单个文件上传上限</dt>
                <dd
                    :title="
                        settings.maxFileBytes < 0
                            ? undefined
                            : settings.maxFileBytes.toLocaleString('zh-CN') +
                              ' 字节'
                    "
                >
                    {{ formatLimit(settings.maxFileBytes) }}
                </dd>
            </div>
            <div class="setting-row">
                <dt>单次上传请求上限</dt>
                <dd
                    :title="
                        settings.maxRequestBytes < 0
                            ? undefined
                            : settings.maxRequestBytes.toLocaleString('zh-CN') +
                              ' 字节'
                    "
                >
                    {{ formatLimit(settings.maxRequestBytes) }}
                </dd>
            </div>
            <div class="setting-row">
                <dt>归档恢复期限</dt>
                <dd>{{ settings.archiveRecoveryDays }} 天</dd>
            </div>
        </dl>
        <p v-if="settings && !loading && !error" class="settings-note">
            修改部署配置后重启服务生效。
        </p>
    </section>
    <section class="card">
        <h2>配置入口</h2>
        <p class="settings-note">
            各项设置已移到对应菜单。构建镜像、依赖归档和环境预设可在「构建环境」中管理。
        </p>
        <div class="row-actions">
            <button
                v-for="link in links"
                :key="link.id"
                class="secondary"
                type="button"
                @click="emit('navigate', link.id)"
            >
                {{ link.label }}
            </button>
        </div>
    </section>
</template>

<style scoped>
.row-actions {
    margin-top: 16px;
    flex-wrap: wrap;
}
.section-head {
    align-items: center;
    gap: 16px;
}

.section-head h2 {
    margin: 0;
}

.settings-list {
    margin: 16px 0 0;
    border-top: 1px solid var(--admin-border);
}

.setting-row {
    display: grid;
    grid-template-columns: minmax(0, 11rem) minmax(0, 1fr);
    align-items: baseline;
    gap: 12px 20px;
    padding: 13px 0;
    border-bottom: 1px solid var(--admin-border);
    font-size: 14px;
}

dt {
    color: #4d646a;
}

dd {
    margin: 0;
    overflow-wrap: anywhere;
}

dd code {
    font-size: 0.92em;
}

.settings-note {
    margin: 14px 0 0;
    font-size: 13px;
}

@media (max-width: 540px) {
    .setting-row {
        grid-template-columns: minmax(0, 1fr);
        gap: 5px;
    }
}
</style>
