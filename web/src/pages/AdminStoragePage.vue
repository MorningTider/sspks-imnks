<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    loadStorage,
    previewCleanup,
    saveStorageLimits,
    type Preview,
    type Report,
    type Thresholds,
} from "../api/storage";
import { formatDateTime } from "../utils/dateTime";
import {
    dockerEngines,
    dockerStatus,
    formatStorage as size,
    storageTotal,
    summarizeStorage,
} from "../utils/storage";

const report = ref<Report>();
const engines = computed(() => dockerEngines(report.value?.nodes ?? []));
const limits = ref<Thresholds>({ volumeGib: 0, workerGib: 0, revision: 0 });
const preview = ref<Preview>();
const selected = ref("");
const busy = ref("");
const error = ref("");
const message = ref("");
const by = ref<"project" | "worker">("project");
const keyword = ref("");
const policy = computed(() =>
    report.value?.policies.find((row) => row.packageId === selected.value),
);
const groups = computed(() =>
    summarizeStorage(report.value?.allocations ?? [], by.value).filter((row) =>
        (row.name + " " + row.id)
            .toLowerCase()
            .includes(keyword.value.trim().toLowerCase()),
    ),
);
const types = computed(
    () =>
        report.value?.usage.filter(
            (item) => !["DATABASE", "BACKUP"].includes(item.kind),
        ) ?? [],
);
const warnings = computed(() => [
    ...(report.value?.usage.filter((r) => r.low).map((r) => r.label) ?? []),
    ...(report.value?.nodes.filter((r) => r.low).map((r) => r.name) ?? []),
]);
const dirty = computed(
    () =>
        limits.value.volumeGib !== report.value?.thresholds.volumeGib ||
        limits.value.workerGib !== report.value?.thresholds.workerGib,
);
async function perform(action: string, work: () => Promise<void>) {
    if (busy.value) return;
    busy.value = action;
    error.value = "";
    message.value = "";
    try {
        await work();
    } catch (e) {
        error.value = e instanceof Error ? e.message : action + "失败";
    } finally {
        busy.value = "";
    }
}
async function readReport() {
    const data = await loadStorage();
    if (!data) throw new Error("未收到存储统计");
    report.value = data;
    limits.value = { ...data.thresholds };
    preview.value = undefined;
    if (!policy.value) selected.value = data.policies[0]?.packageId ?? "";
}
function refresh() {
    return perform("正在盘点存储", readReport);
}
function save() {
    return perform("正在保存告警阈值", async () => {
        const saved = await saveStorageLimits(limits.value);
        if (!saved) throw new Error("未收到保存结果，请刷新核对");
        message.value = "已保存告警阈值";
        limits.value = { ...saved };
        await readReport();
    });
}
function resetPreview() {
    preview.value = undefined;
    error.value = "";
    message.value = "";
}
function simulate() {
    return perform("正在核对版本与引用", async () => {
        preview.value = undefined;
        const data = await previewCleanup(selected.value);
        if (!data) throw new Error("未收到清理预览");
        preview.value = data;
    });
}
onMounted(refresh);
</script>

<template>
    <section class="card storage" :aria-busy="!!busy">
        <div class="section-head">
            <div>
                <h2>容量概览</h2>
                <p v-if="report" class="hint">
                    最近盘点 {{ formatDateTime(report.sampledAt) }} · 北京时间
                </p>
            </div>
            <button class="secondary" :disabled="!!busy" @click="refresh">
                重新盘点
            </button>
        </div>
        <p v-if="busy" role="status">{{ busy }}…</p>
        <p v-if="message" role="status">{{ message }}</p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <template v-if="report">
            <p class="warning" v-if="warnings.length" role="alert">
                可用空间低于告警阈值 · {{ warnings.join("、") }}
            </p>
            <div class="overview">
                <div>
                    <span>已统计文件</span
                    ><strong>{{ size(storageTotal(report.usage)) }}</strong>
                </div>
                <div>
                    <span>SPK 所在卷可用</span
                    ><strong>{{
                        size(
                            report.usage.find((r) => r.kind === "SPK")
                                ?.freeBytes,
                        )
                    }}</strong>
                </div>
                <div>
                    <span>构建节点</span
                    ><strong>{{ report.nodes.length }} 台</strong>
                </div>
                <div>
                    <span>空间告警</span
                    ><strong>{{ warnings.length }} 项</strong>
                </div>
            </div>
            <h3>平台占用</h3>
            <p class="hint">
                按文件逻辑大小统计，日志已计入数据库。不同目录可能共用同一个卷，可用容量不能相加。
            </p>
            <div class="scroll">
                <table>
                    <thead>
                        <tr>
                            <th>类型</th>
                            <th>文件 / 记录</th>
                            <th>占用</th>
                            <th>可用 / 卷容量</th>
                            <th>可用下限</th>
                            <th>状态</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="item in report.usage" :key="item.kind">
                            <th scope="row">{{ item.label }}</th>
                            <td>{{ item.entries ?? "—" }}</td>
                            <td>{{ size(item.bytes) }}</td>
                            <td>
                                <template v-if="item.totalBytes"
                                    >{{ size(item.freeBytes) }} /
                                    {{ size(item.totalBytes)
                                    }}<meter
                                        :value="item.freeBytes ?? 0"
                                        :max="item.totalBytes"
                                        :aria-label="
                                            item.label + '所在卷可用空间'
                                        "
                                    ></meter></template
                                ><template v-else>—</template>
                            </td>
                            <td>
                                {{
                                    item.minimumGib
                                        ? item.minimumGib + " GiB"
                                        : "—"
                                }}
                            </td>
                            <td :class="{ risk: item.low }">
                                {{ item.low ? "低于阈值 " : ""
                                }}{{ item.note || (!item.low ? "已统计" : "") }}
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <form class="thresholds" @submit.prevent="save">
                <label
                    >平台卷下限（GiB）<input
                        type="number"
                        v-model.number="limits.volumeGib"
                        min="0"
                        max="1048576"
                        step="1"
                        :disabled="!!busy"
                        required
                /></label>
                <label
                    >节点工作区下限（GiB）<input
                        type="number"
                        v-model.number="limits.workerGib"
                        min="0"
                        max="1048576"
                        step="1"
                        :disabled="!!busy"
                        required
                /></label>
                <button :disabled="!!busy || !dirty">保存告警阈值</button>
            </form>
            <p class="hint">
                设为 0
                关闭对应容量告警。依赖缓存仍遵守自动化策略，采用两项下限中的较大值。告警沿用平台通知设置，不会触发清理。
            </p>
            <div class="section-head">
                <h3>文件归属</h3>
                <div class="filters">
                    <select aria-label="汇总维度" v-model="by">
                        <option value="project">按项目</option>
                        <option value="worker">按节点</option>
                    </select>
                    <input
                        aria-label="筛选归属"
                        type="search"
                        v-model="keyword"
                        placeholder="筛选名称或标识"
                    />
                </div>
            </div>
            <p class="hint">
                按首次入库和构建引用归属，共享文件只计一次。平台数据库、备份和节点
                Docker 用量单独列出。
            </p>
            <div class="scroll">
                <table>
                    <thead>
                        <tr>
                            <th>
                                {{ by === "project" ? "项目" : "构建节点" }}
                            </th>
                            <th v-for="item in types" :key="item.kind">
                                {{ item.label }}
                            </th>
                            <th>合计</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="row in groups" :key="row.id">
                            <th scope="row">
                                {{ row.name
                                }}<small
                                    v-if="
                                        row.id.startsWith('id:') &&
                                        row.id.slice(3) !== row.name
                                    "
                                    >{{ row.id.slice(3) }}</small
                                >
                            </th>
                            <td v-for="item in types" :key="item.kind">
                                {{
                                    item.bytes === null
                                        ? "未测量"
                                        : size(row.types[item.kind] ?? 0)
                                }}
                            </td>
                            <td>{{ size(row.bytes) }}</td>
                        </tr>
                        <tr v-if="!groups.length">
                            <td :colspan="types.length + 2">
                                暂无符合条件的文件记录
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <h3>构建节点</h3>
            <p v-if="!report.nodes.length" class="hint">
                当前无执行实例的存储样本。实例池缩至 0 时，可在「Worker
                与队列」查看主机状态。
            </p>
            <div v-else class="scroll">
                <table>
                    <thead>
                        <tr>
                            <th>节点 / 目标平台</th>
                            <th>工作区可用</th>
                            <th>构建要求</th>
                            <th>可用内存</th>
                            <th>最近预检</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="node in report.nodes" :key="node.name">
                            <th scope="row">
                                {{ node.name
                                }}<small>{{ node.platform }}</small>
                            </th>
                            <td :class="{ risk: node.low }">
                                {{ size(node.freeBytes)
                                }}{{ node.low ? " · 低于阈值" : "" }}
                            </td>
                            <td>{{ size(node.minimumFreeBytes) }}</td>
                            <td>{{ size(node.availableMemoryBytes) }}</td>
                            <td>
                                {{ formatDateTime(node.checkedAt)
                                }}{{ node.stale ? " · 缺少近期数据" : "" }}
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <template v-if="engines.length">
                <h3>Docker 用量</h3>
                <p class="hint">
                    同一引擎仅列出最新样本。镜像和缓存可能共享存储层，以下估值不计入平台文件总量。可回收量由
                    Docker 估算，平台不会自动清理。
                </p>
                <p v-if="engines.some((row) => !row.sample)" class="hint">
                    未上报的节点请检查 Worker 版本和环境变量
                    <code>SPK_WORKER_DOCKER_USAGE=1</code
                    >。启用后每五分钟最多采集一次。
                </p>
                <div class="scroll">
                    <table>
                        <thead>
                            <tr>
                                <th>共用引擎的节点</th>
                                <th>镜像</th>
                                <th>构建缓存</th>
                                <th>缓存可回收</th>
                                <th>采集状态</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="row in engines" :key="row.id">
                                <th scope="row">{{ row.names.join("、") }}</th>
                                <td>{{ size(row.sample?.imageBytes) }}</td>
                                <td>{{ size(row.sample?.cacheBytes) }}</td>
                                <td>
                                    {{ size(row.sample?.reclaimableBytes) }}
                                </td>
                                <td
                                    :class="{
                                        risk:
                                            row.sample?.stale ||
                                            (row.sample &&
                                                !['READY', 'DEFERRED'].includes(
                                                    row.sample.status,
                                                )),
                                    }"
                                >
                                    {{ dockerStatus(row.sample) }}
                                    <small v-if="row.sample?.checkedAt">{{
                                        formatDateTime(row.sample.checkedAt)
                                    }}</small>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </template>
            <h3>清理预览</h3>
            <p class="hint">
                按已保存策略计算，不执行清理。构建日志保留
                {{ report.logDays }} 天，已过期 {{ report.expiredLogs }} 条，共
                {{ size(report.expiredLogBytes) }}。日志清理后 SQLite
                可复用空间，数据库文件不一定缩小。
            </p>
            <div class="filters" v-if="report.policies.length">
                <select
                    aria-label="选择要预览的套件"
                    v-model="selected"
                    @change="resetPreview"
                    :disabled="!!busy"
                >
                    <option
                        v-for="p in report.policies"
                        :key="p.packageId"
                        :value="p.packageId"
                    >
                        {{ p.displayName }} · {{ p.packageId }}
                    </option>
                </select>
                <button :disabled="!!busy || !policy" @click="simulate">
                    预览历史 SPK
                </button>
            </div>
            <p v-else>暂无可预览的套件</p>
            <template v-if="policy">
                <p>
                    {{
                        policy.enabled
                            ? "每天 " + policy.dailyTime
                            : "定时清理已关闭，仅作模拟"
                    }}
                    · 每个兼容目标保留最新版本及
                    {{ policy.keepHistory }} 个历史版本 · 至少保护
                    {{ policy.minimumAgeDays }} 天
                </p>
                <p v-if="policy.lastRunAt">
                    上次清理 {{ formatDateTime(policy.lastRunAt) }} · 成功
                    {{ policy.lastDeleted }} 个 · 失败
                    {{ policy.lastFailed }} 个 · 实际清理文件大小
                    {{ size(policy.deletedBytes) }}
                </p>
                <p v-else class="hint">暂无已完成的定时清理记录</p>
            </template>
            <div v-if="preview" class="preview" role="status">
                <strong
                    >预计可清理 {{ preview.count }} 个 SPK，共
                    {{ size(preview.sizeBytes) }}</strong
                >
                <p>
                    执行前还会核对文件摘要及引用。以下最多显示 100
                    个版本，实际清理大小按成功清理的制品记录核算。
                </p>
                <div v-if="preview.items.length" class="scroll">
                    <table>
                        <thead>
                            <tr>
                                <th>版本</th>
                                <th>架构</th>
                                <th>发布时间</th>
                                <th>大小</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="item in preview.items" :key="item.id">
                                <th scope="row">{{ item.version }}</th>
                                <td>{{ item.arch }}</td>
                                <td>{{ formatDateTime(item.publishedAt) }}</td>
                                <td>{{ size(item.sizeBytes) }}</td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </div>
        </template>
    </section>
</template>

<style scoped>
.storage {
    min-width: 0;
    font-variant-numeric: tabular-nums;
}
.storage .section-head {
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
}
.storage .section-head h2,
.storage .section-head p {
    margin: 0;
}
.storage .section-head p {
    margin-top: 5px;
}
.overview {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(180px, 100%), 1fr));
    gap: 12px;
    margin: 16px 0 24px;
}
.overview > div,
.thresholds,
.preview {
    border: 1px solid #d2e4e3;
    border-radius: 10px;
    padding: 16px;
    background: #f6faf9;
}
.overview span,
small {
    display: block;
    font-size: 13px;
    color: #526b76;
    overflow-wrap: anywhere;
}
.overview strong {
    display: block;
    font-size: 22px;
    margin-top: 6px;
}
.scroll {
    overflow: auto;
    max-height: 28rem;
}
.scroll table {
    width: 100%;
    min-width: 660px;
}
.scroll th,
.scroll td {
    font-size: 14px;
    padding: 13px 12px;
    white-space: normal;
    overflow-wrap: anywhere;
}
.scroll thead th {
    position: sticky;
    top: 0;
}
meter {
    display: block;
    width: min(100%, 14rem);
    accent-color: #087e72;
}
.filters,
.thresholds {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
    align-items: end;
}
.section-head .filters {
    flex: 0 1 26rem;
    min-width: 0;
}
.filters select {
    flex: 0 1 24rem;
    max-width: 100%;
}
.section-head .filters select {
    flex: 0 1 9rem;
}
.filters input {
    flex: 1 1 14rem;
}
.thresholds {
    margin-top: 16px;
}
.thresholds label {
    display: grid;
    min-width: 0;
    flex: 0 1 14rem;
    gap: 6px;
    font-size: 14px;
}
.storage h3,
.storage .section-head:has(h3) {
    margin-top: 26px;
}
.storage .section-head h3 {
    margin: 0;
}
.warning {
    border-left: 3px solid #ad570b;
    background: #fff5e7;
    padding: 12px;
}
.warning,
.risk {
    color: #924609;
}
.hint,
.preview p {
    line-height: 1.6;
}
</style>
