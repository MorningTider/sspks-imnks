<script setup lang="ts">
import PublicationDevicePicker from "./PublicationDevicePicker.vue";
import type { PublicationTarget } from "../api/deviceAcceptance";
import PlatformDateTime from "./PlatformDateTime.vue";
import { onMounted, ref } from "vue";
import {
    type ExternalSourceConfiguration,
    externalSourceSync,
    listExternalDraftRules,
    saveExternalDraftRule,
    deleteExternalDraftRule,
    type ExternalDraftRule,
    type ExternalSourceSync,
} from "../api/externalSources";
import AdminFormDialog from "./AdminFormDialog.vue";
import AdminPagination from "./AdminPagination.vue";
import { requestPage, useAdminPage } from "../utils/adminPage";

const emit = defineEmits<{ openSources: [] }>();

function openSources() {
    emit("openSources");
}

const selectedConfiguration = ref("");
type SourceSchedule = ExternalSourceConfiguration & {
    status: string;
    intervalMinutes: number;
    nextAt?: number | null;
};
const keyword = ref("");
const status = ref("");
const {
    data: sourcePage,
    page,
    pageCount,
    pageSize,
    total,
    busy: loading,
    error: configurationError,
    load,
    search: searchSources,
} = useAdminPage(
    (page, filters) =>
        requestPage<SourceSchedule>(
            "/api/admin/sources/configurations/page",
            page,
            filters,
        ),
    () => ({ keyword: keyword.value, status: status.value }),
);
const busy = ref(false);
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
        if (interval !== undefined) {
            syncNotice.value = "发现计划已保存。";
            await load();
        }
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
const ruleTarget = ref<PublicationTarget | null>(null);

function selectRuleTarget(target: PublicationTarget | null) {
    ruleTarget.value = target;
    ruleConsent.value = false;
}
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
    const target = ruleAutoPublish.value ? ruleTarget.value : null;
    if (!ruleConsent.value || busy.value || (ruleAutoPublish.value && !target))
        return;
    await changeDraftRules(async (id) => {
        await saveExternalDraftRule(id, {
            packageId: rulePackage.value,
            arch: target?.architecture ?? ruleArch.value,
            useDownloadToken: ruleToken.value,
            publishFirmware: target?.firmware ?? null,
            publishTarget: target,
        });
        rulePackage.value = "";
        ruleArch.value = "";
        ruleToken.value = false;
        ruleAutoPublish.value = false;
        ruleTarget.value = null;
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
    ruleTarget.value = null;
    ruleConsent.value = false;
    ruleMessage.value = "";
    ruleError.value = "";
    syncInterval.value = 0;
    syncNotice.value = "";
    syncError.value = "";
    if (selectedConfiguration.value) await refreshSync();
}

onMounted(() => load(1));
</script>

<template>
    <section class="card">
        <div class="section-head config-list-header">
            <h2>第三方套件源调度</h2>
            <button type="button" class="secondary" @click="openSources">
                管理套件源
            </button>
        </div>
        <form class="admin-list-filters" @submit.prevent="searchSources">
            <label class="list-keyword">
                搜索套件源
                <input
                    v-model="keyword"
                    type="search"
                    placeholder="套件源名称、地址或 DSM 版本"
                />
            </label>
            <label>
                调度状态
                <select v-model="status">
                    <option value="">全部状态</option>
                    <option>已启用</option>
                    <option>已停用</option>
                </select>
            </label>
            <button type="submit" :disabled="loading">查询</button>
        </form>
        <p v-if="loading" role="status">正在读取套件源…</p>
        <p v-else-if="configurationError" class="error" role="alert">
            {{ configurationError }}
        </p>
        <p v-else-if="!total" class="empty">没有符合条件的套件源调度。</p>
        <div v-if="total" class="config-table">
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
                    <tr v-for="source in sourcePage?.items" :key="source.id">
                        <th scope="row">{{ source.name }}</th>
                        <td>{{ source.firmware }}</td>
                        <td>{{ source.status }}</td>
                        <td>
                            {{
                                source.intervalMinutes
                                    ? "每 " + source.intervalMinutes + " 分钟"
                                    : "—"
                            }}
                        </td>
                        <td>
                            <PlatformDateTime :value="source.nextAt" />
                        </td>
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
        <AdminPagination
            label="套件源调度分页"
            :page="page"
            :page-count="pageCount"
            :page-size="pageSize"
            :total="total"
            :busy="loading || busy"
            @update:page="load"
        />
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
                上次检查 <PlatformDateTime :value="syncState.checkedAt" />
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
                <label v-if="!ruleAutoPublish" class="catalog-picker"
                    >矩阵目标架构
                    <input
                        v-model.trim="ruleArch"
                        required
                        maxlength="40"
                        placeholder="填写目标矩阵中的架构"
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
                        :disabled="busy"
                        @change="selectRuleTarget(null)"
                    />
                    通过指定设备实机验证后自动发布
                </label>
                <PublicationDevicePicker
                    v-if="ruleAutoPublish"
                    :key="selectedConfiguration"
                    :source-id="selectedConfiguration"
                    :model-value="ruleTarget"
                    :disabled="busy"
                    @update:model-value="selectRuleTarget"
                />
                <button
                    type="submit"
                    :disabled="
                        busy || !ruleConsent || (ruleAutoPublish && !ruleTarget)
                    "
                >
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
                            ·
                            {{
                                rule.publishTarget
                                    ? rule.publishTarget.model +
                                      " · " +
                                      rule.publishTarget.deviceId
                                    : "旧版未绑定规则"
                            }}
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
