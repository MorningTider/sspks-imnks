<script setup lang="ts">
import AutomationSettingsPanel from "./AutomationSettingsPanel.vue";
import GitFetchSettingsPanel from "./GitFetchSettingsPanel.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import { nextTick, onMounted, ref } from "vue";
import { request } from "../api/request";
import BuildDependencyArchivesPanel from "./BuildDependencyArchivesPanel.vue";
import BuildImagesPanel from "./BuildImagesPanel.vue";

const emit = defineEmits<{ openBuildHistory: [] }>();
const props = defineProps<{
    focus?: "presets" | "images" | "dependencies" | "";
}>();
const images = ref<InstanceType<typeof BuildImagesPanel>>();
const dependencies = ref<InstanceType<typeof BuildDependencyArchivesPanel>>();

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
    if (bytes < 0) return "无限制";
    const units = ["字节", "KiB", "MiB", "GiB", "TiB"];
    let unit = 0;
    let value = bytes;
    while (value >= 1024 && unit < units.length - 1) {
        value /= 1024;
        unit++;
    }
    return (
        value.toLocaleString("zh-CN", { maximumFractionDigits: 2 }) +
        " " +
        units[unit]
    );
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

onMounted(async () => {
    await load();
    await nextTick();
    const target =
        props.focus === "images"
            ? images.value
            : props.focus === "dependencies"
              ? dependencies.value
              : undefined;
    target?.$el.scrollIntoView({ block: "start" });
});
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
    <AutomationSettingsPanel
        @saved="load"
        :focus-environments="focus === 'presets'"
    />
    <GitFetchSettingsPanel />
    <BuildImagesPanel ref="images" />
    <section class="card">
        <button
            type="button"
            class="secondary"
            @click="emit('openBuildHistory')"
        >
            查看全部构建任务记录
        </button>
    </section>
    <BuildDependencyArchivesPanel ref="dependencies" />
    <section class="card">
        <h2>草稿保留预览</h2>
        <form class="retention-form" @submit.prevent="previewRetention">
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
        <p class="settings-note">
            仅列出超期且未被引用的草稿，最多显示 100 条。
        </p>
        <p v-if="archived" role="status">{{ archived }}</p>
        <p v-if="previewing" role="status">正在查询草稿…</p>
        <p v-else-if="previewError" class="error" role="alert">
            {{ previewError }}
        </p>
        <template v-if="candidates">
            <p v-if="!candidates.length">
                没有超过 {{ previewDays }} 天的未引用草稿。
            </p>
            <ul v-else class="retention-results">
                <li v-for="item in candidates" :key="item.id">
                    <div>
                        <strong
                            >{{ item.display_name }} {{ item.version }}</strong
                        >
                        <span
                            ><PlatformDateTime :value="item.created_at" /> ·
                            {{ formatLimit(item.size_bytes) }}</span
                        >
                    </div>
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

.retention-form {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
}

.retention-form label {
    display: grid;
    gap: 6px;
    width: 8rem;
    font-size: 13px;
}

.retention-results {
    padding: 0;
    list-style: none;
}

.retention-results li {
    display: flex;
    flex-wrap: wrap;
    justify-content: space-between;
    align-items: center;
    gap: 12px;
    padding: 12px 0;
    border-top: 1px solid var(--admin-border);
}

.retention-results span {
    display: block;
    margin-top: 4px;
    color: #4d646a;
    font-size: 13px;
}

@media (max-width: 540px) {
    .setting-row {
        grid-template-columns: minmax(0, 1fr);
        gap: 5px;
    }
}
</style>
