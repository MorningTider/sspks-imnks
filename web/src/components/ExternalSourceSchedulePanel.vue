<script setup lang="ts">
import { onMounted, ref } from "vue";
import {
    listExternalSourceConfigurations,
    type ExternalSourceConfiguration,
    externalSourceSync,
    listExternalDraftRules,
    saveExternalDraftRule,
    deleteExternalDraftRule,
    type ExternalDraftRule,
    type ExternalSourceSync,
} from "../api/externalSources";
import AdminFormDialog from "./AdminFormDialog.vue";

const emit = defineEmits<{ openSources: [] }>();

function openSources() {
    emit("openSources");
}

const selectedConfiguration = ref("");
const sourceSchedules = ref<Record<string, ExternalSourceSync | null>>({});
const dateFormat = new Intl.DateTimeFormat("zh-CN", {
    dateStyle: "medium",
    timeStyle: "short",
});

function sourceStatus(id: string) {
    const schedule = sourceSchedules.value[id];
    if (!schedule) return "读取失败";
    return schedule.intervalMinutes ? "已启用" : "已停用";
}

function nextSync(id: string) {
    const schedule = sourceSchedules.value[id];
    return schedule?.nextCheck && schedule.intervalMinutes
        ? dateFormat.format(new Date(schedule.nextCheck))
        : "—";
}
const configurations = ref<ExternalSourceConfiguration[]>([]);
const configurationError = ref("");
const busy = ref(false);
const loading = ref(true);
const editorOpen = ref(false);
const editorTitle = ref("");

const syncState = ref<ExternalSourceSync>();
const syncInterval = ref<number | "">(0);
const syncError = ref("");
const syncNotice = ref("");
const syncLabels = {
    FIRST: "首次发现",
    UNCHANGED: "目录无变化",
    CHANGED: "目录已变化",
    FAILED: "发现失败",
};
const syncErrors: Record<string, string> = {
    "0060005": "远程目录不可用",
    "0060011": "凭证密钥不可用",
    "0060012": "套件源拒绝访问，请检查凭证",
    "0060017": "套件源已限流",
};

async function loadSync(interval?: number) {
    const id = selectedConfiguration.value;
    syncError.value = "";
    syncNotice.value = "";
    if (!id) return;
    try {
        syncState.value = (await externalSourceSync(id, interval)) ?? undefined;
        syncInterval.value = syncState.value?.intervalMinutes ?? 0;
        sourceSchedules.value[id] = syncState.value ?? null;
        if (interval !== undefined) syncNotice.value = "发现计划已保存。";
    } catch (failure) {
        syncError.value =
            failure instanceof Error
                ? failure.message
                : "无法读取或保存发现计划。";
    }
}

async function saveSync() {
    if (busy.value || syncInterval.value === "") return;
    busy.value = true;
    try {
        await loadSync(syncInterval.value);
    } finally {
        busy.value = false;
    }
}

async function refreshSync() {
    if (busy.value) return;
    busy.value = true;
    try {
        await Promise.all([loadSync(), loadRules()]);
    } finally {
        busy.value = false;
    }
}

const draftRules = ref<ExternalDraftRule[]>([]);
const rulePackage = ref("");
const ruleArch = ref("");
const ruleToken = ref(false);
const ruleAutoPublish = ref(false);
const ruleFirmware = ref("");
const ruleConsent = ref(false);
const ruleMessage = ref("");
const ruleError = ref("");

async function loadRules() {
    const id = selectedConfiguration.value;
    if (!id) return;
    try {
        draftRules.value = (await listExternalDraftRules(id)) ?? [];
    } catch (failure) {
        ruleError.value =
            failure instanceof Error ? failure.message : "无法读取规则。";
    }
}

async function saveDraftRule() {
    if (!ruleConsent.value || busy.value) return;
    await changeDraftRules(async (id) => {
        await saveExternalDraftRule(id, {
            packageId: rulePackage.value,
            arch: ruleArch.value,
            useDownloadToken: ruleToken.value,
            publishFirmware:
                ruleAutoPublish.value && ruleArch.value === "geminilake"
                    ? ruleFirmware.value
                    : null,
        });
        rulePackage.value = "";
        ruleArch.value = "";
        ruleToken.value = false;
        ruleAutoPublish.value = false;
        ruleFirmware.value = "";
        ruleConsent.value = false;
        ruleMessage.value = "下载待审规则已保存。";
    });
}

async function removeDraftRule(rule: ExternalDraftRule) {
    await changeDraftRules(async (id) => {
        await deleteExternalDraftRule(id, rule.id);
        ruleMessage.value = "规则已移除。";
    });
}

async function changeDraftRules(operation: (id: string) => Promise<void>) {
    const id = selectedConfiguration.value;
    if (!id || busy.value) return;
    busy.value = true;
    ruleError.value = "";
    ruleMessage.value = "";
    try {
        await operation(id);
        await loadRules();
    } catch (failure) {
        ruleError.value =
            failure instanceof Error ? failure.message : "无法保存规则。";
    } finally {
        busy.value = false;
    }
}

async function selectSource(source: ExternalSourceConfiguration) {
    selectedConfiguration.value = source.id;
    editorTitle.value = source.name + " · 调度配置";
    editorOpen.value = true;
    syncState.value = undefined;
    draftRules.value = [];
    rulePackage.value = "";
    ruleArch.value = "";
    ruleToken.value = false;
    ruleAutoPublish.value = false;
    ruleFirmware.value = "";
    ruleConsent.value = false;
    ruleMessage.value = "";
    ruleError.value = "";
    syncInterval.value = 0;
    syncNotice.value = "";
    syncError.value = "";
    if (selectedConfiguration.value) await refreshSync();
}

onMounted(async () => {
    try {
        configurations.value = (await listExternalSourceConfigurations()) ?? [];
        await Promise.all(
            configurations.value.map(async (source) => {
                try {
                    sourceSchedules.value[source.id] =
                        (await externalSourceSync(source.id)) ?? null;
                } catch {
                    sourceSchedules.value[source.id] = null;
                }
            }),
        );
    } catch (failure) {
        configurationError.value =
            failure instanceof Error
                ? failure.message
                : "无法读取已保存的套件源";
    } finally {
        loading.value = false;
    }
});
</script>

<template>
    <section class="card">
        <div class="section-head config-list-header">
            <h2>第三方套件源调度</h2>
            <button type="button" class="secondary" @click="openSources">
                管理套件源
            </button>
        </div>
        <p v-if="loading" role="status">正在读取套件源…</p>
        <p v-else-if="configurationError" class="error" role="alert">
            {{ configurationError }}
        </p>
        <p v-else-if="!configurations.length" class="empty">
            暂无可配置调度的第三方套件源。
        </p>
        <div v-if="configurations.length" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">套件源</th>
                        <th scope="col">DSM 版本</th>
                        <th scope="col">状态</th>
                        <th scope="col">发现周期</th>
                        <th scope="col">下次发现</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="source in configurations" :key="source.id">
                        <th scope="row">{{ source.name }}</th>
                        <td>{{ source.firmware }}</td>
                        <td>{{ sourceStatus(source.id) }}</td>
                        <td>
                            {{
                                sourceSchedules[source.id]?.intervalMinutes
                                    ? "每 " +
                                      sourceSchedules[source.id]
                                          ?.intervalMinutes +
                                      " 分钟"
                                    : "—"
                            }}
                        </td>
                        <td>{{ nextSync(source.id) }}</td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="selectSource(source)"
                            >
                                编辑调度
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
    <AdminFormDialog
        v-model="editorOpen"
        :title="editorTitle"
        :busy="busy"
        wide
    >
        <details class="card" open>
            <summary>定时发现</summary>
            <form class="sync-plan" @submit.prevent="saveSync">
                <label class="catalog-picker">
                    发现间隔（分钟）
                    <input
                        v-model.number="syncInterval"
                        type="number"
                        min="0"
                        max="10080"
                        required
                        :disabled="busy"
                    />
                </label>
                <p>
                    填 0 停用，启用时至少 5
                    分钟。已确认的下载待审规则也按此间隔执行。
                </p>
                <div class="row-actions">
                    <button type="submit" :disabled="busy || !syncState">
                        保存发现计划
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy"
                        @click="refreshSync"
                    >
                        刷新状态
                    </button>
                </div>
            </form>
            <p v-if="syncNotice" role="status">{{ syncNotice }}</p>
            <p v-if="syncError" role="alert" class="error">{{ syncError }}</p>
            <p v-if="syncState?.outcome">
                {{ syncLabels[syncState.outcome] }} · 上次成功目录
                {{ syncState.variantCount }} 个变体
                <template v-if="syncState.errorCode">
                    ·
                    {{
                        syncErrors[syncState.errorCode] ?? syncState.errorCode
                    }}</template
                >
                <template v-else-if="syncState.removedCount">
                    · 减少 {{ syncState.removedCount }} 个变体</template
                >
            </p>
            <p v-if="syncState?.checkedAt">
                上次检查 {{ new Date(syncState.checkedAt).toLocaleString() }}
            </p>
        </details>
        <details class="card">
            <summary>自动下载待审</summary>
            <form class="sync-plan" @submit.prevent="saveDraftRule">
                <label class="catalog-picker"
                    >套件标识
                    <input
                        v-model.trim="rulePackage"
                        required
                        maxlength="128"
                        :disabled="busy"
                    />
                </label>
                <label class="catalog-picker"
                    >矩阵目标架构
                    <input
                        v-model.trim="ruleArch"
                        required
                        maxlength="32"
                        placeholder="geminilake"
                        :disabled="busy"
                    />
                </label>
                <label class="download-credential">
                    <input
                        v-model="ruleToken"
                        type="checkbox"
                        :disabled="busy"
                    />
                    同源文件下载使用套件源令牌
                </label>
                <label class="download-credential">
                    <input
                        v-model="ruleConsent"
                        type="checkbox"
                        required
                        :disabled="busy"
                    />
                    我确认有权再分发该套件的后续版本
                </label>
                <label class="download-credential">
                    <input
                        v-model="ruleAutoPublish"
                        type="checkbox"
                        :disabled="busy || ruleArch !== 'geminilake'"
                    />
                    DS920+ 验证通过后自动发布
                </label>
                <label
                    v-if="ruleAutoPublish && ruleArch === 'geminilake'"
                    class="catalog-picker"
                >
                    必须通过验证的 DSM 构建号
                    <input
                        v-model.trim="ruleFirmware"
                        required
                        placeholder="7.4-90080"
                        pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                        :disabled="busy"
                    />
                </label>
                <button type="submit" :disabled="busy || !ruleConsent">
                    保存同步规则
                </button>
            </form>
            <p v-if="ruleMessage" role="status">{{ ruleMessage }}</p>
            <p v-if="ruleError" class="error" role="alert">{{ ruleError }}</p>
            <ul v-if="draftRules.length">
                <li
                    v-for="rule in draftRules"
                    :key="rule.id"
                    class="row-actions"
                >
                    <span
                        >{{ rule.packageId }} · {{ rule.arch }} ·
                        {{
                            rule.active
                                ? (rule.lastVersion ?? "等待首次导入")
                                : "源地址已变更，请重新确认"
                        }}
                        <template v-if="rule.active && rule.publishFirmware">
                            · DSM {{ rule.publishFirmware }} 验证通过后自动发布
                        </template>
                    </span>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy"
                        @click="removeDraftRule(rule)"
                    >
                        移除规则
                    </button>
                </li>
            </ul>
        </details>
    </AdminFormDialog>
</template>

<style scoped>
.sync-plan {
    margin-top: 12px;
}
.catalog-picker {
    display: grid;
    gap: 6px;
    margin-bottom: 12px;
    max-width: 20rem;
}
.download-credential {
    display: block;
    margin-block: 8px;
}
</style>
