<script setup lang="ts">
import { computed, nextTick, onMounted, onBeforeUnmount, ref } from "vue";
import { Terminal } from "@xterm/xterm";
import { FitAddon } from "@xterm/addon-fit";
import "@xterm/xterm/css/xterm.css";
import { listDevices } from "../api/devices";
import { myDevices } from "../api/memberSpace";
import { terminalTargets, watchAccess } from "../utils/memberSpace";
import { authorizationDenied } from "../api/request";
import {
    openTerminal,
    exchangeTerminal,
    closeTerminal,
    terminalHistory,
    revokeTerminal,
    type TerminalAudit,
    type TerminalTarget,
} from "../api/deviceTerminal";
import { confirmAdmin } from "../utils/adminConfirmation";

const props = defineProps<{ initialDeviceId: string; member?: boolean }>();
const scope = props.member ? "member" : "admin";
const devices = ref<
    (TerminalTarget & { enabled?: boolean; credentialConfigured?: boolean })[]
>([]);
const selectedId = ref("");
const selected = computed(() =>
    devices.value.find((d) => d.id === selectedId.value),
);
const eligible = computed(
    () =>
        !!selected.value?.fingerprint &&
        (props.member
            ? selected.value.environment === "TEST"
            : selected.value.enabled && selected.value.credentialConfigured),
);
const production = computed(() => selected.value?.environment === "PRODUCTION");
const confirmed = ref("");
const password = ref("");
const connected = computed(() => !!sessionId.value);
const sessionId = ref("");
const host = ref("");
const connecting = ref(false);
const error = ref("");
const notice = ref("");
const output = ref<HTMLElement>();
const history = ref<TerminalAudit[]>([]);
const historyError = ref("");
const statuses: Record<string, string> = {
    OPEN: "连接中",
    CLOSED: "已断开",
    EXPIRED: "会话超时",
    REVOKED: "授权已撤销",
    LOGOUT: "已退出登录",
    FAILED: "连接失败",
    INTERRUPTED: "服务中断",
    EXITED: "远程会话结束",
    DENIED: "未获授权",
    BUSY: "设备已有会话",
};
let terminal: Terminal | undefined;
let observer: ResizeObserver | undefined;
let timer: number | undefined;
let pending = "";
let disposed = false;
let transferring = false;
function message(e: unknown) {
    return e instanceof Error ? e.message : "SSH 连接出现错误";
}
async function refreshHistory() {
    if (props.member) return;
    const id = selectedId.value;
    historyError.value = "";
    if (!id) return;
    try {
        const result = await terminalHistory(id);
        if (id === selectedId.value) history.value = result ?? [];
    } catch (e) {
        if (id === selectedId.value) historyError.value = message(e);
    }
}
function selectDevice() {
    reset();
    error.value = "";
    notice.value = "";
    password.value = "";
    confirmed.value = "";
    history.value = [];
    void refreshHistory();
}
async function reload() {
    connecting.value = true;
    reset();
    if (props.member) {
        devices.value = [];
        password.value = "";
    }
    try {
        devices.value = props.member
            ? terminalTargets(await myDevices())
            : await listDevices();
        const requested = selectedId.value || props.initialDeviceId;
        selectedId.value =
            devices.value.find((d) => d.id === requested)?.id ??
            (props.member && requested ? "" : (devices.value[0]?.id ?? ""));
        selectDevice();
    } catch (e) {
        error.value = message(e);
    } finally {
        connecting.value = false;
    }
}
function reset() {
    clearTimeout(timer);
    observer?.disconnect();
    terminal?.dispose();
    observer = undefined;
    terminal = undefined;
    transferring = false;
    pending = "";
    sessionId.value = "";
    host.value = "";
}
async function disconnect() {
    const id = sessionId.value,
        device = selectedId.value;
    reset();
    if (!id) return;
    try {
        await closeTerminal(device, id, scope);
        notice.value = "已断开";
    } catch (e) {
        if (props.member && authorizationDenied(e)) devices.value = [];
        error.value = message(e);
    }
    if (!disposed) void refreshHistory();
}
async function checkAccess() {
    if (!props.member || connected.value || connecting.value || disposed)
        return;
    const current = selected.value;
    try {
        const choices = terminalTargets(await myDevices());
        if (
            connected.value ||
            connecting.value ||
            disposed ||
            current !== selected.value
        )
            return;
        const target = choices.find((d) => d.id === selectedId.value);
        if (
            current &&
            (!target ||
                target.host !== current.host ||
                target.port !== current.port ||
                target.username !== current.username ||
                target.fingerprint !== current.fingerprint)
        ) {
            reset();
            password.value = "";
            selectedId.value = "";
            error.value = "设备授权或连接信息已变化，请重新选择测试机。";
        }
        devices.value = choices;
    } catch (e) {
        if (authorizationDenied(e) && !connected.value && !connecting.value) {
            reset();
            devices.value = [];
            password.value = "";
            error.value = message(e);
        }
    }
}
if (props.member) watchAccess(checkAccess);
function enqueue(input: string) {
    if (!sessionId.value) return;
    if (pending.length + input.length > 65536) {
        error.value = "输入内容过长，已忽略本次输入。";
        return;
    }
    pending += input;
    if (!transferring) {
        clearTimeout(timer);
        void transfer();
    }
}
function interrupt() {
    enqueue("\x03");
    terminal?.focus();
}
async function transfer() {
    const id = sessionId.value;
    if (!id || !terminal || transferring) return;
    transferring = true;
    let end = 8192;
    if (pending.length > end && /[\uD800-\uDBFF]/.test(pending.charAt(end - 1)))
        end--;
    const input = pending.slice(0, end);
    pending = pending.slice(end);
    try {
        const chunk = await exchangeTerminal(
            selectedId.value,
            id,
            Math.min(600, terminal.cols),
            Math.min(300, terminal.rows),
            input,
            scope,
        );
        if (id !== sessionId.value) return;
        if (!chunk) throw new Error("终端会话已结束");
        if (chunk.output)
            terminal.write(
                Uint8Array.from(atob(chunk.output), (c) => c.charCodeAt(0)),
            );
        if (chunk.ended) {
            sessionId.value = "";
            pending = "";
            terminal.options.disableStdin = true;
            notice.value = "远程会话已结束，重新连接前可查看最后的输出。";
            void refreshHistory();
        } else
            timer = window.setTimeout(
                transfer,
                pending || chunk.output ? 15 : 350,
            );
    } catch (e) {
        if (id !== sessionId.value) return;
        // 服务端撤权时可能已销毁会话。重新读取授权后才能再次选择目标。
        if (props.member) devices.value = [];
        error.value = message(e);
        void disconnect();
    } finally {
        if (id === sessionId.value) transferring = false;
    }
}
async function connect() {
    const device = selected.value;
    if (!device || !eligible.value || connecting.value || connected.value)
        return;
    const approved = production.value && confirmed.value === device.host;
    if (production.value && !approved) return;
    connecting.value = true;
    error.value = "";
    notice.value = "";
    reset();
    try {
        const opening = openTerminal(device, password.value, approved, scope);
        password.value = "";
        confirmed.value = "";
        const connection = await opening;
        if (!connection) throw new Error("未能取得终端连接");
        if (disposed) {
            await closeTerminal(device.id, connection.id, scope);
            return;
        }
        host.value = connection.host;
        sessionId.value = connection.id;
        await nextTick();
        if (!output.value || disposed) return;
        terminal = new Terminal({
            cursorBlink: true,
            scrollback: 1500,
            theme: { background: "#10232b", foreground: "#e8f6f4" },
            fontSize: 14,
            allowProposedApi: false,
        });
        const fit = new FitAddon();
        terminal.loadAddon(fit);
        terminal.open(output.value);
        fit.fit();
        observer = new ResizeObserver(() => {
            if (terminal && output.value?.clientWidth) fit.fit();
        });
        observer.observe(output.value);
        terminal.onData(enqueue);
        terminal.focus();
        void transfer();
    } catch (e) {
        error.value = message(e);
        if (props.member && authorizationDenied(e)) devices.value = [];
        if (sessionId.value) await disconnect();
    } finally {
        connecting.value = false;
        if (!disposed) void refreshHistory();
    }
}
async function revoke(record: TerminalAudit) {
    if (props.member) return;
    const id = selectedId.value;
    if (
        !(await confirmAdmin({
            title: "终止交互会话",
            message:
                "将断开 " +
                record.actor +
                " 到 " +
                record.target +
                " 的连接。已经执行的命令不会回滚。",
            confirmLabel: "终止会话",
        }))
    )
        return;
    try {
        await revokeTerminal(id, record.id);
        if (id === selectedId.value) {
            reset();
            notice.value = "已撤销本次授权";
        }
        await refreshHistory();
    } catch (e) {
        historyError.value = message(e);
    }
}
function date(value: number) {
    return new Date(value).toLocaleString("zh-CN", { hour12: false });
}
function leave() {
    void disconnect();
}
onMounted(() => {
    window.addEventListener("pagehide", leave);
    void reload();
});
onBeforeUnmount(() => {
    disposed = true;
    window.removeEventListener("pagehide", leave);
    leave();
});
</script>
<template>
    <section class="card shell-page">
        <div class="section-head">
            <label
                >目标设备
                <select
                    v-model="selectedId"
                    :disabled="connected || connecting"
                    @change="selectDevice"
                >
                    <option v-if="member && !selectedId" value="">
                        选择已授权设备
                    </option>
                    <option v-for="d in devices" :key="d.id" :value="d.id">
                        {{ d.name }} ·
                        {{ d.environment === "PRODUCTION" ? "生产" : "测试" }}
                    </option>
                </select>
            </label>
            <button
                class="secondary"
                :disabled="connected || connecting"
                @click="reload"
            >
                刷新设备
            </button>
        </div>
        <p role="alert" v-if="error" class="error">{{ error }}</p>
        <p role="status" v-if="notice">{{ notice }}</p>
        <p v-if="!selected && !connecting && !error">
            {{
                member
                    ? "当前没有选中的授权设备。仅可连接管理员授权的测试机。"
                    : "请先在「群晖服务器」添加设备并核对指纹。"
            }}
        </p>
        <template v-if="selected">
            <div class="target" :class="{ production }">
                <strong
                    >{{ production ? "生产" : "测试" }} · {{ selected.name }} ·
                    {{ selected.username ? selected.username + "@" : ""
                    }}{{ host || selected.host }} · {{ selected.port }}</strong
                >
                <span role="status">{{
                    connected ? "已连接" : connecting ? "连接中…" : "未连接"
                }}</span>
            </div>
            <p v-if="!eligible">请先启用设备、配置凭证并信任主机指纹。</p>
            <form v-else-if="!connected" @submit.prevent="connect">
                <p>
                    Shell
                    可以按远端账号权限修改系统。每次连接需单独授权。离开页面、退出登录或连续
                    10 分钟没有输入会断开连接。
                </p>
                <p class="fingerprint">SSH 指纹 {{ selected.fingerprint }}</p>
                <div class="authorize">
                    <label
                        >{{ member ? "本人工作台密码" : "当前工作台管理员密码"
                        }}<input
                            required
                            type="password"
                            autocomplete="current-password"
                            v-model="password"
                            :disabled="connecting"
                    /></label>
                    <label v-if="production"
                        >输入 {{ selected.host }} 授权本次生产操作<input
                            required
                            v-model.trim="confirmed"
                            autocomplete="off"
                            :disabled="connecting"
                    /></label>
                    <button
                        :disabled="
                            connecting ||
                            !password ||
                            (production && confirmed !== selected.host)
                        "
                    >
                        授权并连接
                    </button>
                </div>
            </form>
            <div v-if="connected" class="row-actions">
                <button class="secondary" @click="interrupt">
                    中断 Ctrl+C
                </button>
                <button @click="disconnect">断开连接</button>
            </div>
            <div
                ref="output"
                v-show="connected || host"
                class="console"
                aria-label="SSH 终端"
            ></div>
            <template v-if="!member">
                <div class="section-head">
                    <h3>最近会话</h3>
                    <button class="secondary" @click="refreshHistory">
                        刷新记录
                    </button>
                </div>
                <p role="alert" v-if="historyError" class="error">
                    {{ historyError }}
                </p>
                <p v-else-if="!history.length">尚无会话记录。</p>
                <div v-else class="records">
                    <table>
                        <thead>
                            <tr>
                                <th>操作人</th>
                                <th>目标</th>
                                <th>开始时间</th>
                                <th>结束时间</th>
                                <th>结果</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="record in history" :key="record.id">
                                <td>{{ record.actor }}</td>
                                <td>
                                    {{
                                        record.environment === "PRODUCTION"
                                            ? "生产"
                                            : "测试"
                                    }}
                                    · {{ record.target }}
                                </td>
                                <td>{{ date(record.startedAt) }}</td>
                                <td>
                                    {{
                                        record.endedAt
                                            ? date(record.endedAt)
                                            : "—"
                                    }}
                                </td>
                                <td>
                                    {{
                                        statuses[record.outcome] ||
                                        record.outcome
                                    }}
                                    <button
                                        v-if="!record.endedAt"
                                        class="secondary"
                                        @click="revoke(record)"
                                    >
                                        撤销授权
                                    </button>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </template>
        </template>
    </section>
</template>
<style scoped>
.shell-page {
    min-width: 0;
    overflow-wrap: anywhere;
}
.target,
.authorize {
    display: flex;
    align-items: end;
    justify-content: space-between;
    gap: 12px;
    flex-wrap: wrap;
}
.target {
    align-items: center;
    background: #e2f4ed;
    color: #115e52;
    border-radius: 9px;
    margin: 16px 0;
    padding: 14px;
}
.production {
    background: #fff2df;
    color: #814607;
}
.fingerprint {
    color: #546872;
    font-size: 13px;
}
.authorize label {
    flex: 1 1 230px;
    min-width: 0;
}
.console {
    height: clamp(320px, 52vh, 720px);
    margin: 15px 0 0;
    border-radius: 9px;
    background: #10232b;
    padding: 14px;
    overflow: hidden;
    overflow-wrap: normal;
}
.console :deep(textarea.xterm-helper-textarea) {
    min-height: 0;
    border: none;
    padding: 0;
}
.section-head {
    margin-top: 20px;
}
.records {
    overflow-x: auto;
}
.records table {
    min-width: 640px;
}
</style>
