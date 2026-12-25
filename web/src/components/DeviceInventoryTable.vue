<script setup lang="ts">
import { computed, ref, watch } from "vue";
import AdminPagination from "./AdminPagination.vue";
import { matchInventory } from "../utils/deviceInventory";
import type {
    Device,
    DeviceCandidate,
    InventoryChannel,
    PreflightReport,
} from "../api/devices";
const props = defineProps<{
    device: Device;
    candidates: DeviceCandidate[];
    checks: PreflightReport[];
    agentReady: boolean;
    stale: boolean;
    busy: boolean;
}>();
const channel = defineModel<InventoryChannel>("channel", { required: true });
const emit = defineEmits<{
    view: [report: PreflightReport];
    preflight: [device: Device, candidate: DeviceCandidate];
    analyze: [device: Device, candidate: DeviceCandidate];
}>();
const sshReady = computed(
    () => !!(props.device.credentialConfigured && props.device.fingerprint),
);
const canCheck = computed(() =>
    channel.value === "SSH" ? sshReady.value : props.agentReady,
);
const keyword = ref("");
const filter = ref("all");
const runningText = { RUNNING: "运行中", STOPPED: "已停止", UNKNOWN: "未知" };
const verdictText = { PASS: "通过", BLOCKED: "未通过", UNKNOWN: "待核实" };
const inventory = computed(() =>
    matchInventory(
        props.device.snapshot?.packages ?? [],
        props.candidates,
        props.checks,
    ),
);
const rows = computed(() =>
    inventory.value.filter((row) => {
        if (filter.value === "available" && !row.candidate) return false;
        if (filter.value === "installed" && !row.current) return false;
        if (
            filter.value === "issue" &&
            (!row.report || row.report.verdict === "PASS")
        )
            return false;
        return (row.name + " " + row.packageId)
            .toLowerCase()
            .includes(keyword.value.toLowerCase());
    }),
);
function time(value?: number | null) {
    return value
        ? new Date(value).toLocaleString("zh-CN", { hour12: false })
        : "未采集";
}

const pageSize = 10;
const page = ref(1);
const scroller = ref<HTMLElement>();
const pageCount = computed(() =>
    Math.max(1, Math.ceil(rows.value.length / pageSize)),
);
const visibleRows = computed(() =>
    rows.value.slice((page.value - 1) * pageSize, page.value * pageSize),
);
watch([keyword, filter], () => {
    page.value = 1;
});
watch([pageCount, () => props.busy], () => {
    if (!props.busy) page.value = Math.min(page.value, pageCount.value);
});
watch([page, keyword, filter], () => scroller.value?.scrollTo(0, 0), {
    flush: "post",
});
function view(report: PreflightReport) {
    emit("view", report);
}
function analyze(device: Device, candidate: DeviceCandidate) {
    emit("analyze", device, candidate);
}
function preflight(device: Device, candidate: DeviceCandidate) {
    emit("preflight", device, candidate);
}
</script>
<template>
    <div class="inventory-meta">
        <span
            >{{ device.host }} · 已安装
            {{ device.snapshot?.packages.length }} 个 · 平台兼容
            {{ candidates.length }} 个</span
        >
        <span :class="{ notice: stale }"
            >{{ stale ? "快照过期或设备离线 · " : "" }}上次同步
            {{ time(device.lastSyncAt) }}</span
        >
    </div>
    <div class="filters">
        <input
            type="search"
            aria-label="查找套件"
            placeholder="搜索套件名称或 ID"
            v-model.trim="keyword"
        />
        <select aria-label="筛选套件" v-model="filter">
            <option value="all">全部套件</option>
            <option value="installed">仅已安装</option>
            <option value="available">有平台版本</option>
            <option value="issue">预检异常</option>
        </select>
        <label
            >预检通道
            <select v-model="channel" :disabled="busy || !device.enabled">
                <option value="SSH" :disabled="!sshReady">SSH 即时采集</option>
                <option value="AGENT" :disabled="!agentReady">
                    Agent 最近快照
                </option>
            </select>
        </label>
    </div>
    <p v-if="!device.enabled" class="notice">设备已停用，仅显示历史清单。</p>
    <p v-else-if="!canCheck" class="notice">
        当前预检通道不可用，请核对连接或选择其他通道。
    </p>
    <p v-else-if="channel === 'AGENT'" class="notice">
        Agent 不读取数据目录。路径和迁移标记仍需核实。
    </p>
    <div
        class="scroll"
        ref="scroller"
        tabindex="0"
        role="region"
        aria-label="套件列表"
        v-if="rows.length"
    >
        <table>
            <thead>
                <tr>
                    <th scope="col">套件 / ID</th>
                    <th scope="col">已安装</th>
                    <th scope="col">平台兼容版</th>
                    <th scope="col">运行状态</th>
                    <th scope="col">上次预检</th>
                    <th scope="col" class="actions-title">操作</th>
                </tr>
            </thead>
            <tbody>
                <tr v-for="row in visibleRows" :key="row.packageId">
                    <th scope="row">
                        {{ row.name }}<small>{{ row.packageId }}</small>
                    </th>
                    <td data-label="已安装">
                        {{ row.current?.version || "未安装" }}
                    </td>
                    <td data-label="平台兼容版">
                        {{ row.candidate?.version || "—" }}
                    </td>
                    <td data-label="运行状态">
                        {{ row.current ? runningText[row.current.status] : "—"
                        }}<small v-if="row.current?.ports?.length"
                            >端口 {{ row.current.ports.join("、") }}</small
                        >
                    </td>
                    <td data-label="上次预检">
                        <template v-if="row.report"
                            ><button
                                :disabled="!!busy"
                                class="secondary"
                                :data-result="row.report.verdict"
                                @click="view(row.report)"
                            >
                                {{ verdictText[row.report.verdict] }}</button
                            ><small>{{
                                time(row.report.checkedAt)
                            }}</small></template
                        ><span v-else>—</span>
                    </td>
                    <td data-label="操作">
                        <div v-if="row.candidate" class="row-actions">
                            <button
                                type="button"
                                class="secondary"
                                :aria-label="row.name + ' 分析依赖'"
                                :disabled="
                                    !!busy ||
                                    !device.enabled ||
                                    device.status !== 'ONLINE'
                                "
                                @click="analyze(device, row.candidate)"
                            >
                                分析依赖
                            </button>
                            <button
                                class="secondary"
                                :disabled="
                                    !!busy || !device.enabled || !canCheck
                                "
                                @click="preflight(device, row.candidate)"
                            >
                                {{ row.current ? "升级预检" : "安装预检" }}
                            </button>
                        </div>
                        <span v-else>无匹配版本</span>
                    </td>
                </tr>
            </tbody>
        </table>
    </div>
    <p v-else-if="!busy" class="empty" role="status">
        {{
            inventory.length
                ? "没有匹配的套件，请修改搜索或筛选条件。"
                : "暂无套件。"
        }}
    </p>

    <AdminPagination
        v-if="rows.length"
        v-model:page="page"
        label="套件清单分页"
        :page-size="pageSize"
        :page-count="pageCount"
        :total="rows.length"
        :busy="busy"
    />
</template>
<style scoped>
.inventory-meta,
.filters,
.filters label {
    display: flex;
    gap: 8px;
    align-items: center;
    flex-wrap: wrap;
    font-size: 14px;
}
.inventory-meta {
    color: #506974;
    justify-content: space-between;
    font-size: 13px;
}
.inventory-meta span:first-child {
    color: var(--admin-ink);
    font-weight: 600;
}
.filters {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(9rem, 12rem) auto;
    gap: 12px;
}
.filters label {
    flex-wrap: nowrap;
    white-space: nowrap;
}
.filters select {
    min-width: 9.5rem;
}
.notice,
[data-result="UNKNOWN"] {
    color: #93580d;
    margin: 0;
}
[data-result="PASS"] {
    color: #006449;
}
[data-result="BLOCKED"] {
    color: #aa2936;
}
.scroll {
    min-height: 9rem;
    max-height: 55dvh;
    overflow: auto;
    border: 1px solid var(--admin-border);
    border-radius: 8px;
    overscroll-behavior: contain;
}
.scroll table {
    margin: 0;
    border-spacing: 0;
    border-collapse: separate;
}
.scroll th,
.scroll td {
    padding: 11px 10px;
    text-align: left;
    white-space: normal;
    vertical-align: middle;
}
.scroll thead th {
    position: sticky;
    top: 0;
    z-index: 1;
    white-space: nowrap;
    background: #eef5f5;
}
.scroll tbody th {
    background: transparent;
    font-weight: 600;
    color: var(--admin-ink);
    max-width: 15rem;
}
.scroll tbody tr:last-child > * {
    border-bottom: 0;
}
.scroll tbody tr:hover {
    background: #f6fafa;
}
.scroll small {
    display: block;
    margin-top: 4px;
    color: #526977;
    font-weight: 400;
    font-size: 12px;
}
.scroll button {
    white-space: nowrap;
}
.scroll .row-actions {
    align-items: center;
}
.scroll .actions-title {
    width: 14rem;
}
.admin-pagination {
    margin: 0;
}
@media (max-width: 880px) {
    .filters {
        grid-template-columns: 1fr auto;
        gap: 8px;
    }
    .filters input {
        grid-column: 1/-1;
    }
    .filters select {
        min-width: 0;
    }
    .scroll table,
    .scroll tbody {
        display: block;
        overflow: visible;
    }
    .scroll thead {
        position: absolute;
        width: 1px;
        height: 1px;
        overflow: hidden;
        clip-path: inset(50%);
    }
    .scroll tr {
        display: block;
        padding: 10px 12px;
        border-bottom: 1px solid var(--admin-border);
    }
    .scroll tbody th,
    .scroll td {
        border: 0;
        padding: 4px 0;
        max-width: none;
        display: block;
    }
    .scroll tbody th {
        font-size: 15px;
        margin-bottom: 5px;
    }
    .scroll td {
        display: grid;
        grid-template-columns: 6rem minmax(0, 1fr);
        align-items: center;
    }
    .scroll td::before {
        content: attr(data-label);
        color: #526977;
    }
    .scroll td small {
        grid-column: 2;
    }
    .scroll td button {
        justify-self: start;
    }
    .admin-pagination {
        justify-content: space-between;
        padding: 6px;
        gap: 4px;
    }
    .admin-pagination :deep(.admin-page-status) {
        display: grid;
        text-align: center;
        font-size: 12px;
        gap: 2px;
    }
}
@media (max-width: 480px) {
    .inventory-meta {
        gap: 4px;
    }
    .filters {
        grid-template-columns: minmax(0, 1fr) minmax(0, 1.1fr);
        align-items: end;
    }
    .filters label {
        display: grid;
        gap: 4px;
    }
    .filters input {
        grid-column: 1;
        grid-row: 1;
    }
    .filters select {
        grid-column: 2;
        grid-row: 1;
    }
    .filters label {
        grid-column: 1/-1;
        grid-template-columns: auto minmax(0, 1fr);
    }
    .filters input,
    .filters select {
        font-size: 13px;
    }
    .admin-pagination :deep(button) {
        padding-inline: 7px;
    }
}
</style>
