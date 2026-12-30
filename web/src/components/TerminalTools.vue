<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref } from "vue";
import type { Terminal } from "@xterm/xterm";
import { SearchAddon } from "@xterm/addon-search";
import ContextActionMenu, { type ContextAction } from "./ContextActionMenu.vue";
import TerminalPasteDialog from "./TerminalPasteDialog.vue";
import TerminalIcon from "./TerminalIcon.vue";
import { planTerminalPaste, type TerminalPaste } from "../utils/terminalPaste";

defineProps<{ canFullscreen: boolean; fullscreen: boolean; target: string }>();
const emit = defineEmits<{
    fit: [];
    interrupt: [];
    fullscreen: [];
    disconnect: [];
}>();
const mac =
    typeof navigator !== "undefined" &&
    /Mac|iPad|iPhone/.test(navigator.platform);
const modifier = mac ? "⌘" : "Ctrl+Shift+";
const fontSize = ref(14);
const selection = ref(false);
const more = ref<HTMLButtonElement>();
const trigger = ref<HTMLElement>();
const menu = ref<{ x: number; y: number }>();
const searchInput = ref<HTMLInputElement>();
const finding = ref(false);
const query = ref("");
const missing = ref(false);
const feedback = ref("");
const preview = ref<Extract<TerminalPaste, { text: string }>>();
let feedbackTimer: number | undefined;
let term: Terminal | undefined;
let reading = false;
const search = new SearchAddon();

function attach(instance: Terminal) {
    term = instance;
    instance.loadAddon(search);
    instance.onSelectionChange(() => {
        selection.value = instance.hasSelection();
    });
}
function detach() {
    term = undefined;
    clearTimeout(feedbackTimer);
    preview.value = undefined;
}
onBeforeUnmount(detach);

function notify(text: string) {
    clearTimeout(feedbackTimer);
    feedback.value = text;
    feedbackTimer = window.setTimeout(() => {
        feedback.value = "";
    }, 3200);
}

function paste(text: string) {
    if (!term || preview.value) return;
    feedback.value = "";
    const plan = planTerminalPaste(text);
    if ("error" in plan) return notify(plan.error);
    if (plan.confirm) preview.value = plan;
    else term.paste(plan.text);
}
function nativePaste(event: ClipboardEvent) {
    paste(event.clipboardData?.getData("text/plain") ?? "");
}
async function finishPaste(approved: boolean) {
    const plan = preview.value;
    preview.value = undefined;
    if (approved && plan) term?.paste(plan.text);
    await nextTick();
    term?.focus();
}
async function readClipboard() {
    const current = term;
    if (!current || reading) return;
    reading = true;
    try {
        const text = await navigator.clipboard.readText();
        if (term === current) paste(text);
    } catch {
        if (term === current)
            notify(
                "浏览器未允许读取剪贴板，请在终端按 " + modifier + "V 粘贴。",
            );
    } finally {
        reading = false;
    }
}
async function copySelection() {
    const text = term?.getSelection();
    if (!text) return;
    try {
        await navigator.clipboard.writeText(text);
        if (term) notify("已复制选中内容");
    } catch {
        if (term) notify("浏览器未允许写入剪贴板，请用系统复制快捷键。");
    }
}

function find(previous = false, incremental = false) {
    if (!term) return;
    if (!query.value) {
        term.clearSelection();
        missing.value = false;
        return;
    }
    missing.value = !(previous
        ? search.findPrevious(query.value)
        : search.findNext(query.value, { incremental }));
    // 查找循环到同一处时，xterm 可能只通知清空选区，需读取最终选中状态。
    selection.value = term.hasSelection();
}
function searchKey(event: KeyboardEvent) {
    if (event.isComposing) return;
    if (event.key === "Escape") closeFind();
    else if (event.key === "Enter" && event.target === searchInput.value)
        find(event.shiftKey);
    else return;
    event.preventDefault();
    event.stopPropagation();
}
async function openFind() {
    const text = term?.getSelection();
    if (text && text.length <= 256 && !/[\r\n]/.test(text)) query.value = text;
    finding.value = true;
    await nextTick();
    // 展开查找栏会减少终端行数。先完成尺寸调整，避免异步重排清除查找选区。
    emit("fit");
    searchInput.value?.focus();
    searchInput.value?.select();
    if (query.value) find(false, true);
}
function closeFind() {
    finding.value = false;
    missing.value = false;
    term?.clearSelection();
    term?.focus();
}

const primary = computed(
    () =>
        [
            {
                id: "copy",
                title: "复制",
                disabled: !selection.value,
                shortcut: modifier + "C",
            },
            { id: "paste", title: "粘贴", shortcut: modifier + "V" },
            { id: "find", title: "查找", shortcut: modifier + "F" },
            { id: "clear", title: "清屏" },
            { id: "bottom", title: "回到底部" },
        ] as const,
);
const sizes = computed(() => [
    {
        id: "down",
        title: "减小字号",
        label: "A−",
        disabled: fontSize.value <= 10,
    },
    {
        id: "reset",
        title: "恢复默认字号",
        label: fontSize.value + "px",
        disabled: fontSize.value === 14,
    },
    {
        id: "up",
        title: "增大字号",
        label: "A+",
        disabled: fontSize.value >= 24,
    },
]);
const actions = computed<ContextAction[]>(() => [
    ...primary.value.slice(0, 2),
    { id: "all", title: "全选" },
    ...primary.value.slice(2),
    ...sizes.value.map((option) => ({
        ...option,
        shortcut: option.id === "reset" ? "14px" : option.label,
    })),
]);
function dismiss(restore: boolean) {
    menu.value = undefined;
    if (restore) (trigger.value ?? term)?.focus();
    trigger.value = undefined;
}
function toggleMore() {
    if (menu.value && trigger.value) return dismiss(true);
    const rect = more.value!.getBoundingClientRect();
    trigger.value = more.value;
    menu.value = { x: rect.left, y: rect.bottom + 4 };
}
function contextMenu(event: MouseEvent) {
    selection.value = !!term?.hasSelection();
    trigger.value = undefined;
    menu.value = { x: event.clientX, y: event.clientY };
}
function action(id: string) {
    dismiss(false);
    if (!term) return;
    term.focus();
    switch (id) {
        case "copy":
            void copySelection();
            break;
        case "paste":
            void readClipboard();
            break;
        case "all":
            term.selectAll();
            break;
        case "find":
            void openFind();
            break;
        case "clear":
            closeFind();
            term.clear();
            notify("已清屏，保留当前行");
            break;
        case "bottom":
            term.scrollToBottom();
            break;
        case "down":
        case "up":
        case "reset":
            fontSize.value =
                id === "reset" ? 14 : fontSize.value + (id === "up" ? 1 : -1);
            term.options.fontSize = fontSize.value;
            emit("fit");
            break;
    }
}
function shortcut(event: KeyboardEvent) {
    if (event.isComposing || event.altKey) return;
    const key = event.key.toLowerCase();
    const shifted = event.ctrlKey && event.shiftKey && !event.metaKey;
    if (
        key === "f" &&
        (shifted || (event.metaKey && !event.ctrlKey && !event.shiftKey))
    )
        action("find");
    else if (key === "c" && shifted) action("copy");
    else if (key === "contextmenu" || (key === "f10" && event.shiftKey)) {
        const rect = term?.textarea?.getBoundingClientRect();
        menu.value = { x: rect?.left ?? 12, y: rect?.bottom ?? 80 };
    } else return;
    event.preventDefault();
    event.stopPropagation();
}
defineExpose({ attach, detach, nativePaste, contextMenu, shortcut });
</script>

<template>
    <div class="terminal-tools" role="group" aria-label="终端操作">
        <button
            v-for="tool in primary"
            :key="tool.id"
            class="secondary tool"
            :class="tool.id"
            type="button"
            :disabled="'disabled' in tool && tool.disabled"
            :aria-label="tool.title"
            :title="
                tool.id === 'clear'
                    ? '清屏，仅清除本地显示'
                    : 'shortcut' in tool
                      ? tool.title + '  ' + tool.shortcut
                      : tool.title
            "
            @click="action(tool.id)"
        >
            <TerminalIcon :name="tool.id" /><span>{{ tool.title }}</span>
        </button>
        <div class="sizes" role="group" aria-label="终端字号">
            <button
                v-for="s in sizes"
                :key="s.id"
                type="button"
                class="secondary"
                :disabled="s.disabled"
                :aria-label="s.title"
                :title="s.title"
                @click="action(s.id)"
            >
                {{ s.label }}
            </button>
        </div>
        <button
            ref="more"
            type="button"
            class="secondary tool more"
            aria-label="更多操作"
            title="更多操作"
            aria-haspopup="menu"
            :aria-expanded="!!trigger"
            @click="toggleMore"
        >
            <TerminalIcon name="more" />
        </button>
        <button
            type="button"
            class="secondary tool interrupt"
            title="中断前台命令 Ctrl+C"
            aria-label="中断 Ctrl+C"
            @click="emit('interrupt')"
        >
            <TerminalIcon name="interrupt" /><span>中断 <kbd>Ctrl+C</kbd></span>
        </button>
        <button
            v-if="canFullscreen"
            type="button"
            class="secondary tool"
            :title="fullscreen ? '退出全屏' : '全屏'"
            :aria-label="fullscreen ? '退出全屏' : '全屏'"
            @click="emit('fullscreen')"
        >
            <TerminalIcon :name="fullscreen ? 'shrink' : 'expand'" /><span>{{
                fullscreen ? "退出全屏" : "全屏"
            }}</span>
        </button>
        <button
            class="secondary tool disconnect"
            type="button"
            aria-label="断开连接"
            title="断开连接并关闭终端标签页"
            @click="emit('disconnect')"
        >
            <TerminalIcon name="disconnect" /><span>断开连接</span>
        </button>
    </div>
    <div
        v-if="finding"
        role="search"
        class="terminal-find"
        @keydown="searchKey"
    >
        <input
            ref="searchInput"
            aria-label="查找终端内容"
            placeholder="查找终端内容"
            v-model="query"
            spellcheck="false"
            autocomplete="off"
            maxlength="256"
            @input="find(false, true)"
        />
        <span v-if="missing" role="status">无匹配</span>
        <button
            class="secondary"
            type="button"
            aria-label="上一个"
            title="上一个 Shift+Enter"
            @click="find(true)"
        >
            <TerminalIcon name="prev" />
        </button>
        <button
            class="secondary"
            type="button"
            aria-label="下一个"
            title="下一个 Enter"
            @click="find()"
        >
            <TerminalIcon name="next" />
        </button>
        <button
            class="secondary"
            type="button"
            aria-label="关闭查找"
            title="关闭查找 Esc"
            @click="closeFind"
        >
            <TerminalIcon name="close" />
        </button>
    </div>
    <ContextActionMenu
        class="terminal-menu"
        dark
        :position="menu"
        :trigger="trigger"
        :actions="actions"
        label="终端操作"
        @select="action"
        @dismiss="dismiss"
    />
    <TerminalPasteDialog
        v-if="preview"
        :text="preview.text"
        :trimmed="preview.trimmed"
        :target="target"
        @finish="finishPaste"
    />
    <div v-if="feedback" role="status" class="terminal-feedback">
        {{ feedback }}
    </div>
</template>

<style scoped>
.terminal-tools,
.sizes,
.terminal-find {
    display: flex;
    align-items: center;
    gap: 3px;
}
.terminal-tools {
    margin-left: auto;
}
.terminal-menu :deep(button) {
    font-weight: 500;
}
.terminal-menu :deep(button:nth-child(4)),
.terminal-menu :deep(button:nth-child(7)) {
    position: relative;
    margin-top: 9px;
}
.terminal-menu :deep(button:nth-child(4)::before),
.terminal-menu :deep(button:nth-child(7)::before) {
    content: "";
    position: absolute;
    left: 8px;
    right: 8px;
    top: -5px;
    height: 1px;
    background: #405464;
}
.terminal-tools .secondary,
.terminal-find .secondary {
    min-width: 32px;
    min-height: 32px;
    padding: 6px 9px;
    color: #dce8f2;
    font-size: 13px;
    font-weight: 500;
    background: transparent;
    border-color: transparent;
    border-radius: 6px;
}
.terminal-tools .secondary:disabled {
    background: transparent !important;
    opacity: 0.48;
    color: #c1d5df;
    border-color: transparent;
}
.terminal-tools .secondary:hover:not(:disabled),
.terminal-find .secondary:hover,
.terminal-tools button[aria-expanded="true"] {
    background: #2a404f;
    color: #86ead1;
}
.terminal-tools .disconnect {
    color: #ffc1be;
    border-color: #79464b;
    margin-left: 6px;
}
.terminal-tools .disconnect:hover:not(:disabled) {
    background: #862c36;
    color: white;
}
.sizes {
    gap: 0;
    margin: 0 10px;
    padding: 0 12px;
    border-inline: 1px solid #374957;
    font-variant-numeric: tabular-nums;
}
.sizes button.secondary {
    padding: 5px;
    font-weight: 600;
}
.sizes .secondary:nth-child(2) {
    opacity: 1;
    font-size: 12px;
    color: #afc7d7;
}
kbd {
    font: inherit;
    color: #a1b9c9;
    font-size: 11px;
    margin-left: 3px;
}
.terminal-tools .more {
    display: none;
}
.terminal-find {
    flex-basis: 100%;
    justify-content: flex-end;
    font-size: 13px;
    min-width: 0;
}
.terminal-find input[aria-label] {
    background: #0c151e;
    color: #f3fbff;
    border-color: #49606e;
    max-width: 19rem;
    min-height: 32px;
    padding: 5px 10px;
}
.terminal-find input::placeholder {
    color: #a3bac7;
}
.terminal-find .secondary {
    padding: 5px;
}
.terminal-find span {
    flex: none;
    color: #ffcc87;
    padding: 0 6px;
}
.terminal-feedback {
    position: fixed;
    z-index: 100;
    bottom: 52px;
    left: 50%;
    transform: translateX(-50%);
    background: #233341;
    color: #eef9ff;
    border: 1px solid #425766;
    border-radius: 7px;
    box-shadow: 0 6px 14px #0004;
    font-size: 13px;
    padding: 9px 14px;
    width: max-content;
    max-width: calc(100% - 24px);
    pointer-events: none;
}
@media (max-width: 1080px) {
    .sizes,
    .terminal-tools .bottom {
        display: none;
    }
    .terminal-tools .more {
        display: inline-flex;
        margin-right: 8px;
    }
}
@media (max-width: 860px) {
    .terminal-tools .tool span {
        display: none;
    }
    .terminal-tools .tool {
        padding: 6px;
    }
}
@media (max-width: 560px) {
    .terminal-tools {
        width: 100%;
        gap: 2px;
    }
    .terminal-tools .clear {
        display: none;
    }
    .terminal-tools .more {
        margin-right: auto;
    }
    .terminal-tools .disconnect {
        margin-left: 0;
    }
    .terminal-tools .tool {
        width: min(12vw, 40px);
        min-height: 37px;
    }
}
</style>
