<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from "vue";
import DeviceResourceMonitor from "../components/DeviceResourceMonitor.vue";
import DeviceAgentPanel from "../components/DeviceAgentPanel.vue";
import DevicePreflightReport from "../components/DevicePreflightReport.vue";
import DependencyAvailabilityDialog from "../components/DependencyAvailabilityDialog.vue";
import DeviceEditor from "../components/DeviceEditor.vue";
import AdminFormDialog from "../components/AdminFormDialog.vue";
import { confirmAdmin } from "../utils/adminConfirmation";
import DeviceInventoryTable from "../components/DeviceInventoryTable.vue";
import { snapshotStale, followsAgent } from "../utils/deviceInventory";
import {
    listDevices,
    getDevice,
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
    if (selected.value?.id === id) emit("openTerminal", id);
}
const devices = ref<Device[]>([]);
const selectedId = ref("");
const serverList = ref<HTMLElement>();
const detailHeading = ref<HTMLElement>();
let listScroll = 0;
function enterDetails(id: string) {
    listScroll = window.scrollY;
    void select(id);
    void nextTick(() => {
        detailHeading.value?.focus({ preventScroll: true });
        window.scrollTo(0, 0);
    });
}
async function backToList() {
    if (busy.value) return;
    const id = selectedId.value;
    error.value = "";
    await loadDetails("");
    await nextTick();
    const row = Array.from(
        serverList.value?.querySelectorAll("button") ?? [],
    ).find((button) => button.dataset.id === id);
    row?.focus({ preventScroll: true });
    window.scrollTo(0, listScroll);
}
const selected = computed(() =>
    devices.value.find((d) => d.id === selectedId.value),
);
const agentReady = ref(false);
const inventoryOpen = ref(false);
const channel = ref<InventoryChannel>("SSH");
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
const now = ref(Date.now());
const statusText = {
    NEVER: "待同步",
    ONLINE: "上次同步成功",
    OFFLINE: "连接失败",
    DISABLED: "已停用",
};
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
const snapshotError = ref("");
const updating = ref(false);
async function refreshSnapshot(id: string) {
    const original = selected.value;
    if (updating.value || busy.value || editor.value || original?.id !== id)
        return;
    updating.value = true;
    try {
        const current = await getDevice(id);
        if (
            current.id !== id ||
            selected.value !== original ||
            busy.value ||
            editor.value
        )
            return;
        replaceDevice(current);
        if (!current.snapshot) inventoryOpen.value = false;
        now.value = Date.now();
    } catch {
        if (selected.value === original)
            snapshotError.value =
                "更新设备清单失败，暂时显示上次记录。平台将在下次检查时重试。";
    } finally {
        updating.value = false;
    }
}
function replaceDevice(device: Device) {
    snapshotError.value = "";
    const index = devices.value.findIndex((d) => d.id === device.id);
    if (index >= 0) devices.value.splice(index, 1, device);
    else devices.value.push(device);
}
async function loadDetails(id: string) {
    snapshotError.value = "";
    if (id !== selectedId.value) {
        agentReady.value = false;
        const device = devices.value.find((d) => d.id === id);
        channel.value =
            !device?.credentialConfigured || followsAgent(device)
                ? "AGENT"
                : "SSH";
    }
    probe.value = undefined;
    selectedId.value = id;
    candidates.value = [];
    checks.value = [];
    if (!selected.value?.snapshot) inventoryOpen.value = false;
    if (!id) return;
    checks.value = await recentChecks(id);
    if (inventoryOpen.value && selected.value?.snapshot)
        candidates.value = await deviceCandidates(id);
}
async function refreshList() {
    devices.value = await listDevices();
    if (!selected.value) inventoryOpen.value = false;
    await loadDetails(selected.value?.id ?? "");
}
function reload() {
    return perform("读取设备", refreshList);
}
function select(id: string) {
    return perform("读取设备详情", () => loadDetails(id));
}
function openInventory(device: Device) {
    if (!device.snapshot || device.id !== selectedId.value) return;
    return perform("读取套件清单", async () => {
        inventoryOpen.value = true;
        await loadDetails(device.id);
    });
}
function edit(device?: Device) {
    editing.value = device;
    editor.value = true;
}
function saved(device: Device) {
    channel.value =
        !device.credentialConfigured || followsAgent(device) ? "AGENT" : "SSH";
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
        devices.value = devices.value.filter((row) => row.id !== device.id);
        await loadDetails("");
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
        <p v-if="error && !inventoryOpen" role="alert" class="error">
            {{ error }}
            <button v-if="!selected" class="secondary" @click="reload">
                重试
            </button>
        </p>
        <p v-if="busy && !inventoryOpen" role="status">{{ busy }}…</p>
        <template v-if="!selected">
            <div class="section-head device-heading">
                <h2>
                    服务器列表 <span>共 {{ devices.length }} 台</span>
                </h2>
                <button :disabled="!!busy" @click="edit()">添加服务器</button>
            </div>
            <div
                v-if="!devices.length && !error && !busy"
                class="devices-empty"
            >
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
                        添加服务器后，可通过 SSH 或 NAS Agent 同步套件清单。
                    </p>
                </div>
            </div>

            <div class="servers" ref="serverList" v-if="devices.length">
                <button
                    v-for="device in devices"
                    :key="device.id"
                    :data-id="device.id"
                    type="button"
                    class="server-entry secondary"
                    :disabled="!!busy"
                    @click="enterDetails(device.id)"
                >
                    <span class="device-identity">
                        <strong>{{ device.name }}</strong>
                        <span>{{ device.host }}</span>
                    </span>
                    <span
                        >{{ device.environment === "TEST" ? "测试" : "生产" }} ·
                        {{ device.groupName || "未分组" }}</span
                    >
                    <span class="device-status" :data-status="device.status">{{
                        statusText[device.status]
                    }}</span>
                    <svg
                        width="18"
                        height="18"
                        viewBox="0 0 24 24"
                        fill="none"
                        stroke="currentColor"
                        stroke-width="2"
                        aria-hidden="true"
                    >
                        <path d="m9 5 7 7-7 7" />
                    </svg>
                </button>
            </div>
        </template>
        <template v-else>
            <div class="section-head device-heading">
                <div>
                    <button
                        type="button"
                        class="return-link"
                        @click="backToList"
                        :disabled="!!busy"
                    >
                        <span aria-hidden="true">←</span> 返回服务器列表
                    </button>
                    <h2 ref="detailHeading" tabindex="-1">
                        {{ selected.name }}
                    </h2>
                    <p class="hint">
                        {{ selected.environment === "TEST" ? "测试" : "生产" }}
                        · {{ selected.groupName || "未分组" }} ·
                        {{ statusText[selected.status] }}
                    </p>
                </div>
                <div class="row-actions server-actions">
                    <button
                        v-if="selected.snapshot"
                        type="button"
                        class="secondary inventory-link"
                        :aria-label="'查看 ' + selected.name + ' 的套件清单'"
                        aria-haspopup="dialog"
                        :disabled="!!busy"
                        @click="openInventory(selected)"
                    >
                        套件清单
                        <span
                            class="installed-count"
                            :title="
                                '已安装 ' +
                                selected.snapshot.packages.length +
                                ' 个套件'
                            "
                        >
                            {{ selected.snapshot.packages.length }}
                        </span>
                    </button>
                    <button
                        type="button"
                        class="terminal-link"
                        aria-haspopup="dialog"
                        :aria-label="'打开 ' + selected.name + ' 的命令行'"
                        :disabled="!!busy"
                        @click="openTerminal(selected.id)"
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
            <div class="section-head connection-tools">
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
                        class="secondary"
                        @click="sync(selected)"
                    >
                        {{
                            followsAgent(selected)
                                ? "切换到 SSH 同步"
                                : "同步清单"
                        }}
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
                        ? "清单超过 " +
                          selected.syncMinutes +
                          " 分钟未更新时通过 SSH 补采"
                        : "SSH 手动同步"
                }}
                <template v-if="!selected.snapshot">
                    · 同步后可查看套件清单</template
                >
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
                @snapshot="refreshSnapshot"
                @sync="useAgent"
                @detached="reload"
            />
            <p v-if="snapshotError" role="status" class="notice">
                {{ snapshotError }}
            </p>
            <p role="alert" v-if="selected.error" class="error">
                {{ time(selected.lastAttemptAt) }} · {{ selected.error }}
            </p>
            <DeviceResourceMonitor
                :key="'monitor-' + selected.id"
                :device="selected"
                :pending="!!busy || updating || editor"
                :stale="!!stale"
                :failed="!!snapshotError"
                @refresh="refreshSnapshot"
            />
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
                    <template v-if="followsAgent(selected)">
                        清单采样已超过有效期。请核对 Agent
                        最近快照时间及设备是否正在验收。
                    </template>
                    <template v-else
                        >上次快照已过期或连接不可用。请同步后再判断当前状态。</template
                    >
                </p>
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
    <AdminFormDialog
        v-if="selected?.snapshot"
        v-model="inventoryOpen"
        class="inventory-dialog"
        :title="'套件清单 · ' + selected.name"
        :busy="!!busy"
        wide
    >
        <p v-if="busy" role="status">{{ busy }}…</p>
        <div v-if="error" role="alert" class="error">
            {{ error }}
            <button class="secondary" @click="openInventory(selected)">
                重新读取清单
            </button>
        </div>
        <DeviceInventoryTable
            :key="selected.id"
            :device="selected"
            :checks="checks"
            :candidates="candidates"
            :stale="!!stale"
            :agent-ready="agentReady"
            v-model:channel="channel"
            :busy="!!busy"
            @view="view"
            @analyze="analyze"
            @preflight="preflight"
        />
    </AdminFormDialog>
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
dt {
    font-size: 13px;
    font-weight: 400;
    color: #526977;
}
.servers,
.facts {
    display: grid;
    gap: 12px;
    margin-top: 18px;
}
.facts {
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr));
}
.servers .server-entry {
    display: grid;
    grid-template-columns: minmax(0, 2fr) minmax(0, 1fr) minmax(0, 1fr) auto;
    text-align: left;
    gap: 8px 18px;
    align-items: center;
    background: #fff;
    padding: 15px 18px;
    border: 1px solid var(--admin-border);
    border-radius: 9px;
    overflow-wrap: anywhere;
    white-space: normal;
}
.servers .server-entry:hover {
    background: #f1faf8;
    border-color: #8bbcb6;
}
.device-identity {
    display: grid;
    gap: 4px;
}
.device-identity strong {
    font-size: 16px;
    color: var(--admin-ink);
}
.device-status::before {
    content: "";
    display: inline-block;
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: currentColor;
    margin-right: 7px;
    vertical-align: 2px;
}
.servers .device-status[data-status="ONLINE"] {
    color: #14724d;
}
.servers .device-status[data-status="OFFLINE"] {
    color: #ad3629;
}
.devices .return-link {
    padding: 0;
    min-height: 28px;
    border: 0;
    background: transparent;
    color: var(--admin-accent);
    margin-bottom: 6px;
}
.devices .return-link:hover {
    text-decoration: underline;
}
.devices .device-heading h2 {
    display: flex;
    align-items: baseline;
    gap: 12px;
    flex-wrap: wrap;
}
.devices .device-heading h2 span {
    font-weight: 400;
}
.devices .connection-tools {
    border-top: 1px solid var(--admin-border);
    margin-top: 16px;
    padding-top: 12px;
}
.devices .connection-tools h3 {
    font-size: 16px;
}
.inventory-link .installed-count {
    border-radius: 12px;
    background: #deefec;
    color: #185950;
    padding: 1px 7px;
    font-weight: 600;
    font-size: 12px;
}
.inventory-dialog[open] {
    display: flex;
    flex-direction: column;
    gap: 12px;
    overflow-wrap: anywhere;
    overscroll-behavior: contain;
}
.inventory-dialog :deep(.dialog-header) {
    margin-bottom: 0;
}
.inventory-dialog :deep(.dialog-header button) {
    flex-shrink: 0;
}
.inventory-dialog > p,
.inventory-dialog > .error {
    margin: 0;
}
@media (max-width: 720px) {
    .servers .server-entry {
        grid-template-columns: minmax(0, 1fr) auto;
        gap: 7px;
        padding: 12px;
    }
    .servers .server-entry svg {
        grid-column: 2;
        grid-row: 1/4;
    }
    .servers .server-entry span {
        grid-column: 1;
    }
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
summary {
    cursor: pointer;
    margin: 18px 0 12px;
    font-weight: 600;
}
</style>
