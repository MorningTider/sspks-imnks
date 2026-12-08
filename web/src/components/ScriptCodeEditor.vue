<script setup lang="ts">
import {
    indentWithTab,
    redo,
    redoDepth,
    selectAll,
    undo,
    undoDepth,
} from "@codemirror/commands";
import { Compartment, EditorState } from "@codemirror/state";
import { indentUnit, StreamLanguage } from "@codemirror/language";
import { python } from "@codemirror/lang-python";
import { shell } from "@codemirror/legacy-modes/mode/shell";
import { lintGutter, setDiagnostics } from "@codemirror/lint";
import { gotoLine, openSearchPanel, search } from "@codemirror/search";
import { EditorView, keymap, placeholder } from "@codemirror/view";
import { basicSetup } from "codemirror";
import ContextActionMenu, { type ContextAction } from "./ContextActionMenu.vue";
import AiDraftDialog from "./AiDraftDialog.vue";
import {
    computed,
    nextTick,
    onBeforeUnmount,
    onMounted,
    ref,
    watch,
} from "vue";
import {
    checkScript,
    type ScriptDiagnosis,
    type ScriptRuntime,
} from "../api/scriptValidation";

const props = defineProps<{
    runtime: ScriptRuntime;
    label: string;
    disabled?: boolean;
    optional?: boolean;
    aiProjectId?: string;
    aiContext?: Record<string, unknown>;
}>();
const code = defineModel<string>({ required: true });
const aiOpen = ref(false);

function useDraft(value: string) {
    code.value = value;
}
const host = ref<HTMLDivElement>();
const fullscreen = ref<HTMLDialogElement>();
const expanded = ref(false);
const wrap = ref(true);
const diagnosis = ref<ScriptDiagnosis>();
const failure = ref("");
const checking = ref(false);
const context = ref<{ x: number; y: number }>();
const clipboardNotice = ref("");
const selectionActive = ref(false);
const modifier =
    typeof navigator !== "undefined" &&
    /Mac|iPhone|iPad/.test(navigator.platform)
        ? "⌘"
        : "Ctrl+";
const editorActions = computed<ContextAction[]>(() => [
    {
        id: "undo",
        title: "撤销",
        shortcut: modifier + "Z",
        disabled: props.disabled || !cursor.value.undo,
    },
    {
        id: "redo",
        title: "重做",
        disabled: props.disabled || !cursor.value.redo,
    },
    {
        id: "cut",
        title: "剪切",
        shortcut: modifier + "X",
        disabled: props.disabled || !selectionActive.value,
    },
    {
        id: "copy",
        title: "复制",
        shortcut: modifier + "C",
        disabled: !selectionActive.value,
    },
    {
        id: "paste",
        title: "粘贴",
        shortcut: modifier + "V",
        disabled: props.disabled,
    },
    { id: "all", title: "全选", shortcut: modifier + "A" },
    { id: "find", title: "查找替换", shortcut: modifier + "F" },
    { id: "goto", title: "转到行" },
    { id: "check", title: "检查语法", disabled: !canCheck.value },
]);
const cursor = ref({ line: 1, column: 1, lines: 1, undo: false, redo: false });

const language = new Compartment();
const editable = new Compartment();
const wrapping = new Compartment();
const fieldLabel = new Compartment();
const maxLength = 16384;
let view: EditorView | undefined;
let revision = 0;

const languageName = computed(() =>
    props.runtime === "python" ? "Python 3" : "Bash",
);
const isNodeScript = computed(
    () => props.runtime === "npm" || props.runtime === "pnpm",
);
const canCheck = computed(
    () => !props.disabled && !checking.value && Boolean(code.value?.trim()),
);
const checkStatus = computed(() => {
    if (checking.value) return "正在检查";
    if (failure.value) return "检查不可用";
    if (diagnosis.value) return diagnosis.value.valid ? "检查通过" : "有错误";
    return "未检查";
});
const hasError = computed(
    () => Boolean(failure.value) || diagnosis.value?.valid === false,
);

const theme = EditorView.theme({
    "&": {
        minWidth: "0",
        fontSize: "14px",
        backgroundColor: "#ffffff",
        color: "#17313d",
    },
    "&.cm-focused": { outline: "none" },
    ".cm-scroller": {
        lineHeight: "1.6",
        fontFamily: "ui-monospace, SFMono-Regular, Consolas, monospace",
    },
    ".cm-content": { padding: "12px 0" },
    ".cm-line": { padding: "0 14px" },
    ".cm-gutters": {
        backgroundColor: "#f4f8f9",
        color: "#5a707e",
        borderRight: "1px solid #d9e6e9",
        paddingRight: "5px",
    },
    ".cm-activeLine": { backgroundColor: "#eff7f7" },
    ".cm-activeLineGutter": { backgroundColor: "#e3f1f1", color: "#1f5b58" },
    ".cm-cursor": { borderLeftColor: "#08776d" },
    "&.cm-focused .cm-selectionBackground, .cm-selectionBackground": {
        backgroundColor: "#bce7e0",
    },
    ".cm-placeholder": { color: "#627685" },
});

const phrases = EditorState.phrases.of({
    Find: "查找",
    Replace: "替换为",
    next: "下一个",
    previous: "上一个",
    all: "选中全部",
    "match case": "区分大小写",
    regexp: "正则",
    "by word": "整词",
    replace: "替换",
    "replace all": "全部替换",
    close: "关闭查找",
    "Go to line": "转到行",
    go: "跳转",
});

function languageMode() {
    return props.runtime === "python"
        ? [python(), placeholder('输入 Python 代码，例如 print("ready")')]
        : [
              StreamLanguage.define(shell),
              placeholder('输入 Bash 命令，例如 echo "ready"'),
          ];
}

function labelExtension() {
    return EditorView.contentAttributes.of({
        "aria-label": props.label,
        "aria-multiline": "true",
        spellcheck: "false",
    });
}

function editability() {
    return [
        EditorState.readOnly.of(Boolean(props.disabled)),
        EditorView.editable.of(!props.disabled),
    ];
}

function readPosition(state: EditorState) {
    selectionActive.value = state.selection.ranges.some(
        (range) => !range.empty,
    );
    const head = state.selection.main.head;
    const row = state.doc.lineAt(head);
    cursor.value = {
        line: row.number,
        column: head - row.from + 1,
        lines: state.doc.lines,
        undo: undoDepth(state) > 0,
        redo: redoDepth(state) > 0,
    };
}

function mountEditor() {
    if (!host.value || view) return;
    view = new EditorView({
        parent: host.value,
        state: EditorState.create({
            doc: code.value,
            extensions: [
                basicSetup,
                theme,
                phrases,
                search({ top: true }),
                EditorState.tabSize.of(4),
                indentUnit.of("    "),
                lintGutter(),
                language.of(languageMode()),
                editable.of(editability()),
                fieldLabel.of(labelExtension()),
                wrapping.of(wrap.value ? EditorView.lineWrapping : []),
                keymap.of([
                    indentWithTab,
                    {
                        key: "Mod-Enter",
                        run: () => {
                            void validateCode();
                            return true;
                        },
                    },
                ]),
                EditorState.changeFilter.of(
                    (change) =>
                        change.newDoc.length <=
                        Math.max(maxLength, change.startState.doc.length),
                ),
                EditorView.updateListener.of((update) => {
                    if (update.docChanged)
                        code.value = update.state.doc.toString();
                    if (
                        update.docChanged ||
                        update.selectionSet ||
                        update.transactions.length
                    ) {
                        readPosition(update.state);
                    }
                }),
            ],
        }),
    });
    readPosition(view.state);
}

function clearMarkers() {
    if (view) view.dispatch(setDiagnostics(view.state, []));
}

function forgetDiagnosis() {
    revision++;
    checking.value = false;
    diagnosis.value = undefined;
    failure.value = "";
    clearMarkers();
}

function diagnosticRange(result: ScriptDiagnosis) {
    if (!view || result.line == null) return;
    const row = view.state.doc.line(
        Math.min(view.state.doc.lines, Math.max(1, result.line)),
    );
    const from =
        result.column == null
            ? row.from
            : Math.min(row.to, row.from + Math.max(0, result.column - 1));
    return {
        from,
        to: result.column == null ? row.to : Math.min(row.to, from + 1),
    };
}

function markLine(result: ScriptDiagnosis) {
    const range = diagnosticRange(result);
    if (!view || !range || result.valid) return;
    view.dispatch(
        setDiagnostics(view.state, [
            {
                ...range,
                severity: "error",
                message: result.message,
            },
        ]),
    );
}

function visitError() {
    const range = diagnosis.value && diagnosticRange(diagnosis.value);
    if (!view || !range) return;
    view.dispatch({
        selection: { anchor: range.from },
        effects: EditorView.scrollIntoView(range.from, { y: "center" }),
    });
    view.focus();
}

async function validateCode() {
    if (!canCheck.value) return;
    const checkedRevision = ++revision;
    checking.value = true;
    failure.value = "";
    diagnosis.value = undefined;
    clearMarkers();
    try {
        const result = await checkScript(props.runtime, code.value);
        if (checkedRevision !== revision || !result) return;
        diagnosis.value = result;
        markLine(result);
    } catch (error) {
        if (checkedRevision === revision) {
            failure.value =
                error instanceof Error ? error.message : "无法检查代码。";
        }
    } finally {
        if (checkedRevision === revision) checking.value = false;
    }
}

function findText() {
    if (view) openSearchPanel(view);
}

function openEditorMenu(event: MouseEvent) {
    if (
        !view ||
        !(event.target instanceof Element) ||
        event.target.closest("input,textarea,button")
    )
        return;
    event.preventDefault();
    const fromKeyboard = event.clientX === 0 && event.clientY === 0;
    if (!fromKeyboard) {
        const position = view.posAtCoords(
            { x: event.clientX, y: event.clientY },
            false,
        );
        if (
            !view.state.selection.ranges.some(
                (range) =>
                    !range.empty &&
                    range.from <= position &&
                    position <= range.to,
            )
        ) {
            view.dispatch({ selection: { anchor: position } });
        }
    }
    const caret = view.coordsAtPos(view.state.selection.main.head);
    const bounds = view.dom.getBoundingClientRect();
    clipboardNotice.value = "";
    context.value = {
        x: fromKeyboard ? (caret?.left ?? bounds.left) + 8 : event.clientX,
        y: fromKeyboard ? (caret?.bottom ?? bounds.top) + 4 : event.clientY,
    };
}

function closeEditorMenu(restore: boolean) {
    context.value = undefined;
    if (restore) view?.focus();
}

async function useClipboard(action: string) {
    const editor = view;
    if (!editor || (props.disabled && action !== "copy")) return;
    const state = editor.state;
    try {
        if (action === "paste") {
            const text = await navigator.clipboard.readText();
            if (
                editor !== view ||
                editor.state !== state ||
                props.disabled ||
                !text
            )
                return;
            const edit = state.replaceSelection(text);
            const transaction = state.update(edit);
            if (!transaction.docChanged && text) {
                clipboardNotice.value = "粘贴内容超过脚本长度限制。";
                return;
            }
            editor.dispatch(transaction);
        } else {
            const text = state.selection.ranges
                .filter((range) => !range.empty)
                .map(({ from, to }) => state.sliceDoc(from, to))
                .join(state.lineBreak);
            if (!text) return;
            await navigator.clipboard.writeText(text);
            if (
                action === "cut" &&
                editor === view &&
                editor.state === state &&
                !props.disabled
            ) {
                editor.dispatch(state.replaceSelection(""));
            }
        }
    } catch {
        const key = action === "cut" ? "X" : action === "copy" ? "C" : "V";
        clipboardNotice.value =
            "浏览器限制了剪贴板访问，请使用 " + modifier + key + "。";
    }
}

function runEditorAction(action: string) {
    closeEditorMenu(true);
    if (!view) return;
    switch (action) {
        case "undo":
        case "redo":
            changeHistory(action);
            break;
        case "cut":
        case "copy":
        case "paste":
            void useClipboard(action);
            break;
        case "all":
            selectAll(view);
            break;
        case "find":
            findText();
            break;
        case "goto":
            gotoLine(view);
            break;
        case "check":
            void validateCode();
            break;
    }
}

function changeHistory(direction: "undo" | "redo") {
    if (!view || props.disabled) return;
    (direction === "undo" ? undo : redo)(view);
    view.focus();
}

function toggleWrap() {
    wrap.value = !wrap.value;
    view?.dispatch({
        effects: wrapping.reconfigure(
            wrap.value ? EditorView.lineWrapping : [],
        ),
    });
    view?.focus();
}

async function toggleFullscreen() {
    closeEditorMenu(false);
    const dialog = fullscreen.value;
    if (!dialog) return;
    if (expanded.value) {
        expanded.value = false;
        await nextTick();
        dialog.close();
    } else {
        dialog.showModal();
        expanded.value = true;
        await nextTick();
    }
    view?.requestMeasure();
    view?.focus();
}

watch(
    code,
    (value) => {
        forgetDiagnosis();
        if (view && view.state.doc.toString() !== value) {
            view.dispatch({
                changes: { from: 0, to: view.state.doc.length, insert: value },
            });
        }
    },
    { flush: "post" },
);

watch(
    [() => props.runtime, host],
    () => {
        forgetDiagnosis();
        if (!host.value) {
            fullscreen.value?.close();
            expanded.value = false;
            view?.destroy();
            view = undefined;
        } else if (view) {
            view.dispatch({ effects: language.reconfigure(languageMode()) });
        } else {
            mountEditor();
        }
    },
    { flush: "post" },
);

watch(
    () => props.label,
    () => view?.dispatch({ effects: fieldLabel.reconfigure(labelExtension()) }),
);
watch(
    () => props.disabled,
    () => view?.dispatch({ effects: editable.reconfigure(editability()) }),
);
onMounted(mountEditor);
onBeforeUnmount(() => {
    revision++;
    fullscreen.value?.close();
    view?.destroy();
});
</script>

<template>
    <AiDraftDialog
        v-model="aiOpen"
        mode="script"
        :runtime="runtime"
        :project-id="aiProjectId"
        :context="{ label, ...aiContext }"
        @script="useDraft"
    />
    <div v-if="isNodeScript" class="node-script-field">
        <label>
            {{ label }}
            <input
                v-model.trim="code"
                maxlength="64"
                :required="!optional"
                pattern="[A-Za-z0-9][A-Za-z0-9:._\-]{0,63}"
                placeholder="例如 build 或 test:unit"
                :disabled="disabled"
            />
        </label>
        <div class="node-script-check">
            <button
                type="button"
                class="secondary"
                :disabled="disabled"
                @click="aiOpen = true"
            >
                AI 生成
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="!canCheck"
                @click="validateCode"
            >
                {{ checking ? "正在检查…" : "检查脚本名" }}
            </button>
            <span
                v-if="diagnosis || failure"
                :class="{ error: hasError }"
                role="status"
            >
                {{ failure || diagnosis?.message }}
            </span>
        </div>
    </div>
    <div v-else class="script-editor-field">
        <dialog
            ref="fullscreen"
            class="script-fullscreen"
            aria-label="脚本全屏编辑"
            @cancel.prevent="toggleFullscreen"
        ></dialog>
        <Teleport :to="fullscreen || 'body'" :disabled="!expanded">
            <section
                class="script-editor"
                :class="{ expanded }"
                :aria-label="label"
            >
                <div class="editor-toolbar">
                    <div class="editor-heading">
                        <strong>{{ label }}</strong>
                        <span>{{ languageName }}</span>
                    </div>
                    <div class="editor-actions">
                        <button
                            type="button"
                            class="editor-button"
                            :disabled="disabled"
                            @click="aiOpen = true"
                        >
                            AI 生成
                        </button>
                        <button
                            type="button"
                            class="editor-button"
                            :disabled="disabled || !cursor.undo"
                            @click="changeHistory('undo')"
                        >
                            撤销
                        </button>
                        <button
                            type="button"
                            class="editor-button"
                            :disabled="disabled || !cursor.redo"
                            @click="changeHistory('redo')"
                        >
                            重做
                        </button>
                        <button
                            type="button"
                            class="editor-button"
                            title="Ctrl / ⌘ + F"
                            @click="findText"
                        >
                            查找替换
                        </button>
                        <button
                            type="button"
                            class="editor-button wrap-button"
                            :aria-pressed="wrap"
                            @click="toggleWrap"
                        >
                            自动换行
                        </button>
                        <button
                            type="button"
                            class="editor-button"
                            @click="toggleFullscreen"
                        >
                            {{ expanded ? "退出全屏" : "全屏编辑" }}
                        </button>
                        <button
                            type="button"
                            class="editor-button check-button"
                            title="Ctrl / ⌘ + Enter"
                            :disabled="!canCheck"
                            @click="validateCode"
                        >
                            {{ checking ? "正在检查…" : "检查语法" }}
                        </button>
                    </div>
                </div>
                <div
                    ref="host"
                    class="editor-host"
                    @contextmenu="openEditorMenu"
                ></div>
                <ContextActionMenu
                    :position="context"
                    :actions="editorActions"
                    label="代码编辑器快捷菜单"
                    dark
                    @select="runEditorAction"
                    @dismiss="closeEditorMenu"
                />
                <div
                    v-if="diagnosis || failure || clipboardNotice"
                    class="editor-diagnostic"
                    :class="{ invalid: hasError }"
                    role="status"
                >
                    <button
                        v-if="
                            diagnosis &&
                            !diagnosis.valid &&
                            diagnosis.line != null
                        "
                        type="button"
                        class="editor-button location-button"
                        @click="visitError"
                    >
                        第 {{ diagnosis.line }} 行<span
                            v-if="diagnosis.column != null"
                            >，第 {{ diagnosis.column }} 列</span
                        >
                    </button>
                    <span>{{
                        clipboardNotice || failure || diagnosis?.message
                    }}</span>
                </div>
                <div class="editor-status">
                    <span
                        class="status-check"
                        :class="{ invalid: hasError, passed: diagnosis?.valid }"
                        >{{ checkStatus }}</span
                    >
                    <span class="status-position"
                        >行 {{ cursor.line }}，列 {{ cursor.column }}</span
                    >
                    <span>{{ cursor.lines }} 行</span>
                    <span>{{ code?.length ?? 0 }} / {{ maxLength }} 字符</span>
                </div>
            </section>
        </Teleport>
    </div>
</template>

<style scoped>
.script-editor-field,
.node-script-field,
.node-script-field label {
    display: grid;
    min-width: 0;
    gap: 7px;
}
.node-script-check,
.editor-actions {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px;
}
.node-script-check {
    font-size: 0.8rem;
}
.script-editor {
    display: grid;
    grid-template-rows: auto minmax(0, 1fr) auto auto;
    min-width: 0;
    overflow: hidden;
    border: 1px solid #c9dcdf;
    border-radius: 10px;
    background: #ffffff;
    color: #17313d;
    color-scheme: light;
    box-shadow: 0 3px 12px #174f5810;
}
.script-editor:focus-within {
    border-color: #429b92;
}
.editor-toolbar,
.editor-status,
.editor-diagnostic {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px 12px;
}
.editor-toolbar {
    justify-content: space-between;
    padding: 9px 12px;
    border-bottom: 1px solid #d7e6e8;
    background: #f2f8f9;
}
.editor-heading {
    display: flex;
    align-items: baseline;
    flex-wrap: wrap;
    gap: 8px;
    white-space: nowrap;
}
.editor-heading strong {
    font-size: 0.91rem;
}
.editor-heading span {
    color: #546e79;
    font-size: 0.75rem;
}
.script-editor .editor-button {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 3px;
    min-height: 29px;
    padding: 3px 8px;
    border: 1px solid #c7dadd;
    border-radius: 5px;
    background: #ffffff;
    color: #215557;
    font-size: 0.78rem;
    font-weight: 600;
    white-space: nowrap;
}
.script-editor .editor-button:hover {
    background: #e7f2f3;
}
.script-editor .editor-button[aria-pressed="true"] {
    border-color: #8abeb8;
    background: #e2f3ef;
    color: #075f55;
}
.script-editor .editor-button:disabled {
    border-color: #dbe7e9;
    background: #f3f7f8 !important;
    color: #697d87;
}
.script-editor .check-button {
    border-color: #0c776e;
    background: #0c776e;
    color: #ffffff;
}
.script-editor .check-button:hover {
    background: #09655d;
}
.editor-host {
    min-width: 0;
    min-height: 0;
}
.editor-host :deep(.cm-editor) {
    height: clamp(14rem, 30vh, 25rem);
}
.editor-host :deep(.cm-scroller) {
    overflow: auto;
}
.editor-host :deep(.cm-search) {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 5px 7px;
    padding: 8px 28px 8px 10px;
}
.editor-host :deep(.cm-search label) {
    display: inline-flex;
    align-items: center;
    gap: 3px;
    margin: 0;
}
.editor-host :deep(.cm-search .cm-textfield) {
    width: min(12rem, 100%);
    min-height: 28px;
    padding: 3px 7px;
    border: 1px solid #c0d6da;
    border-radius: 4px;
    background: #ffffff;
    color: #193844;
}
.editor-host :deep(.cm-search button) {
    min-height: 26px;
    padding: 3px 7px;
    border-radius: 4px;
    background: #e6f2f2;
    color: #205453;
}
.editor-host :deep(.cm-search button[name="close"]) {
    padding: 0 5px;
}
.editor-diagnostic {
    grid-row: 3;
    padding: 8px 12px;
    border-top: 1px solid #d7e6e8;
    background: #eff8f3;
    color: #235741;
    font-size: 0.82rem;
}
.editor-diagnostic.invalid {
    background: #fff0ed;
    color: #922b22;
}
.editor-status {
    grid-row: 4;
    gap: 4px 14px;
    min-height: 28px;
    padding: 3px 12px;
    border-top: 1px solid #d7e6e8;
    background: #f4f8f9;
    color: #516c77;
    font-size: 0.75rem;
    font-variant-numeric: tabular-nums;
}
.status-check {
    margin-inline-end: auto;
}
.status-check.invalid {
    color: #a22d23;
}
.status-check.passed {
    color: #176549;
}
.script-fullscreen {
    box-sizing: border-box;
    width: calc(100% - 32px);
    height: calc(100% - 32px);
    max-width: none;
    max-height: none;
    padding: 0;
    overflow: hidden;
    border: 0;
    border-radius: 12px;
    background: #ffffff;
}
.script-fullscreen::backdrop {
    background: #17313d70;
}
.script-editor.expanded {
    height: 100%;
}
.expanded .editor-host :deep(.cm-editor) {
    height: 100%;
}
@media (max-width: 600px) {
    .script-fullscreen {
        width: calc(100% - 12px);
        height: calc(100% - 12px);
    }
    .editor-toolbar {
        padding: 8px;
    }
    .editor-status {
        padding: 4px 8px;
        gap: 3px 8px;
    }
}
</style>
