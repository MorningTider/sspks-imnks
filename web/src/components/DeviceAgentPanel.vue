<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import {
    agentStatus,
    pairAgent,
    detachAgent,
    type DeviceAgent,
    type Device,
    type PairCode,
} from "../api/devices";
import { canUseAgent } from "../utils/deviceInventory";
import { confirmAdmin } from "../utils/adminConfirmation";

const props = defineProps<{ device: Device; blocked: boolean }>();
const emit = defineEmits<{
    available: [id: string, ready: boolean];
    sync: [device: Device];
    detached: [];
}>();
const agent = ref<DeviceAgent>();
const ticket = ref<PairCode>();
const problem = ref("");
const working = ref(false);
const expanded = ref(false);
const now = ref(Date.now());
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
    return ready.value ? "在线" : "等待新快照";
});
function time(value?: number | null) {
    return value
        ? new Date(value).toLocaleString("zh-CN", { hour12: false })
        : "暂无";
}
let disposed = false;
let clock: number;
let poll: number;
watch(ready, (value) => emit("available", props.device.id, value), {
    immediate: true,
});
async function run(action: () => Promise<void>) {
    if (working.value || disposed) return;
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
async function refresh() {
    const result = await agentStatus(props.device.id);
    if (disposed) return;
    agent.value = result;
    now.value = Date.now();
    if (result.paired || result.expiresAt !== ticket.value?.expiresAt)
        ticket.value = undefined;
}
function reload() {
    return run(refresh);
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
onMounted(() => {
    void reload();
    clock = window.setInterval(() => {
        now.value = Date.now();
        if (ticket.value && ticket.value.expiresAt <= now.value)
            ticket.value = undefined;
    }, 1000);
    poll = window.setInterval(() => {
        if (
            !document.hidden &&
            !props.blocked &&
            (expanded.value || agent.value?.paired)
        )
            void reload();
    }, 15000);
});
onUnmounted(() => {
    disposed = true;
    ticket.value = undefined;
    window.clearInterval(clock);
    window.clearInterval(poll);
});
</script>
<template>
    <section class="agent-panel">
        <div class="agent-row">
            <button
                class="toggle secondary"
                :aria-expanded="expanded"
                :disabled="working"
                @click="toggle"
            >
                <span aria-hidden="true">{{ expanded ? "▾" : "▸" }}</span> NAS
                Agent
            </button>
            <strong :class="{ ok: ready }">{{ state }}</strong>
            <span v-if="agent?.paired"
                >上次心跳 {{ time(agent.lastSeenAt) }}</span
            >
            <span v-else>可选 · 由 NAS 主动上报只读清单</span>
            <button
                v-if="agent?.paired"
                class="secondary"
                :disabled="blocked || working || !ready"
                @click="emit('sync', device)"
            >
                采用 Agent 快照
            </button>
        </div>
        <p v-if="problem" role="alert" class="error">{{ problem }}</p>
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
                <p v-if="pending && ticket">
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
                    >，每分钟上报。选择「采用 Agent 快照」后更新设备清单。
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
                    class="secondary"
                    :disabled="working || blocked"
                    @click="reload"
                >
                    刷新状态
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
.toggle.secondary {
    padding: 0;
    border: 0;
    background: transparent;
}
.details {
    margin-top: 12px;
    border-top: 1px solid #d5e4e5;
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
