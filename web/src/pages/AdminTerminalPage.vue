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
    type TerminalTarget,
} from "../api/deviceTerminal";

const props = defineProps<{ initialDeviceId: string; member?: boolean }>();
const emit = defineEmits<{ back: [] }>();
const scope = props.member ? "member" : "admin";
// 组件按设备 ID 重建，登录、交互与断开始终指向打开时的设备。
const deviceId = props.initialDeviceId;
const selected = ref<
    TerminalTarget & { enabled?: boolean; credentialConfigured?: boolean }
>();
const blocked = computed(() => {
    const device = selected.value;
    if (!device) return "设备不可用。";
    if (props.member)
        return device.environment === "TEST" && device.fingerprint
            ? ""
            : "当前设备未获测试机命令行授权。";
    if (!device.enabled) return "设备已停用，请关闭窗口并在设备详情中启用。";
    if (!device.credentialConfigured || !device.username)
        return "尚未配置 SSH 连接，请关闭窗口并编辑设备账号和凭证。";
    if (!device.fingerprint)
        return "尚未信任 SSH 主机指纹，请在设备详情中检测主机并核对指纹。";
    return "";
});
const production = computed(() => selected.value?.environment === "PRODUCTION");
const confirmed = ref("");
const password = ref("");
const connecting = ref(false);
const needsAddress = computed(
    () => production.value && confirmed.value !== selected.value?.host,
);
const hostMismatch = computed(
    () =>
        needsAddress.value && !selected.value?.host.startsWith(confirmed.value),
);
const authorizationHint = computed(() => {
    if (connecting.value) return "正在连接 SSH…";
    if (hostMismatch.value)
        return "主机地址不匹配，请按上方提示填写，不带端口。";
    if (!password.value)
        return "请填写本人登录 SSPKS 的密码。SSH 使用已保存的群晖凭证。";
    if (needsAddress.value) return "请完整输入上方的主机地址，不带端口。";
    return "";
});
const connected = computed(() => !!sessionId.value);
const sessionId = ref("");
const host = ref("");
const error = ref("");
const dialog = ref<HTMLDialogElement>();
const passwordInput = ref<HTMLInputElement>();
const maximized = ref(false);
const endpoint = computed(() => {
    const device = selected.value;
    if (!device) return "";
    const address = host.value || device.host;
    const user = device.username ? device.username + "@" : "";
    const destination =
        address.includes(":") && !address.startsWith("[")
            ? "[" + address + "]"
            : address;
    return user + destination + ":" + device.port;
});
const output = ref<HTMLElement>();
let fit: FitAddon | undefined;
let terminal: Terminal | undefined;
let observer: ResizeObserver | undefined;
let timer: number | undefined;
let pending = "";
let disposed = false;
let transferring = false;
function message(e: unknown) {
    return e instanceof Error ? e.message : "SSH 连接出现错误";
}
async function reload() {
    if (connecting.value || connected.value) return;
    connecting.value = true;
    reset();
    selected.value = undefined;
    error.value = "";
    try {
        const choices = props.member
            ? terminalTargets(await myDevices())
            : await listDevices();
        if (disposed) return;
        selected.value = choices.find((d) => d.id === deviceId);
    } catch (e) {
        error.value = message(e);
    } finally {
        connecting.value = false;
        await nextTick();
        passwordInput.value?.focus();
    }
}
function reset() {
    clearTimeout(timer);
    observer?.disconnect();
    terminal?.dispose();
    observer = undefined;
    fit = undefined;
    maximized.value = false;
    terminal = undefined;
    transferring = false;
    pending = "";
    sessionId.value = "";
    host.value = "";
    password.value = "";
    confirmed.value = "";
}
async function disconnect() {
    const id = sessionId.value;
    reset();
    if (!id) return;
    try {
        await closeTerminal(deviceId, id, scope);
    } catch (e) {
        if (props.member && authorizationDenied(e)) selected.value = undefined;
        error.value = message(e);
    }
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
        const target = choices.find((d) => d.id === deviceId);
        if (
            current &&
            (!target ||
                target.host !== current.host ||
                target.port !== current.port ||
                target.username !== current.username ||
                target.fingerprint !== current.fingerprint)
        ) {
            reset();
            selected.value = undefined;
            error.value = "设备授权或连接信息已变化，请重新选择测试机。";
        }
    } catch (e) {
        if (authorizationDenied(e) && !connected.value && !connecting.value) {
            reset();
            selected.value = undefined;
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
            deviceId,
            id,
            Math.min(600, terminal.cols),
            Math.min(300, terminal.rows),
            input,
            scope,
        );
        if (id !== sessionId.value) return;
        if (!chunk) throw new Error("终端会话已结束");
        if (chunk.ended) {
            // 远端已结束会话，清除终端，不再调用关闭接口。
            reset();
            back();
            return;
        }
        if (chunk.output)
            terminal.write(
                Uint8Array.from(atob(chunk.output), (c) => c.charCodeAt(0)),
            );
        timer = window.setTimeout(transfer, pending || chunk.output ? 15 : 350);
    } catch (e) {
        if (id !== sessionId.value) return;
        // 服务端撤权时可能已销毁会话。重新读取授权后才能再次选择目标。
        if (props.member) selected.value = undefined;
        error.value = message(e);
        await disconnect();
    } finally {
        if (id === sessionId.value) transferring = false;
    }
}
async function connect() {
    const device = selected.value;
    if (
        !device ||
        blocked.value ||
        !password.value ||
        connecting.value ||
        connected.value
    )
        return;
    const approved = production.value && confirmed.value === device.host;
    if (production.value && !approved) return;
    connecting.value = true;
    error.value = "";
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
        if (disposed) return;
        if (!output.value) throw new Error("无法打开终端窗口，请重试。");
        terminal = new Terminal({
            cursorBlink: true,
            scrollback: 1500,
            theme: {
                background: "#090e13",
                foreground: "#e4ebef",
                cursor: "#76ddc8",
            },
            fontSize: 14,
            allowProposedApi: false,
        });
        fit = new FitAddon();
        terminal.loadAddon(fit);
        terminal.open(output.value);
        fit.fit();
        observer = new ResizeObserver(fitTerminal);
        observer.observe(output.value);
        terminal.onData(enqueue);
        terminal.focus();
        void transfer();
    } catch (e) {
        error.value = message(e);
        if (props.member && authorizationDenied(e)) selected.value = undefined;
        if (sessionId.value) await disconnect();
    } finally {
        connecting.value = false;
        await nextTick();
        passwordInput.value?.focus();
    }
}
function fitTerminal() {
    if (output.value?.clientWidth && output.value.clientHeight) fit?.fit();
}
async function toggleMaximize() {
    if (!connected.value) return;
    maximized.value = !maximized.value;
    await nextTick();
    fitTerminal();
    terminal?.focus();
}
function cancel() {
    // 活动终端中的 Esc 由 SSH 应用接收，禁止浏览器同时关闭对话框。
    if (!connected.value) back();
}
function back() {
    if (disposed) return;
    disposed = true;
    void disconnect();
    dialog.value?.close();
    emit("back");
}
onMounted(() => {
    dialog.value?.showModal();
    window.addEventListener("pagehide", back);
    void reload();
});
onBeforeUnmount(() => {
    disposed = true;
    window.removeEventListener("pagehide", back);
    void disconnect();
    dialog.value?.close();
});
</script>
<template>
    <dialog
        ref="dialog"
        class="shell-page"
        :class="{ connected, maximized }"
        aria-labelledby="terminal-title"
        @cancel.prevent="cancel"
    >
        <header class="shell-bar">
            <svg viewBox="0 0 24 24" aria-hidden="true" class="symbol">
                <rect x="2" y="4" width="20" height="16" rx="3" />
                <path d="m7 9 3 3-3 3m6 0h4" />
            </svg>
            <h2 id="terminal-title">
                {{ connected ? "SSH 终端" : "登录命令行" }}
            </h2>
            <span v-if="connected" role="status" class="online">已连接</span>
            <div class="toolbar">
                <template v-if="connected">
                    <button class="secondary" type="button" @click="interrupt">
                        中断 Ctrl+C
                    </button>
                    <button
                        class="secondary disconnect"
                        type="button"
                        @click="back"
                    >
                        断开连接
                    </button>
                    <button
                        class="secondary icon"
                        type="button"
                        :aria-label="maximized ? '还原' : '最大化'"
                        :title="maximized ? '还原' : '最大化'"
                        @click="toggleMaximize"
                    >
                        <svg viewBox="0 0 24 24" aria-hidden="true">
                            <template v-if="maximized">
                                <path d="M8 7V4h12v12h-3" />
                                <rect
                                    x="4"
                                    y="8"
                                    width="12"
                                    height="12"
                                    rx="1"
                                />
                            </template>
                            <rect
                                v-else
                                x="4"
                                y="4"
                                width="16"
                                height="16"
                                rx="1"
                            />
                        </svg>
                    </button>
                </template>
                <button
                    type="button"
                    class="secondary icon close"
                    aria-label="关闭"
                    :title="connected ? '断开并关闭' : '关闭'"
                    @click="back"
                >
                    <svg viewBox="0 0 24 24" aria-hidden="true">
                        <path d="m5 5 14 14M19 5 5 19" />
                    </svg>
                </button>
            </div>
        </header>
        <div class="target" v-if="selected">
            <span class="environment" :class="{ production }">{{
                production ? "生产" : "测试"
            }}</span>
            <strong>{{ selected.name }}</strong>
            <code>{{ endpoint }}</code>
        </div>
        <p role="alert" v-if="error" class="error">{{ error }}</p>
        <template v-if="connected">
            <div ref="output" class="console" aria-label="SSH 终端"></div>
            <footer>
                <span
                    >点击终端，输入 <code>pwd</code> 并回车查看当前目录，输入
                    <code>exit</code> 并回车退出。</span
                >
                <span>离开页面或 10 分钟无输入将断开</span>
            </footer>
        </template>
        <div v-else class="login-panel">
            <p v-if="connecting && !selected" role="status">正在核对设备…</p>
            <template v-else-if="!selected || blocked">
                <p v-if="selected" role="status">{{ blocked }}</p>
                <p v-else-if="!error">
                    {{
                        member
                            ? "该测试机已移除或未获命令行授权，请返回我的设备。"
                            : "该设备已移除或不可用，请返回服务器列表。"
                    }}
                </p>
                <button type="button" class="secondary" @click="reload">
                    重新核对设备
                </button>
            </template>
            <form v-else @submit.prevent="connect">
                <p class="fingerprint">
                    SSH 指纹 <code>{{ selected.fingerprint }}</code>
                </p>
                <p>命令以该 SSH 账号的权限在群晖上执行，可能修改系统。</p>
                <label
                    >{{ member ? "本人工作台密码" : "当前工作台管理员密码" }}
                    <input
                        ref="passwordInput"
                        required
                        type="password"
                        autocomplete="current-password"
                        placeholder="SSPKS 登录密码"
                        aria-describedby="terminal-authorization"
                        v-model="password"
                        :disabled="connecting"
                    />
                </label>
                <label v-if="production"
                    >输入 {{ selected.host }} 授权本次生产操作
                    <input
                        required
                        v-model.trim="confirmed"
                        autocomplete="off"
                        autocapitalize="none"
                        spellcheck="false"
                        placeholder="仅填写主机地址，不带端口"
                        aria-describedby="terminal-authorization"
                        :aria-invalid="hostMismatch || undefined"
                        :disabled="connecting"
                    />
                </label>
                <p
                    id="terminal-authorization"
                    :class="{ mismatch: hostMismatch }"
                    role="status"
                >
                    {{ authorizationHint }}
                </p>
                <button
                    type="submit"
                    :disabled="connecting || !password || needsAddress"
                >
                    授权并连接
                </button>
            </form>
        </div>
    </dialog>
</template>
<style scoped>
.shell-page {
    width: min(31rem, calc(100vw - 24px));
    max-width: none;
    max-height: calc(100dvh - 24px);
    padding: 0;
    border: 1px solid #d2e0e1;
    border-radius: 14px;
    background: white;
    color: var(--admin-ink);
    box-shadow: 0 22px 75px #071d2e47;
    overflow-wrap: anywhere;
    overscroll-behavior: contain;
}
.shell-page::backdrop {
    background: rgb(9 30 40 / 52%);
}
.shell-bar,
.toolbar,
.target,
footer {
    display: flex;
    align-items: center;
    gap: 10px;
}
.shell-bar {
    padding: 14px 16px 14px 22px;
    flex-wrap: wrap;
}
h2 {
    margin: 0;
    font-size: 18px;
}
svg {
    width: 17px;
    height: 17px;
    stroke: currentColor;
    fill: none;
    stroke-width: 1.8;
    stroke-linecap: round;
    stroke-linejoin: round;
}
.symbol {
    color: var(--admin-accent);
    width: 22px;
    height: 22px;
}
.toolbar {
    margin-left: auto;
    gap: 5px;
    flex-wrap: wrap;
}
.toolbar .secondary.icon {
    padding: 0;
    width: 36px;
    background: transparent;
    border-color: transparent;
}
.toolbar .secondary.icon:hover {
    background: #e8f2f1;
}
.target {
    flex-wrap: wrap;
    padding: 12px 14px;
    gap: 6px 9px;
    margin: 0 22px;
    border-radius: 8px;
    background: #f0f6f6;
    font-size: 14px;
}
.environment {
    background: #d2ece7;
    color: #0e5e52;
    padding: 3px 7px;
    border-radius: 5px;
    font-size: 12px;
    font-weight: 650;
}
.production {
    background: #ffe9ca;
    color: #843d07;
}
.target code {
    flex-basis: 100%;
    font-size: 13px;
}
.login-panel {
    padding: 14px 22px 22px;
}
.login-panel p {
    line-height: 1.6;
    font-size: 13px;
    color: #516974;
    margin: 0 0 12px;
}
.login-panel .fingerprint {
    font-size: 12px;
}
label {
    display: grid;
    gap: 6px;
    margin-top: 16px;
    font-size: 14px;
    font-weight: 600;
}
.login-panel label input {
    font-weight: 400;
}
#terminal-authorization {
    min-height: 1.6em;
    margin-top: 8px;
}
.login-panel p.mismatch {
    color: #aa2936;
}
.login-panel button {
    width: 100%;
}
.error {
    margin: 12px 22px 0;
}
.shell-page.connected[open] {
    display: flex;
    flex-direction: column;
    width: min(1180px, 94vw);
    height: min(850px, 88dvh);
    max-height: none;
    overflow: hidden;
    background: #090e13;
    color: #eff6f9;
    border-color: #334350;
}
.shell-page.connected.maximized[open] {
    width: 100vw;
    height: 100dvh;
    border: 0;
    border-radius: 0;
}
.connected .shell-bar {
    background: #16212c;
    padding: 9px 14px;
    gap: 8px;
}
.connected h2 {
    font-size: 15px;
}
.connected .symbol,
.online {
    color: #77dbc2;
}
.online {
    font-size: 12px;
}
.online::before {
    content: "";
    display: inline-block;
    width: 7px;
    height: 7px;
    margin: 0 6px 1px 4px;
    background: currentColor;
    border-radius: 50%;
}
.connected .target {
    margin: 0;
    padding: 8px 14px;
    background: #111b25;
    border-radius: 0;
    border-bottom: 1px solid #24303c;
    font-size: 13px;
}
.connected .target code {
    flex-basis: auto;
    color: #b0c7d2;
}
.connected .toolbar .secondary {
    border-color: #405360;
    background: transparent;
    color: #d9e8f1;
    padding: 6px 10px;
}
.connected .toolbar .icon {
    border-color: transparent;
    padding: 0;
}
.connected .toolbar .secondary:hover {
    background: #2a3c4d;
}
.connected .toolbar :is(.close, .disconnect):hover {
    background: #862c36;
    color: white;
}
.console {
    flex: 1 1 auto;
    min-height: 0;
    background: #090e13;
    padding: 10px 12px;
    overflow: hidden;
    overflow-wrap: normal;
}
.console :deep(textarea.xterm-helper-textarea) {
    min-height: 0;
    border: none;
    padding: 0;
}
footer {
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 3px;
    color: #adc4d0;
    background: #121d26;
    padding: 8px 14px;
    font-size: 12px;
    line-height: 1.5;
}
footer code {
    color: #cee9e5;
}
@media (max-width: 560px) {
    .shell-page.connected[open] {
        width: calc(100vw - 12px);
        height: calc(100dvh - 12px);
    }
    .connected .shell-bar {
        padding: 8px;
    }
    .connected .toolbar {
        width: 100%;
    }
    .connected .toolbar .disconnect {
        margin-right: auto;
    }
    .connected .toolbar .secondary {
        padding: 5px 7px;
    }
    .connected .target {
        padding: 7px 10px;
    }
}
@media (max-height: 430px) {
    footer {
        display: none;
    }
}
</style>
