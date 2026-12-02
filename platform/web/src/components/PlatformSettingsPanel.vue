<script setup lang="ts">
import { onMounted, ref } from "vue";
import { request } from "../api/request";

interface PlatformSettings {
    publicBaseUrl: string;
    storageDirectory: string;
    maxFileBytes: number;
    maxRequestBytes: number;
    archiveRecoveryDays: number;
}

interface RetentionCandidate {
    id: string;
    display_name: string;
    version: string;
    created_at: string;
    size_bytes: number;
}

const minimumAgeDays = ref(90);
const previewDays = ref<number>();
const candidates = ref<RetentionCandidate[]>();
const previewing = ref(false);
const previewError = ref("");
const archived = ref("");

async function archiveDraft(item: RetentionCandidate) {
    if (previewDays.value === undefined || previewing.value) return;
    previewing.value = true;
    previewError.value = "";
    archived.value = "";
    try {
        await request(
            "/api/admin/packages/" + encodeURIComponent(item.id) + "/archive",
            {
                method: "POST",
                body: new URLSearchParams({
                    minimumAgeDays: String(previewDays.value),
                }),
            },
        );
        candidates.value = candidates.value?.filter(
            (candidate) => candidate.id !== item.id,
        );
        archived.value =
            item.display_name +
            " " +
            item.version +
            " 已归档。可在套件管理中恢复。";
    } catch (failure) {
        previewError.value =
            failure instanceof Error ? failure.message : "无法归档草稿。";
    } finally {
        previewing.value = false;
    }
}

async function previewRetention() {
    const days = minimumAgeDays.value;
    archived.value = "";
    previewing.value = true;
    previewError.value = "";
    candidates.value = undefined;
    try {
        candidates.value =
            (await request<RetentionCandidate[]>(
                "/api/admin/packages/retention-candidates?minimumAgeDays=" +
                    encodeURIComponent(days),
            )) ?? [];
        previewDays.value = days;
    } catch (failure) {
        previewError.value =
            failure instanceof Error ? failure.message : "无法预览过期草稿。";
    } finally {
        previewing.value = false;
    }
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
            <dt>归档恢复期限</dt>
            <dd>{{ settings.archiveRecoveryDays }} 天</dd>
        </dl>
        <p>修改部署配置后重启服务生效。</p>
    </section>
    <section class="card">
        <h2>草稿保留预览</h2>
        <form @submit.prevent="previewRetention">
            <label
                >保留天数<input
                    v-model.number="minimumAgeDays"
                    type="number"
                    min="1"
                    max="3650"
                    required
                    :disabled="previewing"
            /></label>
            <button type="submit" class="secondary" :disabled="previewing">
                预览候选
            </button>
        </form>
        <p>仅列出超期且未被引用的草稿，最多显示 100 条。</p>
        <p v-if="archived" role="status">{{ archived }}</p>
        <p v-if="previewing" role="status">正在查询草稿…</p>
        <p v-else-if="previewError" class="error" role="alert">
            {{ previewError }}
        </p>
        <template v-if="candidates">
            <p v-if="!candidates.length">
                没有超过 {{ previewDays }} 天的未引用草稿。
            </p>
            <ul v-else>
                <li v-for="item in candidates" :key="item.id">
                    {{ item.display_name }} {{ item.version }} ·
                    {{ new Date(item.created_at).toLocaleString("zh-CN") }} ·
                    {{ formatLimit(item.size_bytes) }}
                    <button
                        type="button"
                        class="secondary"
                        :disabled="previewing"
                        @click="archiveDraft(item)"
                    >
                        归档草稿
                    </button>
                </li>
            </ul>
        </template>
    </section>
</template>

<style scoped>
dd {
    overflow-wrap: anywhere;
}
</style>
