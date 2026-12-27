<script setup lang="ts">
import PlatformDateTime from "./PlatformDateTime.vue";
import { ref } from "vue";
import { request } from "../api/request";
import { formatLimit } from "../utils/formatLimit";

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
</script>

<template>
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
</style>
