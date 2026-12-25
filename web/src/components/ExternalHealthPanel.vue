<script setup lang="ts">
import { computed, ref } from "vue";
import type { ExternalSourceConfiguration } from "../api/externalSources";
import {
    checkFeedHealth,
    getFeedHealth,
    saveFeedHealth,
    type FeedHealth,
} from "../api/feedHealth";
import { modelArchitecture } from "../utils/dsmTarget";
import {
    downloadStatus,
    planSummary,
    validBudget,
    validInterval,
} from "../utils/feedHealth";
import AdminFormDialog from "./AdminFormDialog.vue";

const source = ref<ExternalSourceConfiguration>();
const health = ref<FeedHealth>();
const report = computed(() => health.value?.report);
const open = ref(false);
const busy = ref(false);
const error = ref("");
const notice = ref("");
const model = ref("");
const interval = ref<number | "">(0);
const full = ref(false);
const budget = ref<number | "">(1024);
const partial = computed(
    () => !!report.value?.download && report.value.download.stop !== "COMPLETE",
);
const changed = computed(
    () =>
        model.value !== health.value?.model ||
        interval.value !== health.value?.intervalMinutes ||
        (full.value ? budget.value : 0) !== health.value?.budgetMiB,
);
const valid = computed(
    () =>
        !!modelArchitecture(model.value) &&
        validInterval(interval.value) &&
        (!full.value || validBudget(budget.value)),
);
const directories = {
    LIVE: "实时目录",
    FALLBACK: "已回退到备用目录",
    FAILED: "目录不可用",
};
const samples: Record<string, string> = {
    VERIFIED: "大小和 MD5 一致",
    HEAD_SIZE: "响应头大小一致，未验 MD5",
    HEAD_ONLY: "仅确认响应，未返回大小",
    BLOCKED: "访问受限，请核对下载主机白名单",
    TIMEOUT: "请求超时",
    OVERSIZE: "超过单次预算，未下载",
    NEEDS_MARGIN: "服务器未声明长度，请增加校验预算",
    UNAVAILABLE: "链接不可用或响应异常",
    SIZE: "大小不符",
    DIGEST: "MD5 不符",
    LIMITED: "上游限流",
    SKIPPED: "未抽验链接",
};

function time(timestamp: number | null) {
    return timestamp == null ? "暂无" : new Date(timestamp).toLocaleString();
}

async function run(
    operation: () => Promise<FeedHealth | null>,
    message: string,
) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        const result = await operation();
        if (!result) throw new Error("未收到巡检状态，请刷新");
        health.value = result;
        model.value = result.model;
        interval.value = result.intervalMinutes;
        full.value = result.budgetMiB > 0;
        budget.value = result.budgetMiB || 1024;
        notice.value = message;
    } catch (cause) {
        error.value = cause instanceof Error ? cause.message : "巡检请求失败";
    } finally {
        busy.value = false;
    }
}

function refresh() {
    const target = source.value;
    if (target) return run(() => getFeedHealth(target.id), "");
}

function configure(target: ExternalSourceConfiguration) {
    if (busy.value) return;
    source.value = target;
    health.value = undefined;
    open.value = true;
    return refresh();
}

function save() {
    const target = source.value;
    const settings = health.value;
    const minutes = interval.value;
    if (
        !settings ||
        !target ||
        !valid.value ||
        !changed.value ||
        minutes === ""
    )
        return;
    return run(
        () =>
            saveFeedHealth(
                target.id,
                settings.revision,
                model.value,
                minutes,
                full.value ? Number(budget.value) : 0,
            ),
        minutes === 0 ? "已保存，仅手动复测" : "已保存定时巡检计划",
    );
}

function check() {
    const target = source.value;
    const settings = health.value;
    if (!target || !settings || changed.value || settings.running) return;
    return run(
        () => checkFeedHealth(target.id, settings.revision),
        "本次复测已完成",
    );
}

defineExpose({ configure });
</script>

<template>
    <AdminFormDialog
        v-model="open"
        :title="'健康巡检 · ' + (source?.name ?? '')"
        :busy="busy"
    >
        <section v-if="health" class="feed-health">
            <form @submit.prevent="save">
                <div class="fields">
                    <label
                        >完整机型标识
                        <input
                            v-model.trim="model"
                            required
                            maxlength="114"
                            :disabled="busy || health.running"
                        />
                    </label>
                    <label
                        >巡检间隔（分钟）
                        <input
                            v-model.number="interval"
                            type="number"
                            required
                            min="0"
                            max="10080"
                            step="1"
                            :disabled="busy || health.running"
                        />
                    </label>
                    <button
                        type="submit"
                        class="secondary"
                        :disabled="busy || health.running || !changed || !valid"
                    >
                        保存计划
                    </button>
                </div>
                <p class="hint">
                    按此来源的 DSM {{ source?.firmware }} 检查。填 0
                    仅手动复测，定时间隔为 15 至 10080 分钟。
                </p>
                <div class="mode-fields">
                    <label>
                        链接检查方式
                        <select
                            v-model="full"
                            :disabled="busy || health.running"
                        >
                            <option :value="false">每次抽查一个候选包</option>
                            <option :value="true">完整下载并逐项校验</option>
                        </select>
                    </label>
                    <label v-if="full">
                        单次下载预算（MiB）
                        <input
                            v-model.number="budget"
                            type="number"
                            required
                            min="1"
                            max="16384"
                            step="1"
                            :disabled="busy || health.running"
                        />
                    </label>
                </div>
                <p v-if="full" class="warning">
                    手动和定时巡检均按此设置下载候选包，仅流式核对大小和
                    MD5，不保存文件。每次最多处理 128 项，时间预算 60
                    秒。超过单次预算的包会列为异常。
                </p>
                <p v-if="changed && !valid" role="alert" class="error">
                    请检查机型、间隔和下载预算。完整下载预算为 1 至 16384 MiB
                    的整数。
                </p>
                <p
                    v-else-if="model !== health.model"
                    role="alert"
                    class="warning"
                >
                    更换机型并保存后将清空原报告。
                </p>
            </form>
            <section class="report">
                <div class="section-head">
                    <h3>最近巡检</h3>
                    <strong
                        v-if="report"
                        :class="report.alert || partial ? 'warning' : 'healthy'"
                        >{{
                            report.alert
                                ? "发现异常"
                                : partial
                                  ? "本轮未完成"
                                  : "本轮正常"
                        }}</strong
                    >
                </div>
                <p class="hint" role="status">
                    {{ health.model }} · {{ planSummary(health, Date.now()) }}
                </p>
                <p v-if="!report" class="hint">当前机型暂无巡检记录。</p>
                <template v-else>
                    <dl class="details">
                        <div>
                            <dt>巡检完成</dt>
                            <dd>{{ time(report.checkedAt) }}</dd>
                        </div>
                        <div>
                            <dt>最近正常</dt>
                            <dd>{{ time(report.lastSuccessAt) }}</dd>
                        </div>
                        <div>
                            <dt>目录响应</dt>
                            <dd>
                                {{ directories[report.directory] }} ·
                                {{ report.elapsedMs }} ms
                            </dd>
                        </div>
                        <div>
                            <dt>所用目录获取时间</dt>
                            <dd>{{ time(report.fetchedAt) }}</dd>
                        </div>
                        <div>
                            <dt>目录条目 / 有效 / 候选</dt>
                            <dd>
                                {{ report.total }} / {{ report.valid }} /
                                {{ report.candidates }}
                            </dd>
                        </div>
                        <div>
                            <dt>摘要异常 / 地址无效 / 重复 ID / 链接异常</dt>
                            <dd>
                                {{ report.invalidDigests }} /
                                {{ report.invalidLinks }} /
                                {{ report.duplicates }} /
                                {{ report.failureCount }}
                            </dd>
                        </div>
                    </dl>
                    <p
                        v-if="report.directory === 'LIVE' && !report.valid"
                        class="warning"
                    >
                        当前机型未解析到有效条目。
                    </p>
                    <template v-if="report.download">
                        <p>{{ downloadStatus(report) }}</p>
                        <p class="hint">
                            本次处理 {{ report.download.attempted }} 项，通过
                            {{ report.download.verified }} 项，共读取
                            {{ report.download.bytes.toLocaleString() }} 字节。
                        </p>
                    </template>
                    <p v-else>
                        本轮抽验 ·
                        <b v-if="report.sampledId">{{ report.sampledId }} · </b
                        >{{ samples[report.sample] }}
                    </p>
                    <p v-if="report.duplicates" class="warning">
                        重复 ID（最多显示 12 项） ·
                        {{ report.duplicateIds.join("、") }}
                    </p>
                    <template v-if="report.failureCount">
                        <strong class="warning"
                            >尚未恢复的链接（最多显示 12 项）</strong
                        >
                        <ul>
                            <li
                                v-for="issue in report.failures"
                                :key="issue.packageId"
                            >
                                {{ issue.packageId }} {{ issue.version }} ·
                                {{ samples[issue.reason] }}
                            </li>
                        </ul>
                    </template>
                </template>
                <p v-if="!health.budgetMiB" class="hint">
                    每轮轮换抽查一个候选包。超过 1 MiB
                    仅检查响应头。复测优先验证异常链接，异常和恢复会记录在平台事件中。
                </p>
            </section>
        </section>
        <p v-if="busy" role="status">正在处理…</p>
        <p v-else-if="error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="notice" role="status">{{ notice }}</p>
        <div class="row-actions">
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="refresh"
            >
                {{ health && changed ? "放弃修改并刷新" : "刷新报告" }}
            </button>
            <button
                type="button"
                :disabled="busy || !health || changed || health.running"
                @click="check"
            >
                立即复测
            </button>
        </div>
    </AdminFormDialog>
</template>

<style scoped>
.feed-health {
    overflow-wrap: anywhere;
}
.mode-fields,
.fields,
.details {
    display: grid;
    gap: 12px 18px;
    grid-template-columns: repeat(2, minmax(0, 1fr));
}
.fields {
    grid-template-columns: minmax(0, 2fr) minmax(0, 1fr) auto;
    align-items: end;
}
.mode-fields label,
.fields label {
    display: grid;
    gap: 6px;
}
.mode-fields input,
.mode-fields select,
.fields input {
    width: 100%;
    min-width: 0;
}
.hint,
dt {
    color: #526b79;
    font-size: 0.88rem;
    line-height: 1.6;
}
.report {
    padding: 16px 0;
    margin-top: 16px;
    border-top: 1px solid var(--admin-border, #ccd8df);
}
h3,
dd {
    margin: 0;
}
dd {
    font-weight: 600;
}
.warning {
    color: #914610;
}
.healthy {
    color: #006750;
}
@media (max-width: 660px) {
    .mode-fields,
    .fields,
    .details {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
