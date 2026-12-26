<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    getRetentionPolicy,
    previewRetention,
    runRetention,
    saveRetentionPolicy,
    type RetentionPolicy,
    type RetentionPreview,
    type RetentionStatus,
} from "../api/repositoryRetention";
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatFileSize } from "../utils/packageFile";
import { formatDateTime } from "../utils/dateTime";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{ packageId: string; displayName: string }>();
const emit = defineEmits<{ close: []; changed: [] }>();
const status = ref<RetentionStatus>();
const draft = ref<RetentionPolicy>();
const reviewed = ref<{ policy: RetentionPolicy; result: RetentionPreview }>();
type Action = "load" | "preview" | "save" | "run";
const busy = ref<Action | "">("");
const error = ref("");
const saved = ref("");

function sameRules(a: RetentionPolicy, b: RetentionPolicy) {
    return (
        a.keepHistory === b.keepHistory &&
        a.minimumAgeDays === b.minimumAgeDays &&
        a.dailyTime === b.dailyTime
    );
}

// 开关不影响预览范围，允许先核对再勾选启用。
const preview = computed(() =>
    draft.value &&
    reviewed.value &&
    sameRules(draft.value, reviewed.value.policy)
        ? reviewed.value.result
        : undefined,
);
const changed = computed(
    () =>
        draft.value &&
        status.value &&
        (draft.value.enabled !== status.value.enabled ||
            !sameRules(draft.value, status.value)),
);
const invalid = computed(() => {
    const policy = draft.value;
    if (!policy) return "";
    if (
        !Number.isInteger(policy.keepHistory) ||
        policy.keepHistory < 0 ||
        policy.keepHistory > 100
    )
        return "历史版本数请填写 0 到 100 之间的整数。";
    if (
        !Number.isInteger(policy.minimumAgeDays) ||
        policy.minimumAgeDays < 0 ||
        policy.minimumAgeDays > 3650
    )
        return "保护天数请填写 0 到 3650 之间的整数。";
    if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(policy.dailyTime))
        return "请选择每天的执行时间。";
    return "";
});
const canSave = computed(
    () =>
        !busy.value &&
        !invalid.value &&
        changed.value &&
        (!draft.value?.enabled || !!preview.value),
);
const canRun = computed(() => {
    const result = preview.value;
    return (
        !busy.value &&
        !invalid.value &&
        !changed.value &&
        status.value?.enabled &&
        result &&
        result.count > 0 &&
        result.count <= 100 &&
        result.items.length === result.count
    );
});
const saveLabel = computed(() => {
    if (draft.value?.enabled && !status.value?.enabled) return "保存并启用";
    if (!draft.value?.enabled && status.value?.enabled) return "保存并停用";
    return "保存策略";
});

function apply(value: RetentionStatus | null) {
    if (!value) throw new Error("未收到清理策略，请重试。");
    if (value.packageId !== props.packageId)
        throw new Error("清理策略与当前套件不符，请重新读取。");
    status.value = value;
    const { enabled, keepHistory, minimumAgeDays, dailyTime } = value;
    draft.value = { enabled, keepHistory, minimumAgeDays, dailyTime };
    reviewed.value = undefined;
    return value;
}

async function perform(action: Action, task: () => Promise<void>) {
    if (busy.value) return;
    error.value = "";
    saved.value = "";
    busy.value = action;
    try {
        await task();
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "清理策略操作失败，请重试。";
    } finally {
        busy.value = "";
    }
}

function load() {
    return perform("load", async () => {
        apply(await getRetentionPolicy(props.packageId));
    });
}

function review() {
    if (!draft.value || invalid.value) return;
    const policy = { ...draft.value };
    return perform("preview", async () => {
        reviewed.value = undefined;
        const result = await previewRetention(props.packageId, policy);
        if (!result) throw new Error("未收到清理预览，请重试。");
        if (
            result.packageId !== props.packageId ||
            result.items.some((item) => item.packageId !== props.packageId)
        )
            throw new Error("预览与当前套件不符，请重新预览。");
        const ids = result.items.map((item) => item.id);
        if (
            ids.some((id) => !id?.trim()) ||
            new Set(ids).size !== ids.length ||
            (result.count <= 100 && result.count !== ids.length)
        )
            throw new Error("清理预览明细不完整，请重新预览。");
        reviewed.value = { policy, result };
    });
}

function runNow() {
    const result = preview.value;
    if (!canRun.value || !draft.value || !result) return;
    const packageId = props.packageId;
    const policy = { ...draft.value };
    const artifactIds = result.items.map((item) => item.id);
    return perform("run", async () => {
        const confirmed = await confirmAdmin({
            title: "确认立即清理",
            message: `将按已保存的策略立即清理「${props.displayName}」（套件 ID ${packageId}）预览中的 ${result.count} 个安装包，合计 ${formatFileSize(result.sizeBytes)}。删除后无法恢复。每日 ${policy.dailyTime} 的清理计划保持不变。`,
            confirmLabel: "立即清理",
        });
        if (!confirmed || changed.value || preview.value !== result) return;
        reviewed.value = undefined;
        const { lastDeleted, lastFailed } = apply(
            await runRetention(packageId, policy, artifactIds),
        );
        emit("changed");
        saved.value = `本次清理 ${lastDeleted} 个，失败 ${lastFailed} 个。定时清理计划不变。`;
    });
}

function save() {
    if (!canSave.value || !draft.value) return;
    const policy = { ...draft.value };
    const result = preview.value;
    return perform("save", async () => {
        if (policy.enabled) {
            if (!result) return;
            const keep = policy.keepHistory
                ? `保留最新版和 ${policy.keepHistory} 个历史版本`
                : "只保留最新版";
            const protection = policy.minimumAgeDays
                ? `最近 ${policy.minimumAgeDays} 天发布的版本仍受保护`
                : "不设发布保护期";
            const confirmed = await confirmAdmin({
                title: "确认每日自动清理",
                message: `每天北京时间 ${policy.dailyTime} 仅检查「${props.displayName}」（套件 ID ${props.packageId}），每组${keep}。${protection}。当前预计清理 ${result.count} 个安装包，SPK 文件合计 ${formatFileSize(result.sizeBytes)}。执行时会重新核对，删除的文件无法恢复。`,
                confirmLabel: saveLabel.value,
            });
            if (!confirmed) return;
        }
        apply(await saveRetentionPolicy(props.packageId, policy));
        saved.value = policy.enabled
            ? `已保存。每天北京时间 ${policy.dailyTime} 自动检查，当前不会立即删除文件。`
            : "已保存，自动清理已关闭。";
    });
}

onMounted(load);
</script>

<template>
    <AdminFormDialog
        :model-value="true"
        title="已发布版本清理策略"
        :busy="busy === 'save' || busy === 'run'"
        @update:model-value="emit('close')"
    >
        <section
            class="retention"
            aria-labelledby="retention-heading"
            :aria-busy="!!busy"
        >
            <div class="retention-head">
                <h3 id="retention-heading">
                    {{ displayName }}
                    <small>套件 ID {{ packageId }}</small>
                </h3>
                <span
                    v-if="status"
                    class="package-status"
                    :data-state="status.enabled ? 'PUBLISHED' : undefined"
                >
                    {{
                        status.enabled
                            ? "已启用 · 每日 " + status.dailyTime
                            : "已关闭"
                    }}
                </span>
                <span v-if="status?.lastRunAt" class="last-run">
                    上次执行 {{ formatDateTime(status.lastRunAt) }}，清理
                    {{ status.lastDeleted }} 个，<strong
                        :class="{ failed: status.lastFailed }"
                        >失败 {{ status.lastFailed }} 个</strong
                    >
                </span>
                <span v-else-if="status" class="last-run">尚未执行</span>
            </div>
            <p v-if="busy === 'load'" role="status">正在读取清理策略…</p>
            <form v-if="draft" @submit.prevent="save">
                <p>
                    仅适用于此套件的已发布版本。按架构、DSM
                    版本范围、机型及正式版或测试版分组，每组保留最新版和指定数量的历史版本。
                    每天到点检查，发布新版本后不会立即清理。
                    已下架的文件仍占用空间，可在「查看版本」中单独删除。
                </p>
                <fieldset :disabled="!!busy">
                    <label class="switch">
                        <input type="checkbox" v-model="draft.enabled" />
                        启用每日清理
                    </label>
                    <label>
                        另留历史版本（个）
                        <input
                            v-model.number="draft.keepHistory"
                            type="number"
                            min="0"
                            max="100"
                            step="1"
                            required
                        />
                        <small v-if="!invalid"
                            >含最新版，每组至少保留
                            {{ draft.keepHistory + 1 }} 个版本</small
                        >
                    </label>
                    <label>
                        发布保护期（天）
                        <input
                            v-model.number="draft.minimumAgeDays"
                            type="number"
                            min="0"
                            max="3650"
                            step="1"
                            required
                        />
                        <small>从最近一次发布算起，填 0 取消保护期</small>
                    </label>
                    <label>
                        每日执行时间（北京时间）
                        <input v-model="draft.dailyTime" type="time" required />
                    </label>
                </fieldset>
                <p>
                    跳过验收源、构建、流水线和固定资源正在使用的版本，以及共享文件、暂停自动发布的套件和无法比较的版本。
                </p>
                <p class="warning">
                    SPK
                    和索引删除后无法恢复，也无法重新上传同版本、同架构的包。发布和下载记录保留，可筛选「文件已清理」查看。
                </p>
                <div class="actions">
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!!busy || !!invalid"
                        @click="review"
                    >
                        {{ busy === "preview" ? "正在预览…" : "预览清理范围" }}
                    </button>
                    <button type="submit" :disabled="!canSave">
                        {{ busy === "save" ? "请稍候…" : saveLabel }}
                    </button>
                    <span v-if="invalid" class="failed" role="alert">{{
                        invalid
                    }}</span>
                    <span v-else-if="draft.enabled && changed && !preview"
                        >请先预览，确认后再保存。</span
                    >
                    <span v-else-if="busy === 'run'" role="status"
                        >正在清理…</span
                    >
                    <span v-else-if="saved && !changed" role="status">{{
                        saved
                    }}</span>
                    <span v-else-if="draft.enabled && !changed && !preview"
                        >预览后可立即清理。</span
                    >
                </div>
            </form>
            <p v-if="error" role="alert" class="error">
                {{ error }}
                <button
                    v-if="!status || !changed"
                    type="button"
                    class="secondary"
                    @click="load"
                >
                    重新读取
                </button>
            </p>
            <div v-if="preview" class="preview">
                <p role="status">
                    <strong
                        >预计清理 {{ preview.count }} 个安装包，SPK 文件合计
                        {{ formatFileSize(preview.sizeBytes) }}</strong
                    >
                    <span v-if="preview.count > preview.items.length"
                        >（仅列出前 {{ preview.items.length }} 个）</span
                    >
                    <span
                        >预览不会删除文件，执行时会重新核对。实际释放空间取决于文件系统和快照。</span
                    >
                </p>
                <div
                    v-if="preview.items.length"
                    class="config-table schedule-table"
                >
                    <table aria-label="预计清理的已发布安装包">
                        <thead>
                            <tr>
                                <th scope="col">版本</th>
                                <th scope="col">架构</th>
                                <th scope="col">最近发布</th>
                                <th scope="col">文件大小</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="item in preview.items" :key="item.id">
                                <th scope="row">{{ item.version }}</th>
                                <td data-label="架构">{{ item.arch }}</td>
                                <td data-label="最近发布">
                                    {{ formatDateTime(item.publishedAt) }}
                                </td>
                                <td data-label="文件大小">
                                    {{ formatFileSize(item.sizeBytes) }}
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
                <div
                    v-if="status?.enabled && !changed && preview.count"
                    class="actions"
                >
                    <p v-if="preview.count > 100">
                        一次最多确认 100 个安装包。请等待每日清理。
                    </p>
                    <button
                        v-else
                        type="button"
                        class="secondary danger-action"
                        :disabled="!canRun"
                        @click="runNow"
                    >
                        立即清理 {{ preview.count }} 个安装包
                    </button>
                </div>
            </div>
        </section>
    </AdminFormDialog>
</template>

<style scoped>
.retention {
    font-size: 13px;
    overflow-wrap: anywhere;
}
.retention-head,
.actions {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
}
h3 {
    margin: 0;
    font-size: 16px;
}
.last-run,
small,
.actions span,
p:not(.warning, .error) {
    color: #4d666e;
}
.last-run {
    margin-left: auto;
}
fieldset {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 12rem), 1fr));
    gap: 14px;
    min-width: 0;
    padding: 0;
    border: 0;
    margin: 18px 0 14px;
}
label {
    display: grid;
    align-content: start;
    gap: 6px;
    min-width: 0;
    font-weight: 600;
}
.switch {
    grid-column: 1 / -1;
    display: flex;
    align-items: center;
    align-self: center;
}
small {
    display: block;
    font-size: 12px;
    font-weight: 400;
}
.warning {
    color: #83461c;
}
.retention .failed {
    color: #a42b20;
}
.preview {
    margin-top: 16px;
    border-top: 1px solid var(--admin-border);
}
.preview strong {
    margin-right: 8px;
    color: var(--admin-ink);
}
.preview .actions {
    margin-top: 12px;
    justify-content: flex-end;
}
.config-table {
    max-height: 22rem;
    overflow: auto;
}
table {
    margin: 0;
    background: white;
}
@container (min-width: 48.01rem) {
    th,
    td {
        padding: 10px;
    }
    thead th {
        position: sticky;
        top: 0;
    }
}
</style>
