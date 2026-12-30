<script setup lang="ts">
import {
    computed,
    nextTick,
    onMounted,
    onBeforeUnmount,
    watch,
    ref,
} from "vue";
import { Terminal } from "@xterm/xterm";
import { FitAddon } from "@xterm/addon-fit";
import "@xterm/xterm/css/xterm.css";
import TerminalTools from "../components/TerminalTools.vue";
import { terminalInputLimit } from "../utils/terminalPaste";
import { listDevices } from "../api/devices";
import { myDevices } from "../api/memberSpace";
import { terminalTargets, watchAccess } from "../utils/memberSpace";
import { authorizationDenied } from "../api/request";
import {
    openTerminal,
    exchangeTerminal,
    closeTerminal,
    prepareTerminalClose,
    type TerminalTarget,
} from "../api/deviceTerminal";

const props = defineProps<{ initialDeviceId: string; member?: boolean }>();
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
    if (!device.enabled) return "设备已停用，请返回工作台，在设备详情中启用。";
    if (!device.credentialConfigured || !device.username)
        return "尚未配置 SSH 连接，请返回工作台，编辑设备账号和凭证。";
    if (!device.fingerprint)
        return "尚未信任 SSH 主机指纹，请在设备详情中检测主机并核对指纹。";
    return "";
});
const production = computed(() => selected.value?.environment === "PRODUCTION");
const confirmed = ref("");
const password = ref("");
const connecting = ref(false);
const closing = ref(false);
const exiting = ref(false);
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
const panel = ref<HTMLElement>();
const canFullscreen = ref(false);
const fullscreen = ref(false);
const passwordInput = ref<HTMLInputElement>();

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
const tools = ref<InstanceType<typeof TerminalTools>>();
const output = ref<HTMLElement>();
let fit: FitAddon | undefined;
let terminal: Terminal | undefined;
let observer: ResizeObserver | undefined;
let timer: number | undefined;
let pending = "";
let closeOnLeave: Awaited<ReturnType<typeof prepareTerminalClose>> | undefined;
let disposed = false;
let transferring = false;
function message(e: unknown) {
    return e instanceof Error ? e.message : "SSH 连接出现错误";
}
async function reload() {
    if (disposed || exiting.value || connecting.value || connected.value)
        return;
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
    tools.value?.detach();
    terminal?.dispose();
    observer = undefined;
    fit = undefined;
    closeOnLeave = undefined;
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
    const close = closeOnLeave;
    reset();
    if (!id) return;
    closing.value = true;
    try {
        if (close) await close();
        else await closeTerminal(deviceId, id, scope);
    } catch (e) {
        if (authorizationDenied(e)) selected.value = undefined;
        error.value = message(e);
    } finally {
        closing.value = false;
    }
}
function closeTab() {
    window.close();
    // 直接打开链接或浏览器禁止关页时，替换终端地址，避免后退又回到授权表单。
    if (!window.closed) window.location.replace("./#admin");
}
async function endConnection(remoteEnded = false) {
    if (!connected.value) return;
    exiting.value = true;
    selected.value = undefined;
    error.value = "";
    // 远端正常退出时服务端已结束会话，无需再次发送关闭请求。
    if (remoteEnded) reset();
    else await disconnect();
    if (!disposed && !error.value) closeTab();
}
async function checkAccess() {
    if (
        !props.member ||
        connected.value ||
        connecting.value ||
        exiting.value ||
        disposed
    )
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
        if (
            authorizationDenied(e) &&
            !connected.value &&
            !connecting.value &&
            !exiting.value &&
            !disposed
        ) {
            reset();
            selected.value = undefined;
            error.value = message(e);
        }
    }
}
if (props.member) watchAccess(checkAccess);
function enqueue(input: string) {
    if (!sessionId.value) return;
    if (pending.length + input.length > terminalInputLimit) {
        error.value = "输入内容过长，已忽略本次输入。";
        return;
    }
    pending += input;
    if (!transferring) {
        clearTimeout(timer);
        void transfer();
    }
}
// 在 xterm 处理右击前保留选区。普通左键继续用于选择文本。
function guardRightClick(event: MouseEvent) {
    if (
        event.button === 2 ||
        (event.button === 0 && event.ctrlKey && /Mac/.test(navigator.platform))
    ) {
        event.stopPropagation();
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
            await endConnection(true);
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
        if (props.member || authorizationDenied(e)) selected.value = undefined;
        error.value = message(e);
        await disconnect();
    } finally {
        if (id === sessionId.value) transferring = false;
    }
}
async function connect() {
    const device = selected.value;
    if (
        disposed ||
        !device ||
        blocked.value ||
        !password.value ||
        closing.value ||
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
        const close = await prepareTerminalClose(
            deviceId,
            connection.id,
            scope,
        );
        if (disposed || sessionId.value !== connection.id) return;
        closeOnLeave = close;
        await nextTick();
        if (disposed || sessionId.value !== connection.id) return;
        if (!output.value) throw new Error("无法打开终端窗口，请重试。");
        terminal = new Terminal({
            cursorBlink: true,
            scrollback: 1500,
            theme: {
                background: "#090e13",
                foreground: "#e4ebef",
                cursor: "#76ddc8",
                selectionBackground: "#27655f",
                selectionInactiveBackground: "#274550",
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
        tools.value?.attach(terminal);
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
function syncFullscreen() {
    fullscreen.value = !!document.fullscreenElement;
    fitTerminal();
    if (
        !panel.value?.querySelector(
            'dialog[open], [role="search"]:focus-within',
        )
    )
        terminal?.focus();
}
async function toggleFullscreen() {
    if (!connected.value) return;
    try {
        if (document.fullscreenElement) await document.exitFullscreen();
        else await panel.value?.requestFullscreen();
    } catch {
        error.value = "当前浏览器无法切换全屏，终端连接不受影响。";
    }
}
function leavePage() {
    if (disposed) return;
    disposed = true;
    void disconnect();
}
function restorePage(event: PageTransitionEvent) {
    // 浏览器从前进后退缓存恢复时，重新核对工作台身份和设备权限。
    if (event.persisted) window.location.reload();
}
let originalTitle = "";
function updateTitle() {
    if (exiting.value) {
        document.title = "SSH 终端";
        return;
    }
    const name = selected.value?.name;
    document.title =
        (name ? name + " · " : "") +
        (connected.value ? "SSH 终端" : "登录命令行");
}
onMounted(() => {
    originalTitle = document.title;
    watch([selected, connected, exiting], updateTitle, { immediate: true });
    canFullscreen.value = !!document.fullscreenEnabled;
    document.addEventListener("fullscreenchange", syncFullscreen);
    window.addEventListener("pagehide", leavePage);
    window.addEventListener("pageshow", restorePage);
    void reload();
});
onBeforeUnmount(() => {
    document.removeEventListener("fullscreenchange", syncFullscreen);
    window.removeEventListener("pagehide", leavePage);
    window.removeEventListener("pageshow", restorePage);
    document.title = originalTitle;
    leavePage();
});
</script>
<template>
    <div class="admin-shell terminal-tab" :class="{ active: connected }">
        <section v-if="exiting" class="shell-page exit-panel">
            <template v-if="error">
                <p role="alert">无法确认 SSH 会话是否已结束。{{ error }}</p>
                <button type="button" class="secondary" @click="closeTab">
                    关闭标签页
                </button>
            </template>
            <p v-else role="status">正在退出 SSH 终端…</p>
        </section>
        <section
            v-else
            ref="panel"
            :key="connected ? 'console' : 'login'"
            class="shell-page"
            :class="{ connected }"
            aria-labelledby="terminal-title"
        >
            <header class="shell-bar">
                <svg viewBox="0 0 24 24" aria-hidden="true" class="symbol">
                    <rect x="2" y="4" width="20" height="16" rx="3" />
                    <path d="m7 9 3 3-3 3m6 0h4" />
                </svg>
                <h2 id="terminal-title">
                    {{ connected ? "SSH 终端" : "登录命令行" }}
                </h2>
                <span v-if="connected" role="status" class="online"
                    >已连接</span
                >
                <TerminalTools
                    v-if="connected"
                    ref="tools"
                    :target="selected?.name || endpoint"
                    :can-fullscreen="canFullscreen"
                    :fullscreen="fullscreen"
                    @interrupt="interrupt"
                    @fullscreen="toggleFullscreen"
                    @disconnect="endConnection()"
                    @fit="fitTerminal"
                />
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
                <div
                    ref="output"
                    class="console"
                    aria-label="SSH 终端"
                    @contextmenu.capture.prevent.stop="
                        tools?.contextMenu($event)
                    "
                    @mousedown.capture="guardRightClick"
                    @mouseup.capture="guardRightClick"
                    @paste.capture.prevent.stop="tools?.nativePaste($event)"
                    @keydown.capture="tools?.shortcut($event)"
                ></div>
                <footer>
                    <span
                        >右键可复制、粘贴或查找。输入
                        <code>pwd</code> 查看当前目录，<code>exit</code>
                        退出。</span
                    >
                    <span
                        >切换标签页可继续操作工作台。关闭或刷新本页，或 10
                        分钟无输入，连接将断开。</span
                    >
                </footer>
            </template>
            <div v-else-if="closing" class="login-panel">
                <p role="status">正在断开 SSH 连接…</p>
            </div>
            <div v-else class="login-panel">
                <p v-if="connecting && !selected" role="status">
                    正在核对设备…
                </p>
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
                        >{{
                            member ? "本人工作台密码" : "当前工作台管理员密码"
                        }}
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
        </section>
    </div>
</template>
<style scoped>
.terminal-tab {
    display: flex;
    min-height: 100dvh;
    padding: 16px;
}
.terminal-tab.active {
    padding: 0;
    background: #090e13;
}
.shell-page {
    margin: auto;
    width: min(31rem, 100%);
    max-width: none;
    min-width: 0;
    padding: 0;
    border: 1px solid #d2e0e1;
    border-radius: 14px;
    background: white;
    color: var(--admin-ink);
    box-shadow: 0 8px 28px #163e4112;
    overflow-wrap: anywhere;
    overscroll-behavior: contain;
}
.shell-bar,
.target,
footer {
    display: flex;
    align-items: center;
    gap: 10px;
}
.shell-bar {
    justify-content: flex-start;
    margin: 0;
    padding: 20px 22px;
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
.exit-panel {
    padding: 22px;
}
.exit-panel p {
    margin: 0;
}
.exit-panel [role="alert"] {
    color: #aa2936;
    margin-bottom: 14px;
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
.shell-page.connected {
    display: flex;
    flex-direction: column;
    width: 100%;
    height: 100dvh;
    overflow: hidden;
    background: #090e13;
    color: #eff6f9;
    border: 0;
    border-radius: 0;
    box-shadow: none;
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
    min-width: 0;
    color: #b0c7d2;
}
.console {
    flex: 1 1 auto;
    min-height: 0;
    background: #090e13;
    overflow: hidden;
    overflow-wrap: normal;
}
/* FitAddon 只扣除 xterm 自身的内边距，确保最后一行和右侧滚动条可达。 */
.console :deep(.xterm) {
    padding: 10px 12px;
}
.console :deep(.xterm-viewport) {
    background: #090e13;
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
    .connected .shell-bar {
        padding: 8px;
    }
    .connected .target {
        padding: 7px 10px;
    }
    .connected footer span:first-child {
        display: none;
    }
    .login-panel input {
        font-size: 16px;
    }
}
@media (max-height: 430px) {
    footer {
        display: none;
    }
}
</style>
