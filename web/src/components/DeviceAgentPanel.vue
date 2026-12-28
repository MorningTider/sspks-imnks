<script setup lang="ts">
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import {
    agentStatus,
    checkAgent,
    pairAgent,
    detachAgent,
    setupAgent,
    manageCollector,
    type CollectorAction,
    type CollectorResult,
    type DeviceAgent,
    type Device,
    type PairCode,
} from "../api/devices";
import { requestErrorCode } from "../api/request";
import {
    canUseAgent,
    followsAgent,
    heartbeatExpired,
} from "../utils/deviceInventory";
import { confirmAdmin } from "../utils/adminConfirmation";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{ device: Device; blocked: boolean }>();
const emit = defineEmits<{
    available: [id: string, ready: boolean];
    sync: [device: Device];
    detached: [];
    snapshot: [id: string];
}>();
const agent = ref<DeviceAgent>();
const ticket = ref<PairCode>();
const problem = ref("");
const working = ref(false);
const expanded = ref(false);
const operation = ref<"setup" | CollectorAction>();
const setupOpen = computed(() => !!operation.value);
const setupPassword = ref("");
const productionConfirmed = ref(false);
const collectorResult = ref<CollectorResult>();
const updateAvailable = computed(
    () => collectorResult.value?.state === "UPDATE_AVAILABLE",
);
const collectorFailure = ref("");
const collectorLabels = {
    CURRENT: "已是平台当前版本，未修改文件",
    UPDATE_AVAILABLE: "有可用更新",
    UPDATED: "采集脚本已升级",
};
const setupFailure = ref("");
const setupErrorCode = ref<string>();
const repairEmpty = ref(false);
const canRepairEmpty = computed(
    () =>
        operation.value === "setup" &&
        agent.value?.paired === false &&
        (setupErrorCode.value === "0100048" ||
            setupErrorCode.value === "0100049"),
);
const checking = ref(false);
const checked = ref(false);
const notice = ref("");
const now = ref(Date.now());
const trusted = computed(
    () =>
        props.device.credentialConfigured &&
        !!props.device.username &&
        !!props.device.fingerprint,
);
const following = computed(() => followsAgent(props.device));
const staleHeartbeat = computed(() => heartbeatExpired(agent.value, now.value));
const canSetup = computed(
    () =>
        !!agent.value &&
        !agent.value.online &&
        !problem.value &&
        props.device.enabled &&
        trusted.value,
);
const online = computed(
    () =>
        agent.value?.paired &&
        agent.value.online &&
        !staleHeartbeat.value &&
        !problem.value &&
        props.device.enabled,
);
const canSubmit = computed(
    () =>
        setupOpen.value &&
        !!setupPassword.value &&
        !props.blocked &&
        !working.value &&
        (operation.value === "setup"
            ? canSetup.value
            : online.value &&
              trusted.value &&
              (props.device.environment !== "PRODUCTION" ||
                  productionConfirmed.value)),
);
const dialogTitle = computed(() => {
    if (operation.value === "check") return "检查采集脚本版本";
    if (operation.value === "upgrade") return "一键升级采集脚本";
    return agent.value?.paired ? "重新启动 NAS Agent" : "一键配置 NAS Agent";
});
const submitLabel = computed(() => {
    if (operation.value === "check")
        return working.value ? "正在检查版本…" : "确认检查版本";
    if (operation.value === "upgrade")
        return working.value ? "正在核对脚本并等待新快照…" : "确认升级采集脚本";
    if (working.value && !checking.value) return "正在连接并等待新快照…";
    if (agent.value?.paired) return "确认重新启动";
    return canRepairEmpty.value && repairEmpty.value
        ? "收紧空目录权限并启动"
        : "确认配置并启动";
});
const ready = computed(
    () =>
        props.device.enabled &&
        !problem.value &&
        canUseAgent(
            agent.value,
            Math.max(
                props.device.lastSyncAt ?? 0,
                props.device.lastAttemptAt ?? 0,
            ),
            now.value,
        ),
);
const pending = computed(() => (agent.value?.expiresAt ?? 0) > now.value);
const endpoint =
    location.protocol === "https:" ? location.origin : "https://平台域名";
const command = computed(
    () =>
        "python3 sspks_agent.py pair --url " +
        endpoint +
        " --device " +
        props.device.id,
);
const state = computed(() => {
    if (problem.value) return "状态未确认";
    if (!agent.value) return "读取中";
    if (!agent.value.paired) return pending.value ? "等待配对" : "未配对";
    if (!agent.value.online) return "离线";
    if (staleHeartbeat.value) return "心跳状态待刷新";
    return ready.value ? "在线" : "在线 · 等待新快照";
});
function time(value?: number | null) {
    return value
        ? new Date(value).toLocaleString("zh-CN", { hour12: false })
        : "暂无";
}
let disposed = false;
let clock: number;
const interval = useRefreshInterval("nas-agent");
watch(ready, (value) => emit("available", props.device.id, value), {
    immediate: true,
});
// 监控刷新会替换设备对象。只有连接目标变化才使采集脚本授权失效。
const targetFields = [
    "id",
    "enabled",
    "environment",
    "username",
    "host",
    "port",
    "fingerprint",
    "credentialConfigured",
    "authType",
] as const;
watch(
    () => props.device,
    (current, previous) => {
        notice.value = "";
        const changed = targetFields.some(
            (key) => current[key] !== previous[key],
        );
        if (changed || operation.value === "setup") closeSetup();
        if (changed) clearCollector();
    },
    { flush: "sync" },
);
async function run(action: () => Promise<void>) {
    if (working.value || disposed || setupOpen.value) return;
    working.value = true;
    try {
        await action();
        problem.value = "";
    } catch (e) {
        if (!disposed)
            problem.value =
                e instanceof Error ? e.message : "无法读取 Agent 连接状态";
    } finally {
        working.value = false;
    }
}
function setStatus(result: DeviceAgent) {
    if (disposed) return;
    if (
        result.paired !== agent.value?.paired ||
        result.online !== agent.value?.online
    )
        notice.value = "";
    if (
        result.paired !== agent.value?.paired ||
        result.pairedAt !== agent.value?.pairedAt
    )
        clearCollector();
    agent.value = result;
    now.value = Date.now();
    problem.value = "";
    if (result.paired || result.expiresAt !== ticket.value?.expiresAt)
        ticket.value = undefined;
}
async function refresh() {
    const device = props.device;
    const result = await agentStatus(device.id);
    if (disposed || props.device !== device) return;
    setStatus(result);
    checkInventory();
}
const newer = computed(
    () => (agent.value?.snapshotAt ?? 0) > (props.device.lastSyncAt ?? 0),
);
function checkInventory() {
    // 只读平台已采用的清单。页面轮询不切换设备来源，也不触发 SSH 采集。
    if (
        !props.blocked &&
        following.value &&
        agent.value &&
        (!agent.value.paired || newer.value)
    ) {
        emit("snapshot", props.device.id);
    }
}
// 首次读取预检记录可能比 Agent 状态慢。页面就绪时补读已到达的清单。
watch(
    () => props.blocked,
    (blocked) => {
        if (!blocked) checkInventory();
    },
);
function reload() {
    if (!working.value && !setupOpen.value) notice.value = "";
    return run(refresh);
}
function openSetup() {
    if (disposed || working.value || props.blocked || !canSetup.value) return;
    notice.value = "";
    operation.value = "setup";
}
function openCollector(action: CollectorAction) {
    if (
        disposed ||
        working.value ||
        props.blocked ||
        setupOpen.value ||
        !online.value ||
        !trusted.value
    )
        return;
    notice.value = "";
    operation.value = action;
}
function closeSetup() {
    operation.value = undefined;
    setupPassword.value = "";
    productionConfirmed.value = false;
    resetSetupFeedback();
}
function resetSetupFeedback() {
    setupFailure.value = "";
    setupErrorCode.value = undefined;
    repairEmpty.value = false;
    checked.value = false;
}
async function checkEnvironment() {
    if (
        operation.value !== "setup" ||
        !canSetup.value ||
        props.blocked ||
        working.value ||
        disposed
    )
        return;
    const target = props.device;
    resetSetupFeedback();
    working.value = true;
    checking.value = true;
    try {
        await checkAgent(target.id);
        if (!disposed && setupOpen.value && props.device === target)
            checked.value = true;
    } catch (error) {
        if (disposed || !setupOpen.value || props.device !== target) return;
        setupErrorCode.value = requestErrorCode(error);
        setupFailure.value =
            error instanceof Error && !(error instanceof TypeError)
                ? error.message
                : "未能检查 NAS 环境，请检查连接后重试。";
    } finally {
        checking.value = false;
        working.value = false;
    }
}
// 响应丢失时 NAS 上可能已启动，仅查询状态，不重发写入请求。
async function checkAfterFailure(
    target: Device,
    reason: string,
    errorCode?: string,
) {
    const wasPaired = agent.value?.paired;
    const current = await agentStatus(target.id).catch(() => null);
    if (disposed || !setupOpen.value || props.device !== target) return;
    if (!current) {
        closeSetup();
        problem.value = "无法确认配置结果，请先刷新状态，再决定是否重试。";
        return;
    }
    setStatus(current);
    if (current.online || current.paired !== wasPaired) {
        closeSetup();
        notice.value = current.online
            ? "未收到配置确认。Agent 已在线，请核对状态后采用快照。"
            : "配对状态已变更。" + reason;
        return;
    }
    setupFailure.value = reason;
    setupErrorCode.value = errorCode;
}
function clearCollector() {
    collectorResult.value = undefined;
    collectorFailure.value = "";
}
async function confirmCollector(action: CollectorAction, password: string) {
    collectorFailure.value = "";
    const target = props.device;
    let result: CollectorResult | undefined;
    let failure = "";
    try {
        result = await manageCollector(
            target,
            action,
            password,
            productionConfirmed.value,
        );
    } catch (error) {
        failure =
            error instanceof Error &&
            !(error instanceof TypeError) &&
            !(error instanceof SyntaxError) &&
            !error.message.includes(password)
                ? error.message
                : action === "upgrade"
                  ? "无法确认升级结果，请先点击「检查版本」核对采集脚本。"
                  : "未能检查采集脚本版本，请检查连接后重试。";
    }
    if (disposed || operation.value !== action) return;
    // 仅重读 Agent 状态。在线或快照更新都不能代替升级接口的明确确认。
    const current = await agentStatus(target.id).catch(() => null);
    if (disposed || operation.value !== action) return;
    closeSetup();
    collectorResult.value = result;
    if (current) {
        setStatus(current);
        checkInventory();
    } else problem.value = "无法读取 Agent 连接状态，请点击「刷新状态」。";
    collectorFailure.value = failure;
}
async function confirmSetup() {
    if (!operation.value || !canSubmit.value || disposed) return;
    const repair = canRepairEmpty.value && repairEmpty.value;
    const password = setupPassword.value;
    setupPassword.value = "";
    resetSetupFeedback();
    working.value = true;
    try {
        if (operation.value === "setup") await configureAgent(password, repair);
        else await confirmCollector(operation.value, password);
    } finally {
        working.value = false;
    }
}
async function configureAgent(password: string, repair: boolean) {
    const target = props.device;
    try {
        const status = await setupAgent(target, password, repair);
        if (disposed || props.device !== target) return;
        setStatus(status);
        closeSetup();
        expanded.value = false;
        if (ready.value && !props.blocked) emit("sync", target);
        else notice.value = "配置已完成。快照可用后请选择「采用 Agent 快照」。";
    } catch (error) {
        if (disposed || props.device !== target) return;
        const reason =
            error instanceof Error &&
            !(error instanceof TypeError) &&
            !error.message.includes(password)
                ? error.message
                : "无法确认配置结果，请检查 NAS 上的启动状态后重试。";
        await checkAfterFailure(target, reason, requestErrorCode(error));
    }
}
function toggle() {
    expanded.value = !expanded.value;
    if (expanded.value) void reload();
    else ticket.value = undefined;
}
async function pair() {
    if (
        pending.value &&
        !(await confirmAdmin({
            title: "重新生成配对码",
            message:
                "先前签发给 " +
                props.device.name +
                " 的未使用配对码将立即失效。",
            confirmLabel: "重新生成",
        }))
    )
        return;
    await run(async () => {
        ticket.value = undefined;
        const result = await pairAgent(props.device.id);
        if (disposed) return;
        now.value = Date.now();
        ticket.value = result;
        if (agent.value) agent.value.expiresAt = result.expiresAt;
    });
}
async function unlink() {
    if (
        !(await confirmAdmin({
            title: "撤销 Agent 授权",
            message:
                "停止接收 " +
                props.device.name +
                " 的 Agent 上报。配对码和令牌立即失效，SSH 配置不变。如果当前清单来自 Agent，设备验收地址和渠道订阅也会撤销。",
            confirmLabel: "确认撤销",
        }))
    )
        return;
    await run(async () => {
        await detachAgent(props.device.id);
        if (disposed) return;
        agent.value = undefined;
        ticket.value = undefined;
        emit("detached");
        await refresh();
    });
}
function pollStatus() {
    if (
        !document.hidden &&
        !props.blocked &&
        !setupOpen.value &&
        (expanded.value ||
            agent.value?.paired ||
            following.value ||
            problem.value)
    )
        return run(refresh);
}
onMounted(() => {
    void reload();
    clock = window.setInterval(() => {
        now.value = Date.now();
        if (ticket.value && ticket.value.expiresAt <= now.value)
            ticket.value = undefined;
    }, 1000);
});
usePolling(interval, pollStatus);
onUnmounted(() => {
    disposed = true;
    closeSetup();
    ticket.value = undefined;
    window.clearInterval(clock);
});
</script>
<template>
    <section class="agent-panel">
        <div class="agent-row summary">
            <button
                class="toggle secondary"
                :aria-expanded="expanded"
                :disabled="working"
                @click="toggle"
            >
                <span aria-hidden="true">{{ expanded ? "▾" : "▸" }}</span> NAS
                Agent
                <span class="toggle-label">{{
                    agent?.paired ? "详情" : "手动配对"
                }}</span>
            </button>
            <strong :class="{ ok: ready }">{{ state }}</strong>
            <span v-if="agent?.paired"
                >上次心跳 {{ time(agent.lastSeenAt) }}</span
            >
            <span v-else>可选 · NAS 每分钟上报只读清单</span>
            <span
                v-if="following && agent?.paired && !problem && !staleHeartbeat"
                >{{
                    !agent.online
                        ? "自动同步中断"
                        : !ready
                          ? "等待有效清单"
                          : newer
                            ? "新快照待同步"
                            : "清单自动同步"
                }}</span
            >
            <div class="agent-row actions">
                <RefreshInterval v-model="interval" />
                <button
                    class="secondary"
                    :disabled="working || blocked"
                    :aria-busy="working && !setupOpen"
                    @click="reload"
                >
                    刷新状态
                </button>
                <button
                    v-if="canSetup"
                    :disabled="blocked || working"
                    @click="openSetup"
                >
                    {{ agent?.paired ? "重新启动" : "一键配置" }}
                </button>
                <button
                    v-else-if="agent?.paired && !following"
                    :disabled="blocked || working || !ready"
                    @click="emit('sync', device)"
                >
                    采用 Agent 快照
                </button>
            </div>
        </div>
        <p v-if="problem" role="alert" class="error">{{ problem }}</p>
        <p v-else-if="notice" role="status">{{ notice }}</p>
        <p v-else-if="agent?.paired && !agent.online">
            <template v-if="canSetup"
                >仅一键配置的 Agent 可在此重新启动。</template
            >手动配对的 Agent 请在 NAS 上启动。
        </p>
        <p v-else-if="agent && !agent.paired && device.enabled && !canSetup">
            配置 SSH 并信任主机指纹后可一键配置，也可展开「手动配对」。
        </p>
        <div v-if="online" class="agent-row collector">
            <strong>采集脚本</strong>
            <template v-if="trusted">
                <span v-if="collectorResult" role="status">
                    {{ collectorLabels[collectorResult.state] }}
                    <template v-if="collectorResult.state === 'UPDATED'">
                        · 新快照 {{ time(collectorResult.snapshotAt) }}
                    </template>
                </span>
                <span v-else>适用于平台部署的 Agent</span>
                <div class="agent-row actions">
                    <button
                        class="secondary"
                        :disabled="blocked || working"
                        aria-haspopup="dialog"
                        @click="openCollector('check')"
                    >
                        检查版本
                    </button>
                    <button
                        v-if="!collectorResult || updateAvailable"
                        :class="{ secondary: !updateAvailable }"
                        :disabled="blocked || working"
                        aria-haspopup="dialog"
                        @click="openCollector('upgrade')"
                    >
                        一键升级采集脚本
                    </button>
                </div>
            </template>
            <span v-else
                >在平台配置 SSH 并信任主机指纹后，可检查或升级受管脚本。</span
            >
        </div>
        <p v-if="collectorFailure" class="error" role="alert">
            {{ collectorFailure }}
        </p>
        <details v-if="collectorResult">
            <summary>平台采集脚本 SHA-256</summary>
            <code class="line">{{ collectorResult.sha256 }}</code>
        </details>
        <div v-if="expanded" class="details">
            <p>
                设备 ID <code>{{ device.id }}</code>
            </p>
            <template v-if="agent?.paired">
                <p>
                    最近快照 {{ time(agent.snapshotAt) }} · 已报告能力
                    {{ agent.capabilities.join("、") || "暂无" }}
                </p>
                <p>
                    配对 {{ time(agent.pairedAt) }} · 最近轮换
                    {{ time(agent.rotatedAt) }}
                </p>
                <p v-if="following">
                    平台自动采用更新的完整快照。心跳不延长清单有效期，验收占用设备时暂停自动更新。同步
                    SSH 清单后切回 SSH 来源。
                </p>
                <p v-if="!ready">
                    仅可采用在线、三分钟内且不早于当前设备清单的快照。请检查上报进程并等待新快照。
                </p>
                <p>
                    在 NAS 上执行
                    <code>python3 sspks_agent.py rotate</code> 可轮换令牌。Agent
                    不接受命令或安装任务。
                </p>
            </template>
            <template v-else-if="agent">
                <p>
                    在 NAS 上将发行包中的 sspks_agent.py 和 inventory.sh
                    放在同一目录。核对平台的 HTTPS
                    地址，执行以下命令，再按提示输入配对码。
                </p>
                <code class="line">{{ command }}</code>
                <p v-if="pending && ticket && !setupOpen">
                    一次性配对码
                    <code class="pair-secret">{{ ticket.code }}</code>
                </p>
                <p v-if="pending">
                    有效至
                    {{
                        time(agent.expiresAt)
                    }}。收起后不再显示，请勿写入命令或日志。
                </p>
                <p>
                    配对完成后执行
                    <code>python3 sspks_agent.py run</code
                    >，每分钟上报。首次采用后，平台自动更新设备清单。
                </p>
            </template>
            <div class="agent-row">
                <button
                    v-if="agent && !agent.paired"
                    :disabled="working || blocked || !device.enabled"
                    @click="pair"
                >
                    {{ pending ? "重新生成配对码" : "生成配对码" }}
                </button>
                <button
                    v-if="agent?.paired || pending"
                    class="secondary danger"
                    :disabled="working || blocked"
                    @click="unlink"
                >
                    {{ agent?.paired ? "解除配对" : "撤销配对码" }}
                </button>
            </div>
        </div>
        <AdminFormDialog
            v-if="setupOpen"
            :model-value="setupOpen"
            @update:model-value="closeSetup"
            compact
            :busy="working"
            :title="dialogTitle"
        >
            <form class="setup" @submit.prevent="confirmSetup">
                <div
                    class="target"
                    :class="{ production: device.environment === 'PRODUCTION' }"
                >
                    <strong
                        >{{
                            device.environment === "PRODUCTION"
                                ? "生产"
                                : "测试"
                        }}
                        · {{ device.name }}</strong
                    >
                    <code
                        >{{ device.username }}@{{ device.host }} ·
                        {{ device.port }}</code
                    >
                    <code v-if="operation !== 'setup'"
                        >SSH 指纹 {{ device.fingerprint }}</code
                    >
                </div>
                <template v-if="operation !== 'setup'">
                    <p>
                        平台通过已信任的 SSH 连接核对
                        <code>~/.sspks-agent/{{ device.id }}/inventory.sh</code
                        >。
                        <template v-if="operation === 'check'">
                            只比较脚本版本，不写入文件。
                        </template>
                        <template v-else>
                            版本不同时才替换采集脚本并验证新快照。保留原有配对和清单来源。
                        </template>
                    </p>
                    <p v-if="!online" class="error" role="alert">
                        请先关闭弹窗并刷新 Agent 状态，确认在线后重试。
                    </p>
                    <label
                        v-if="device.environment === 'PRODUCTION'"
                        class="repair"
                    >
                        <input
                            type="checkbox"
                            v-model="productionConfirmed"
                            required
                            :disabled="working || blocked"
                        />
                        <span
                            >我已核对目标，确认在此生产设备上{{
                                operation === "check"
                                    ? "检查版本"
                                    : "升级采集脚本"
                            }}。</span
                        >
                    </label>
                </template>
                <template v-else>
                    <p v-if="agent?.paired">
                        通过已信任的 SSH 连接重新启动
                        <code>~/.sspks-agent/{{ device.id }}/</code>
                        中的 Agent。手动配对的客户端请在 NAS 上启动。
                    </p>
                    <p v-else>
                        通过已信任的 SSH 连接将 Agent 写入该账号的
                        <code>~/.sspks-agent/{{ device.id }}/</code>
                        并启动。新建的 Agent 目录自动设为 0700。NAS
                        重启后，可在此点击「重新启动」。
                        <strong v-if="pending">未使用的配对码将失效。</strong>
                    </p>
                    <p>
                        Agent
                        以普通用户身份每分钟上报只读清单，不安装套件、不提权。启动成功后将采用新快照。
                    </p>
                    <div class="agent-row">
                        <button
                            class="secondary"
                            type="button"
                            :disabled="working || blocked || !canSetup"
                            @click="checkEnvironment"
                        >
                            {{ checking ? "检查中…" : "检查安装环境" }}
                        </button>
                        <span v-if="checked" role="status"
                            >Python 和目录权限检查通过，未写入文件。</span
                        >
                        <span v-else
                            >仅检查 Python 和目录权限，不会配对或启动。</span
                        >
                    </div>
                    <p v-if="setupFailure" class="error" role="alert">
                        {{ setupFailure }}
                    </p>
                    <label v-if="canRepairEmpty" class="repair">
                        <input
                            v-model="repairEmpty"
                            type="checkbox"
                            :disabled="working || blocked"
                        />
                        <span>
                            允许将属于此 SSH 账号的空 Agent 目录权限收紧至
                            0700，仅该账号可访问。
                            不修改家目录、符号链接或已有文件。
                        </span>
                    </label>
                </template>
                <label>
                    当前工作台管理员密码
                    <input
                        v-model="setupPassword"
                        type="password"
                        required
                        autofocus
                        autocomplete="current-password"
                        :disabled="working"
                    />
                </label>
                <button type="submit" :disabled="!canSubmit">
                    {{ submitLabel }}
                </button>
            </form>
        </AdminFormDialog>
    </section>
</template>
<style scoped>
.agent-panel {
    border: 1px solid #d5e4e5;
    border-radius: 10px;
    padding: 12px 16px;
    margin: 14px 0;
    min-width: 0;
    overflow-wrap: anywhere;
    color: #395563;
    font-size: 14px;
    line-height: 1.65;
}
.agent-row {
    display: flex;
    align-items: center;
    gap: 8px 14px;
    flex-wrap: wrap;
}
.agent-row button {
    min-height: 32px;
}
.summary {
    gap: 6px 12px;
}
.actions {
    margin-left: auto;
    gap: 8px;
}
.toggle-label {
    font-weight: normal;
    margin-left: 6px;
}
.setup {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 14px;
    line-height: 1.6;
    overflow-wrap: anywhere;
}
.setup p {
    margin: 0;
}
.setup label {
    display: grid;
    gap: 6px;
}
.setup .repair {
    grid-template-columns: auto 1fr;
    align-items: baseline;
    cursor: pointer;
}
.target {
    display: grid;
    gap: 4px;
    border-radius: 8px;
    padding: 10px 14px;
    background: #e7f5f3;
    color: #115a54;
}
.target.production {
    background: #fff2df;
    color: #884408;
}
.toggle.secondary {
    padding: 0;
    border: 0;
    background: transparent;
}
.collector,
.details {
    margin-top: 12px;
    border-top: 1px solid #d5e4e5;
}
.collector {
    padding-top: 12px;
}
.details p {
    margin: 10px 0;
}
.line,
.pair-secret {
    padding: 8px 12px;
    border-radius: 6px;
    background: #f0f6f7;
    display: block;
    overflow-wrap: anywhere;
    user-select: all;
}
.pair-secret {
    font-weight: 600;
    color: #134745;
}
.ok {
    color: #006449;
}
.danger {
    color: #a93131;
}
</style>
