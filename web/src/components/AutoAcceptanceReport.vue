<script setup lang="ts">
import { computed } from "vue";
import type { AcceptanceReport } from "../types/autoAcceptance";
import {
    aiLabels,
    checkLabel,
    scopeLabels,
    statusLabels,
    summarizeChecks,
} from "../utils/autoAcceptance";
import { formatDateTime } from "../utils/dateTime";

const props = defineProps<{
    entry: AcceptanceReport;
    preview: boolean;
    readOnly?: boolean;
    autoRefresh?: boolean;
    busy: boolean;
    canRun: boolean;
    currentRevision: number;
}>();
const emit = defineEmits<{
    rerun: [id: string];
    adopt: [];
    track: [run: string];
}>();
const report = computed(() => props.entry.report);
const counts = computed(() => summarizeChecks(report.value?.checks ?? []));
function track() {
    if (props.entry.runId) emit("track", props.entry.runId);
}
function rerun() {
    if (props.entry.artifactId) emit("rerun", props.entry.artifactId);
}
function adopt() {
    emit("adopt");
}
</script>

<template>
    <article class="report">
        <div class="head">
            <div class="identity">
                <span class="status" :data-result="entry.status">{{
                    statusLabels[entry.status]
                }}</span>
                <strong v-if="report"
                    >{{ report.packageId }} {{ report.version }}</strong
                >
                <span v-if="report">{{ scopeLabels[report.scope] }}</span>
            </div>
            <div class="row-actions">
                <button
                    v-if="entry.runId"
                    class="secondary"
                    type="button"
                    @click="track"
                >
                    流程跟踪
                </button>
                <button
                    v-if="
                        !preview &&
                        entry.artifactId &&
                        !['PREVIEW', 'RUNNING'].includes(entry.status)
                    "
                    class="secondary"
                    type="button"
                    :disabled="!canRun"
                    @click="rerun"
                >
                    重验此版本
                </button>
            </div>
        </div>
        <div class="metadata">
            <time v-if="entry.createdAt">{{
                formatDateTime(entry.createdAt)
            }}</time>
            <span v-if="!preview"
                >策略修订 {{ entry.revision
                }}{{
                    entry.revision !== currentRevision ? "（历史配置）" : ""
                }}</span
            >
            <span v-if="entry.aiStatus">{{ aiLabels[entry.aiStatus] }}</span>
        </div>
        <p v-if="entry.message" :class="{ error: entry.status === 'FAILED' }">
            {{ entry.message }}
        </p>
        <p v-if="entry.status === 'RUNNING'" role="status">
            验收正在执行，{{
                autoRefresh ? "报告会自动更新。" : "请手动刷新查看进度。"
            }}
        </p>
        <p v-if="entry.runId && entry.status === 'UNCOVERED'" class="caution">
            本次验收仍允许流水线继续。请在流程跟踪中查看发布结果。
        </p>
        <template v-if="report">
            <p v-if="preview" class="caution">
                预览只分析安装包，尚未执行应用验收。正式验收以保存的策略为准。
            </p>
            <p v-else-if="report.scope === 'STATIC'" class="caution">
                仅核对静态内容，未验证应用启动和实际数据读写。
            </p>
            <p v-else-if="report.scope === 'REPLAY'" class="caution">
                使用同一版本初始化并重放，未验证跨版本迁移。
            </p>
            <p v-else-if="report.previousVersion">
                升级路径 · {{ report.previousVersion }} → {{ report.version }}
            </p>
            <div
                v-if="report.capabilities?.length"
                class="capabilities"
                aria-label="识别到的能力"
            >
                <span
                    v-for="capability in report.capabilities"
                    :key="capability"
                    >{{ checkLabel(capability) }}</span
                >
            </div>
            <div v-if="report.diagnostics?.length" class="caution">
                <strong>诊断与处理建议</strong>
                <ul>
                    <li
                        v-for="(diagnostic, index) in report.diagnostics"
                        :key="index"
                    >
                        {{ diagnostic }}
                    </li>
                </ul>
            </div>
            <template v-if="report.checks?.length">
                <h3>
                    {{ preview ? "计划检查项" : "检查结果" }}
                </h3>
                <div v-if="!preview" class="counts">
                    <span
                        v-for="(number, status) in counts"
                        :key="status"
                        class="status"
                        :data-result="status"
                        >{{ statusLabels[status] }} {{ number }}</span
                    >
                </div>
                <ul class="checks">
                    <li v-for="(item, index) in report.checks" :key="index">
                        <span
                            v-if="preview && item.status === 'SKIPPED'"
                            class="status"
                            >待验收</span
                        >
                        <span
                            v-else
                            class="status"
                            :data-result="item.status"
                            >{{ statusLabels[item.status] }}</span
                        >
                        <strong>{{ checkLabel(item.id) }}</strong>
                        <span>{{ item.detail }}</span>
                    </li>
                </ul>
            </template>
            <p v-else-if="!preview">本次没有单项检查记录。</p>
            <details :open="preview">
                <summary>分析依据 · {{ report.evidence?.length || 0 }}</summary>
                <ul class="sources">
                    <li v-for="(item, index) in report.evidence" :key="index">
                        <strong>{{ checkLabel(item.kind) }}</strong>
                        <code>{{ item.source }}</code>
                        <span>{{ item.value }}</span>
                    </li>
                </ul>
                <dl>
                    <dt>安装包 SHA-256</dt>
                    <dd>{{ report.sha256 }}</dd>
                    <dt>计划指纹</dt>
                    <dd>{{ report.fingerprint }}</dd>
                </dl>
            </details>
            <details v-if="report.plan" :open="preview">
                <summary>验收计划</summary>
                <pre>{{ JSON.stringify(report.plan, null, 2) }}</pre>
                <button
                    v-if="!readOnly"
                    type="button"
                    class="secondary"
                    :disabled="busy || (preview && entry.status !== 'PREVIEW')"
                    @click="adopt"
                >
                    合并到策略草稿
                </button>
                <p>
                    保留已设置的必测项、服务和同名接口检查。核对后保存才能生效。
                </p>
            </details>
        </template>
    </article>
</template>

<style scoped>
.report {
    font-size: 14px;
    overflow-wrap: anywhere;
}
.head,
.identity,
.metadata,
.counts,
.capabilities {
    display: flex;
    align-items: center;
    gap: 8px 14px;
    flex-wrap: wrap;
}
.head {
    justify-content: space-between;
}
.identity strong {
    font-size: 17px;
}
.metadata {
    margin-top: 10px;
    color: #4a6473;
    font-size: 13px;
}
.report :is(h3, p) {
    margin: 12px 0;
}
.status,
.capabilities span {
    background: #edf2f5;
    color: #455e70;
    border-radius: 5px;
    font-weight: 600;
    padding: 4px 8px;
    font-size: 13px;
    white-space: nowrap;
}
.status[data-result="PASSED"] {
    background: #def2e9;
    color: #155d37;
}
.status[data-result="FAILED"] {
    background: #ffe8eb;
    color: #9d1b2e;
}
.status[data-result="RUNNING"] {
    background: #dceefd;
    color: #174e86;
}
.status[data-result="UNCOVERED"],
.caution {
    color: #80420a;
    background: #fff3dc;
}
.caution {
    padding: 10px 14px;
    border-radius: 6px;
    margin: 12px 0;
}
.caution ul {
    padding-left: 18px;
    margin-bottom: 0;
}
.capabilities {
    gap: 6px;
}
.capabilities span {
    font-weight: 500;
    white-space: normal;
}
.checks,
.sources {
    padding: 0;
    margin: 8px 0;
    list-style: none;
}
.checks li,
.sources li {
    display: grid;
    grid-template-columns: 6em minmax(8em, 1fr) 3fr;
    align-items: baseline;
    justify-items: start;
    gap: 8px;
    padding: 10px 0;
    border-bottom: 1px solid #e5eded;
}
.sources li {
    grid-template-columns: minmax(6em, 1fr) 2fr 2fr;
}
.checks li:last-child,
.sources li:last-child {
    border-bottom: none;
}
details {
    border-top: 1px solid var(--admin-border);
    padding-top: 14px;
    margin-top: 14px;
}
summary {
    color: var(--admin-accent);
    font-weight: 650;
    cursor: pointer;
}
dl {
    display: grid;
    grid-template-columns: auto 1fr;
    gap: 6px 12px;
    font-size: 13px;
    color: #485f72;
}
dd {
    font-family: ui-monospace, monospace;
    margin: 0;
}
pre {
    font:
        13px/1.65 ui-monospace,
        monospace;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    background: #f5f9fa;
    padding: 12px;
    max-height: 24rem;
    overflow: auto;
}
@media (max-width: 640px) {
    .checks li,
    .sources li {
        grid-template-columns: auto 1fr;
    }
    li span:last-child {
        grid-column: 1/-1;
    }
    dl {
        grid-template-columns: 1fr;
    }
}
</style>
