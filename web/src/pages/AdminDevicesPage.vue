<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import DeviceAgentPanel from "../components/DeviceAgentPanel.vue";
import DevicePreflightReport from "../components/DevicePreflightReport.vue";
import DependencyAvailabilityDialog from "../components/DependencyAvailabilityDialog.vue";
import DeviceEditor from "../components/DeviceEditor.vue";
import AdminFormDialog from "../components/AdminFormDialog.vue";
import { confirmAdmin } from "../utils/adminConfirmation";
import { matchInventory, snapshotStale } from "../utils/deviceInventory";
import {
    listDevices,
    deleteDevice,
    probeDevice,
    trustDevice,
    syncAgent,
    type InventoryChannel,
    syncDevice,
    deviceCandidates,
    checkUpgrade,
    recentChecks,
    type Device,
    type HostIdentity,
    type DeviceCandidate,
    type PreflightReport,
} from "../api/devices";

const emit = defineEmits<{ openTerminal: [id: string] }>();
function openTerminal(id: string) {
    emit("openTerminal", id);
}
const devices = ref<Device[]>([]);
const selectedId = ref("");
const selected = computed(() =>
    devices.value.find((d) => d.id === selectedId.value),
);
const agentReady = ref(false);
const sshReady = computed(
    () =>
        !!(selected.value?.credentialConfigured && selected.value.fingerprint),
);
const channel = ref<InventoryChannel>("SSH");
const canCheck = computed(() =>
    channel.value === "AGENT" ? agentReady.value : sshReady.value,
);
function availability(id: string, ready: boolean) {
    if (id === selectedId.value) agentReady.value = ready;
}
function useAgent(device: Device) {
    return perform("采用 Agent 快照", async () => {
        replaceDevice(await syncAgent(device.id));
        await loadDetails(device.id);
        channel.value = "AGENT";
    });
}
const candidates = ref<DeviceCandidate[]>([]);
const dependencies = ref<InstanceType<typeof DependencyAvailabilityDialog>>();
const checks = ref<PreflightReport[]>([]);
const detail = ref<PreflightReport>();
const viewing = ref(false);
const editor = ref(false);
const editing = ref<Device>();
const probe = ref<HostIdentity>();
const busy = ref("");
const error = ref("");
const keyword = ref("");
const filter = ref("all");
const now = ref(Date.now());
const statusText = {
    NEVER: "待同步",
    ONLINE: "上次同步成功",
    OFFLINE: "连接失败",
    DISABLED: "已停用",
};
const runningText = { RUNNING: "运行中", STOPPED: "已停止", UNKNOWN: "未知" };
const verdictText = { PASS: "通过", BLOCKED: "未通过", UNKNOWN: "待核实" };
const stale = computed(
    () =>
        selected.value &&
        snapshotStale(
            selected.value.lastSyncAt,
            selected.value.status,
            now.value,
        ),
);
const inventory = computed(() =>
    matchInventory(
        selected.value?.snapshot?.packages ?? [],
        candidates.value,
        checks.value,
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
function size(value?: number | null) {
    return value == null ? "未知" : (value / 1024 ** 3).toFixed(1) + " GiB";
}
async function perform(label: string, action: () => Promise<void>) {
    if (busy.value) return;
    error.value = "";
    busy.value = label;
    try {
        await action();
    } catch (e) {
        error.value = e instanceof Error ? e.message : "设备操作失败";
    } finally {
        busy.value = "";
        now.value = Date.now();
    }
}
function replaceDevice(device: Device) {
    const index = devices.value.findIndex((d) => d.id === device.id);
    if (index >= 0) devices.value.splice(index, 1, device);
    else devices.value.push(device);
}
async function loadDetails(id: string) {
    if (id !== selectedId.value) {
        agentReady.value = false;
        channel.value = devices.value.find((d) => d.id === id)
            ?.credentialConfigured
            ? "SSH"
            : "AGENT";
        keyword.value = "";
        filter.value = "all";
    }
    probe.value = undefined;
    selectedId.value = id;
    candidates.value = [];
    checks.value = [];
    if (!id) return;
    checks.value = await recentChecks(id);
    if (selected.value?.snapshot) candidates.value = await deviceCandidates(id);
}
async function refreshList() {
    devices.value = await listDevices();
    await loadDetails(selected.value?.id ?? devices.value[0]?.id ?? "");
}
function reload() {
    return perform("读取设备", refreshList);
}
function select(id: string) {
    return perform("加载设备清单", () => loadDetails(id));
}
function edit(device?: Device) {
    editing.value = device;
    editor.value = true;
}
function saved(device: Device) {
    channel.value = device.credentialConfigured ? "SSH" : "AGENT";
    replaceDevice(device);
    return select(device.id);
}
async function remove(device: Device) {
    if (
        !(await confirmAdmin({
            title: "删除设备连接",
            message:
                "将移除 " +
                device.name +
                " 的连接配置、凭证和快照，撤销设备验收地址和渠道订阅。既有验收记录会保留，NAS 上的套件和数据保持原样。",
            confirmLabel: "删除连接",
        }))
    )
        return;
    await perform("删除设备连接", async () => {
        await deleteDevice(device.id);
        await refreshList();
    });
}
function testIdentity(device: Device) {
    return perform("读取 SSH 主机指纹", async () => {
        probe.value = undefined;
        probe.value = await probeDevice(device.id);
    });
}
async function trust(device: Device, identity: HostIdentity) {
    if (
        !(await confirmAdmin({
            title: "确认 SSH 主机身份",
            message:
                "请通过可信渠道核对 " +
                identity.host +
                " 的指纹 " +
                identity.fingerprint +
                "。确认后平台将允许使用已保存凭证连接此主机。",
            confirmLabel: "已核对，信任此主机",
        }))
    )
        return;
    await perform("确认主机身份", async () => {
        channel.value = "SSH";
        replaceDevice(await trustDevice(device.id, identity.fingerprint));
        await loadDetails(device.id);
    });
}
function sync(device: Device) {
    return perform("正在同步 NAS", async () => {
        channel.value = "SSH";
        replaceDevice(await syncDevice(device.id));
        await loadDetails(device.id);
    });
}
function view(report: PreflightReport) {
    detail.value = report;
    viewing.value = true;
}
function analyze(device: Device, candidate: DeviceCandidate) {
    return dependencies.value?.inspect(device, candidate);
}
function preflight(device: Device, candidate: DeviceCandidate) {
    const source = channel.value;
    return perform(
        (source === "SSH"
            ? "正在同步 SSH 并检查 "
            : "正在使用 Agent 快照检查 ") + candidate.name,
        async () => {
            const report = await checkUpgrade(
                device.id,
                candidate.artifactId,
                source,
            );
            view(report);
            await refreshList();
        },
    );
}
let timer: number;
onMounted(() => {
    void reload();
    timer = window.setInterval(() => (now.value = Date.now()), 15000);
});
onUnmounted(() => window.clearInterval(timer));
</script>
<template>
    <section class="card devices">
        <div class="section-head device-heading">
            <div>
                <h2>服务器列表</h2>
                <p v-if="devices.length" class="hint">
                    共 {{ devices.length }} 台。同步清单和预检只读取设备信息。
                </p>
            </div>
            <div class="row-actions">
                <button class="secondary" :disabled="!!busy" @click="reload">
                    刷新列表
                </button>
                <button :disabled="!!busy" @click="edit()">添加设备</button>
            </div>
        </div>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-if="busy" role="status">{{ busy }}…</p>
        <div v-else-if="!devices.length && !error" class="devices-empty">
            <svg
                viewBox="0 0 24 24"
                width="28"
                height="28"
                fill="none"
                stroke="currentColor"
                stroke-width="1.6"
                stroke-linecap="round"
                aria-hidden="true"
            >
                <rect x="3" y="3" width="18" height="8" rx="2" />
                <rect x="3" y="13" width="18" height="8" rx="2" />
                <path d="M7 7h.5M7 17h.5M14 7h3M14 17h3" />
            </svg>
            <div>
                <strong>尚未添加群晖服务器</strong>
                <p class="hint">
                    添加设备后，可通过 SSH 或 NAS Agent 同步套件清单。
                </p>
            </div>
        </div>
        <div class="servers" v-if="devices.length">
            <div
                v-for="device in devices"
                :key="device.id"
                class="server-entry"
                :class="{ 'is-selected': selectedId === device.id }"
            >
                <button
                    type="button"
                    class="server secondary"
                    :aria-pressed="selectedId === device.id"
                    :disabled="!!busy"
                    @click="select(device.id)"
                >
                    <strong>{{ device.name }}</strong>
                    <span>
                        {{ device.environment === "TEST" ? "测试" : "生产" }} ·
                        {{ device.groupName || "未分组" }}
                    </span>
                    <span
                        >{{ statusText[device.status] }} ·
                        {{ device.host }}</span
                    >
                </button>
                <button
                    type="button"
                    class="secondary terminal-link"
                    :aria-label="'打开 ' + device.name + ' 的命令行'"
                    :disabled="!!busy"
                    @click="openTerminal(device.id)"
                >
                    <svg
                        width="16"
                        height="16"
                        viewBox="0 0 24 24"
                        fill="none"
                        stroke="currentColor"
                        stroke-width="2"
                        aria-hidden="true"
                    >
                        <path d="m4 6 6 6-6 6M12 18h8" />
                    </svg>
                    命令行
                </button>
            </div>
        </div>
        <template v-if="selected">
            <div class="section-head">
                <h3>
                    {{
                        selected.username
                            ? selected.username +
                              "@" +
                              selected.host +
                              " · " +
                              selected.port
                            : selected.host
                    }}
                </h3>
                <div class="row-actions">
                    <button
                        :disabled="
                            !!busy || !selected.enabled || !selected.username
                        "
                        class="secondary"
                        @click="testIdentity(selected)"
                    >
                        检测主机
                    </button>
                    <button
                        :disabled="
                            !!busy ||
                            !selected.enabled ||
                            !selected.fingerprint ||
                            !selected.credentialConfigured
                        "
                        @click="sync(selected)"
                    >
                        同步清单
                    </button>
                    <button
                        :disabled="!!busy"
                        class="secondary"
                        @click="edit(selected)"
                    >
                        编辑
                    </button>
                    <button
                        :disabled="!!busy"
                        class="secondary danger"
                        @click="remove(selected)"
                    >
                        删除
                    </button>
                </div>
            </div>
            <p v-if="!selected.enabled">连接已停用。下方仅显示历史记录。</p>
            <p v-else-if="!selected.credentialConfigured">
                尚未配置 SSH 凭证。可在下方配对 Agent，或编辑设备添加 SSH 连接。
            </p>
            <p v-else-if="!selected.fingerprint">
                首次同步前，点击「检测主机」核对并信任 SSH 指纹。
            </p>
            <p v-else class="hint">
                已信任 {{ selected.fingerprint }} ·
                {{
                    selected.syncMinutes
                        ? "每 " + selected.syncMinutes + " 分钟同步"
                        : "手动同步"
                }}
            </p>
            <div v-if="probe" class="identity">
                <strong
                    >{{ probe.host }} · {{ probe.elapsedMs }} ms ·
                    {{
                        probe.trusted
                            ? "指纹一致"
                            : selected.fingerprint
                              ? "指纹已变更，请先核实设备身份"
                              : "等待核对指纹"
                    }}</strong
                >
                <p v-if="!probe.trusted && selected.fingerprint">
                    认证已阻止。请独立核对新指纹，确认更换主机后再清除旧凭证并重新绑定。
                </p>
                <code>{{ probe.fingerprint }}</code>
                <button
                    v-if="!probe.trusted && !selected.fingerprint"
                    :disabled="!!busy"
                    @click="trust(selected, probe)"
                >
                    核对并信任
                </button>
            </div>
            <DeviceAgentPanel
                :key="selected.id"
                :device="selected"
                :blocked="!!busy"
                @available="availability"
                @sync="useAgent"
                @detached="reload"
            />
            <p role="alert" v-if="selected.error" class="error">
                {{ time(selected.lastAttemptAt) }} · {{ selected.error }}
            </p>
            <template v-if="selected.snapshot">
                <dl class="facts">
                    <div>
                        <dt>机型与架构</dt>
                        <dd>
                            {{ selected.snapshot.model }} ·
                            {{ selected.snapshot.architecture }}
                        </dd>
                    </div>
                    <div>
                        <dt>DSM 版本</dt>
                        <dd>{{ selected.snapshot.dsmVersion }}</dd>
                    </div>
                    <div>
                        <dt>可用空间</dt>
                        <dd>{{ size(selected.snapshot.freeBytes) }}</dd>
                    </div>
                    <div>
                        <dt>上次成功同步</dt>
                        <dd>{{ time(selected.lastSyncAt) }}</dd>
                    </div>
                </dl>
                <p class="hint">
                    <template v-if="selected.snapshot.source === 'AGENT'"
                        >Agent 上报 ·
                    </template>
                    <template v-else
                        >SSH {{ selected.connectedHost || "连接地址未知" }} ·
                        {{ selected.elapsedMs ?? "—" }} ms ·
                    </template>
                    {{ selected.snapshot.ports?.length ?? "未知" }} 个监听端口
                </p>
                <p v-if="stale" class="notice">
                    上次快照已过期或连接不可用。请同步后再判断当前状态。
                </p>
                <div class="preflight-channel">
                    <label
                        >预检通道
                        <select
                            v-model="channel"
                            :disabled="!!busy || !selected.enabled"
                        >
                            <option value="SSH" :disabled="!sshReady">
                                SSH 即时采集
                            </option>
                            <option value="AGENT" :disabled="!agentReady">
                                Agent 最近快照
                            </option>
                        </select>
                    </label>
                    <span class="hint" v-if="!canCheck"
                        >当前通道不可用，请核对连接或选择其他通道。</span
                    >
                    <span class="hint" v-else-if="channel === 'AGENT'"
                        >Agent
                        不读取数据目录。涉及路径或迁移标记的检查会保留为待核实。</span
                    >
                </div>
                <div class="section-head">
                    <h3>
                        套件清单 · 已安装
                        {{ selected.snapshot.packages.length }} 个
                    </h3>
                    <div class="filters">
                        <input
                            type="search"
                            aria-label="查找套件"
                            placeholder="名称或套件 ID"
                            v-model.trim="keyword"
                        />
                        <select aria-label="筛选套件" v-model="filter">
                            <option value="all">全部套件</option>
                            <option value="installed">仅已安装</option>
                            <option value="available">有平台版本</option>
                            <option value="issue">预检异常</option>
                        </select>
                    </div>
                </div>
                <p v-if="rows.length" class="hint">
                    分析依赖使用上次同步的清单，按需查询已启用的第三方目录，不会连接
                    NAS 或下载安装包。
                </p>
                <div class="scroll" v-if="rows.length">
                    <table>
                        <thead>
                            <tr>
                                <th scope="col">套件 / ID</th>
                                <th scope="col">已安装</th>
                                <th scope="col">平台兼容版</th>
                                <th scope="col">运行状态</th>
                                <th scope="col">上次预检</th>
                                <th scope="col">操作</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="row in rows" :key="row.packageId">
                                <th scope="row">
                                    {{ row.name
                                    }}<small>{{ row.packageId }}</small>
                                </th>
                                <td>{{ row.current?.version || "未安装" }}</td>
                                <td>{{ row.candidate?.version || "—" }}</td>
                                <td>
                                    {{
                                        row.current
                                            ? runningText[row.current.status]
                                            : "—"
                                    }}<small v-if="row.current?.ports?.length"
                                        >端口
                                        {{
                                            row.current.ports.join("、")
                                        }}</small
                                    >
                                </td>
                                <td>
                                    <template v-if="row.report"
                                        ><button
                                            class="secondary"
                                            :data-result="row.report.verdict"
                                            @click="view(row.report)"
                                        >
                                            {{
                                                verdictText[row.report.verdict]
                                            }}</button
                                        ><small>{{
                                            time(row.report.checkedAt)
                                        }}</small></template
                                    ><span v-else>—</span>
                                </td>
                                <td>
                                    <div
                                        v-if="row.candidate"
                                        class="row-actions"
                                    >
                                        <button
                                            type="button"
                                            class="secondary"
                                            :aria-label="row.name + ' 分析依赖'"
                                            :disabled="
                                                !!busy ||
                                                !selected.enabled ||
                                                selected.status !== 'ONLINE'
                                            "
                                            @click="
                                                analyze(selected, row.candidate)
                                            "
                                        >
                                            分析依赖
                                        </button>
                                        <button
                                            class="secondary"
                                            :disabled="
                                                !!busy ||
                                                !selected.enabled ||
                                                !canCheck
                                            "
                                            @click="
                                                preflight(
                                                    selected,
                                                    row.candidate,
                                                )
                                            "
                                        >
                                            {{
                                                row.current
                                                    ? "升级预检"
                                                    : "安装预检"
                                            }}
                                        </button>
                                    </div>
                                    <span v-else>无匹配版本</span>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
                <p v-else-if="!busy">没有匹配的套件。</p>
            </template>
            <details v-if="checks.length">
                <summary>最近 {{ checks.length }} 次预检记录</summary>
                <div class="history">
                    <button
                        v-for="(report, i) in checks"
                        :key="i"
                        class="secondary"
                        @click="view(report)"
                    >
                        {{ time(report.checkedAt) }} · {{ report.packageId }}
                        {{ report.version }} · {{ verdictText[report.verdict] }}
                    </button>
                </div>
            </details>
        </template>
    </section>
    <DeviceEditor v-model="editor" :device="editing" @saved="saved" />
    <DependencyAvailabilityDialog ref="dependencies" />
    <AdminFormDialog v-model="viewing" title="安装与升级预检" wide>
        <DevicePreflightReport
            v-if="detail"
            :detail="detail"
            :name="selected?.name"
        />
    </AdminFormDialog>
</template>
<style scoped>
.devices {
    overflow-wrap: anywhere;
    min-width: 0;
}
.devices .section-head,
.devices .row-actions {
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
}
.device-heading h2 {
    margin: 0;
}
.devices-empty {
    display: flex;
    align-items: center;
    gap: 14px;
    padding: 22px;
    margin-top: 16px;
    border: 1px dashed #c8d9da;
    border-radius: 9px;
    background: #f7fbfb;
    font-size: 15px;
}
.devices-empty svg {
    flex-shrink: 0;
    color: var(--admin-accent);
}
.devices .devices-empty p,
.devices .device-heading p {
    margin: 4px 0 0;
}
.devices h3,
.devices p {
    margin: 8px 0;
    line-height: 1.6;
}
.hint,
.servers span,
small,
dt {
    font-size: 13px;
    font-weight: 400;
    color: #526977;
}
.servers,
.facts {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr));
    gap: 12px;
    margin: 18px 0;
}
.servers {
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 320px), 1fr));
}
.server-entry {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: center;
    border: 1px solid #c8dbdc;
    border-radius: 9px;
    background: #f6fafa;
}
.server-entry.is-selected {
    border-color: #0b756e;
    background: #e7f6f3;
    box-shadow: inset 0 0 0 1px #0b756e;
}
.server-entry .server {
    text-align: left;
    display: grid;
    justify-content: stretch;
    gap: 4px;
    border-color: transparent;
    background: transparent;
    white-space: normal;
    overflow-wrap: anywhere;
    padding: 12px;
}
.server-entry .server:hover {
    background: #dcefed;
}
.terminal-link {
    margin-right: 12px;
}
.facts,
.identity {
    background: #f3f8f8;
    border-radius: 10px;
    padding: 16px;
}
.identity,
.history {
    display: flex;
    flex-wrap: wrap;
    gap: 12px;
    align-items: center;
}
.facts dd {
    margin: 8px 0 0;
    font-weight: 600;
}
.notice,
[data-result="UNKNOWN"] {
    color: #93580d;
}
[data-result="PASS"] {
    color: #006449;
}
[data-result="BLOCKED"],
.danger {
    color: #aa2936;
}
small {
    display: block;
    margin-top: 5px;
}
.scroll {
    overflow-x: auto;
}
.scroll table {
    min-width: 740px;
    overflow-wrap: anywhere;
}
.scroll th,
.scroll td {
    text-align: left;
    white-space: normal;
}
.scroll button {
    white-space: nowrap;
}
.preflight-channel,
.preflight-channel label {
    display: flex;
    gap: 10px;
    align-items: center;
    flex-wrap: wrap;
}
.preflight-channel {
    margin: 12px 0 16px;
}
.preflight-channel label select {
    width: auto;
    min-width: 175px;
}
.filters {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
}
.filters > * {
    flex: 1 1 148px;
    width: 148px;
}
summary {
    cursor: pointer;
    margin: 18px 0 12px;
    font-weight: 600;
}
</style>
