<script setup lang="ts">
import { computed, nextTick, onMounted, ref, useId, watch } from "vue";
import PackageInfoDictionary from "./PackageInfoDictionary.vue";
import { listInfoParameters, type InfoParameter } from "../api/buildTasks";
import {
    formatInfoLine,
    parseInfoLine,
    infoFieldOwner,
    fieldIsLinked,
} from "../utils/packageInfo";
import type { InfoIssue } from "../utils/packageInfoValidation";

const props = defineProps<{
    disabled?: boolean;
    issues: InfoIssue[];
    versionFromTag?: boolean;
    dynamicChangelog?: boolean;
    attribution?: boolean;
}>();
const emit = defineEmits<{ locateField: [key: string] }>();
const linkedView = ref(false);
const code = defineModel<string>({ required: true });
const listId = useId();
const grid = ref<HTMLDivElement>();
const preview = ref<HTMLElement>();
const selected = ref<number>();
const dictionary = ref<InfoParameter[]>([]);
const loading = ref(false);
const loadFailed = ref(false);
const browsing = ref(false);

let sequence = 0;
function readLines(source: string) {
    return source
        .split("\n")
        .map((raw) => ({ ...parseInfoLine(raw), id: ++sequence }));
}
type Line = ReturnType<typeof readLines>[number] & { attempt?: string };
const lines = ref<Line[]>(readLines(code.value));
const attributes = computed(() =>
    lines.value.filter((line) => line.name !== undefined),
);
function owner(key?: string) {
    return infoFieldOwner(key ?? "", props.attribution);
}
const editable = computed(() =>
    attributes.value.filter((line) => !owner(line.name)),
);
const linked = computed(() =>
    attributes.value.filter((line) => owner(line.name)),
);
const invalidName = computed(() =>
    editable.value.find((line) => line.attempt !== undefined),
);
defineExpose({ invalidName });
function switchView(readonly: boolean) {
    linkedView.value = readonly;
    selected.value = undefined;
    if (grid.value) grid.value.scrollTop = 0;
}
// 新增的空白输入行不写入 INFO，也不改变预览中的行号。
const source = computed(() => lines.value.filter((line) => !isBlank(line)));
const names = computed(() => source.value.map((line) => line.name));
const current = computed(() =>
    attributes.value.find((line) => line.id === selected.value),
);
const help = computed(() =>
    dictionary.value.find((item) => item.key === current.value?.name),
);
const suggestions = computed(() =>
    dictionary.value.filter(
        (item) => !owner(item.key) && !names.value.includes(item.key),
    ),
);
const errors = computed(() =>
    props.issues.filter((item) => item.severity === "error"),
);
const warnings = computed(() =>
    props.issues.filter((item) => item.severity === "warning"),
);
const text = computed(() => source.value.map((line) => line.raw).join("\n"));
function isBlank(line: Line) {
    return line.name === "" && !line.raw.trim();
}
function appendLine(line: Line) {
    const last = lines.value.at(-1);
    const end =
        lines.value.length -
        (last?.name === undefined && last?.raw === "" ? 1 : 0);
    lines.value.splice(end, 0, line);
}

// 来自上方表单的变更才需要重新解析，输入中的行保持原来的焦点和光标。
watch(code, (value) => {
    if (value === text.value) return;
    const name = current.value?.name;
    const blanks = lines.value.filter(isBlank);
    const pending = editable.value.filter(
        (line) => line.attempt !== undefined && !isBlank(line),
    );
    lines.value = readLines(value);
    // 上方表单改动时，保留尚待修正的扩展字段名，避免误保存输入到一半的名称。
    for (const line of pending) {
        const match = lines.value.find(
            (item) => item.raw === line.raw && item.attempt === undefined,
        );
        if (match) match.attempt = line.attempt;
    }
    blanks.forEach(appendLine);
    selected.value = name
        ? attributes.value.find((line) => line.name === name)?.id
        : undefined;
});

// 只滚动预览本身，保持表单和输入光标的位置。
watch(
    [selected, text],
    () => {
        const box = preview.value;
        const active = box?.querySelector(".highlight");
        if (!box || !active) return;
        const bounds = box.getBoundingClientRect();
        const rect = active.getBoundingClientRect();
        if (rect.top < bounds.top || rect.bottom > bounds.bottom) {
            box.scrollTop += rect.top - bounds.top - box.clientHeight / 3;
        }
    },
    { flush: "post" },
);

async function loadDictionary() {
    loading.value = true;
    loadFailed.value = false;
    try {
        dictionary.value = (await listInfoParameters()) ?? [];
        loadFailed.value = dictionary.value.length === 0;
    } catch {
        loadFailed.value = true;
    } finally {
        loading.value = false;
    }
}
onMounted(loadDictionary);
function openDictionary() {
    browsing.value = true;
}
async function focusRow(line: Line, column: "name" | "value") {
    linkedView.value = !!owner(line.name);
    selected.value = line.id;
    await nextTick();
    const input = grid.value?.querySelector<HTMLInputElement>(
        '[data-row="' + line.id + '"] .' + column,
    );
    input?.focus();
    input?.scrollIntoView({ block: "nearest" });
}
function addRow(name = "") {
    if (props.disabled || owner(name)) return;
    const suffix =
        code.value.includes("\r\n") && code.value.endsWith("\n") ? "\r" : "";
    const line = {
        id: ++sequence,
        name,
        value: "",
        raw: name ? formatInfoLine(name, "", suffix) : suffix,
    };
    appendLine(line);
    code.value = text.value;
    void focusRow(line, name ? "value" : "name");
}
function removeRow(line: Line) {
    if (props.disabled || owner(line.name)) return;
    lines.value.splice(lines.value.indexOf(line), 1);
    code.value = text.value;
    if (selected.value === line.id) selected.value = undefined;
}
function editRow(line: Line, column: "name" | "value", event: Event) {
    if (props.disabled || owner(line.name)) return;
    const next = (event.target as HTMLInputElement).value;
    if (column === "name") {
        // 输入保留字段或不合规的名称时保留上次有效值，避免覆盖上方表单。
        if (owner(next) || (next && !/^[A-Za-z][A-Za-z0-9_]*$/.test(next))) {
            line.attempt = next;
            return;
        }
        line.attempt = undefined;
    }
    if (line.attempt !== undefined) return;
    line[column] = next;
    line.raw =
        !line.name && !line.value
            ? ""
            : formatInfoLine(line.name ?? "", line.value, line.raw);
    code.value = text.value;
}
function locate(key: string) {
    if (owner(key)) {
        if (fieldIsLinked(key, props.attribution)) emit("locateField", key);
        return;
    }
    const line = attributes.value.find((item) => item.name === key);
    if (line) void focusRow(line, "value");
    else {
        const blank = editable.value.find(
            (item) => isBlank(item) && item.attempt === undefined,
        );
        if (!blank) return addRow(key);
        blank.name = key;
        blank.raw = formatInfoLine(key, "", blank.raw);
        code.value = text.value;
        void focusRow(blank, "value");
    }
}
function locateIssue(issue: InfoIssue) {
    const line = source.value[issue.line - 1];
    if (issue.key && owner(issue.key)) locate(issue.key);
    else if (issue.key && line?.name !== issue.key) {
        const match = attributes.value.find((item) => item.name === issue.key);
        if (match) void focusRow(match, "value");
    } else if (line?.name !== undefined)
        void focusRow(line, issue.key ? "value" : "name");
}
</script>

<template>
    <section class="info-panel" aria-label="套件 INFO 属性">
        <div class="heading">
            <strong>属性</strong>
            <div class="view-switch" role="group" aria-label="属性范围">
                <button
                    class="secondary"
                    type="button"
                    :aria-pressed="!linkedView"
                    @click="switchView(false)"
                >
                    扩展属性 {{ editable.length }}
                </button>
                <button
                    class="secondary"
                    type="button"
                    :aria-pressed="linkedView"
                    @click="switchView(true)"
                >
                    表单联动 {{ linked.length }}
                </button>
            </div>
            <button
                type="button"
                class="secondary dictionary-link"
                @click="openDictionary"
                :disabled="loading || loadFailed"
            >
                参数字典
            </button>
            <button
                type="button"
                class="add"
                title="添加属性"
                aria-label="添加属性"
                @click="addRow()"
                :disabled="disabled"
            >
                ＋
            </button>
        </div>
        <datalist :id="listId">
            <option
                v-for="entry in suggestions"
                :key="entry.key"
                :value="entry.key"
            >
                {{ entry.label }}
            </option>
        </datalist>
        <div class="properties" ref="grid">
            <template v-if="linkedView">
                <div class="columns header linked">
                    <span>固定字段</span><span>值 · 只读</span><span>来源</span>
                </div>
                <div v-if="!linked.length" class="empty">
                    上方表单填写后，将在这里显示。
                </div>
                <div
                    v-for="line in linked"
                    :key="line.id"
                    class="columns linked locked-row"
                    :data-row="line.id"
                    :class="{ active: selected === line.id }"
                    @focusin="selected = line.id"
                    @click="selected = line.id"
                >
                    <code>{{ line.name }}</code>
                    <input
                        readonly
                        class="value"
                        :aria-label="line.name + ' 的值'"
                        :value="line.value"
                        :title="line.value"
                    />
                    <button
                        class="secondary locate"
                        v-if="
                            line.name && fieldIsLinked(line.name, attribution)
                        "
                        type="button"
                        :aria-label="'定位 ' + line.name + ' 的表单项'"
                        @click="locate(line.name)"
                    >
                        {{
                            owner(line.name) === "显示信息与打开入口"
                                ? "显示与入口"
                                : owner(line.name)
                        }}
                        ↗
                    </button>
                    <span v-else>{{ owner(line.name) }}</span>
                </div>
            </template>
            <template v-else>
                <div class="columns header">
                    <span>字段名</span><span>值</span>
                </div>
                <div v-if="!editable.length" class="empty">
                    点击右上角的「＋」添加属性
                </div>
                <div
                    v-for="(line, i) in editable"
                    :key="line.id"
                    :data-row="line.id"
                    class="columns property"
                    :class="{ active: selected === line.id }"
                    @focusin="selected = line.id"
                >
                    <input
                        class="name"
                        :list="listId"
                        :value="line.attempt ?? line.name"
                        :aria-invalid="line.attempt !== undefined"
                        :aria-label="'第 ' + (i + 1) + ' 项字段名'"
                        placeholder="输入字段名"
                        :required="!!line.value"
                        title="以英文字母开头，可含数字和下划线"
                        pattern="[A-Za-z][A-Za-z0-9_]*"
                        autocomplete="off"
                        spellcheck="false"
                        :disabled="disabled"
                        @input="editRow(line, 'name', $event)"
                        @keydown.enter.prevent="
                            !$event.isComposing && focusRow(line, 'value')
                        "
                    />
                    <input
                        class="value"
                        :value="line.value"
                        :aria-label="
                            (line.name || '第 ' + (i + 1) + ' 项') + ' 的值'
                        "
                        placeholder="填写值"
                        autocomplete="off"
                        spellcheck="false"
                        :disabled="disabled || line.attempt !== undefined"
                        @input="editRow(line, 'value', $event)"
                        @keydown.enter.prevent
                    />
                    <button
                        type="button"
                        class="secondary remove"
                        title="移除属性"
                        :aria-label="
                            '移除 ' + (line.name || '第 ' + (i + 1) + ' 项')
                        "
                        :disabled="disabled"
                        @click="removeRow(line)"
                    >
                        ×
                    </button>
                </div>
            </template>
        </div>
        <button
            type="button"
            class="secondary name-error"
            v-if="invalidName"
            @click="focusRow(invalidName, 'name')"
        >
            <template v-if="owner(invalidName.attempt)"
                >{{ invalidName.attempt }} 由「{{
                    owner(invalidName.attempt)
                }}」管理，请换一个字段名。</template
            >
            <template v-else
                >字段名须以英文字母开头，只能包含英文字母、数字和下划线。</template
            >
        </button>
        <div class="hint" aria-live="polite">
            <template v-if="loading">正在读取参数字典…</template>
            <template v-else-if="loadFailed">
                参数字典暂时无法加载，仍可编辑属性。
                <button type="button" class="secondary" @click="loadDictionary">
                    重试
                </button>
            </template>
            <template v-else-if="linkedView && !current"
                >联动字段只读，点击来源可定位到上方表单。</template
            >
            <template v-else-if="help && current?.attempt === undefined">
                <strong>{{ help.label }} · {{ help.key }}</strong>
                {{ help.description }}
                <span class="example"
                    >示例值 <code>{{ help.example }}</code></span
                >
            </template>
            <template v-else-if="current?.name && current.attempt === undefined"
                >字典未收录此字段，请核对名称和取值。值无需加引号。</template
            >
            <template v-else>点击字段查看说明。输入值时无需加引号。</template>
        </div>
        <div v-if="errors.length" class="issues" aria-label="INFO 静态检查">
            <button
                v-for="(issue, i) in errors"
                :key="i"
                class="secondary issue"
                :class="issue.severity"
                type="button"
                :disabled="disabled"
                @click="locateIssue(issue)"
            >
                <strong>错误</strong>
                {{ issue.message }}
            </button>
        </div>
        <details v-if="warnings.length" class="warnings">
            <summary>
                {{ warnings.length }} 项升级提醒 ·
                {{ warnings.map((issue) => issue.key).join("、") }}
            </summary>
            <button
                v-for="issue in warnings"
                :key="issue.key"
                type="button"
                class="secondary issue"
                :disabled="disabled"
                @click="locateIssue(issue)"
            >
                {{ issue.message }}
            </button>
        </details>
        <div class="heading preview-heading">
            <strong>INFO 预览</strong
            ><span>只读 · {{ code.length }} / 16384</span>
        </div>
        <pre
            ref="preview"
            tabindex="0"
            aria-label="INFO 预览"
        ><template v-if="code"><span v-for="(line, i) in source" :key="line.id" :class="{highlight: selected===line.id}">{{ line.raw + (i < source.length - 1 ? "\n" : "") }}</span></template><template v-else>添加属性后在此预览</template></pre>
        <small
            >预览显示草稿原文。保存时平台会合并署名并生成发布者主页。<template
                v-if="versionFromTag"
                >构建版本取自标签。</template
            ><template v-if="dynamicChangelog"
                >changelog 仅显示手填内容，最终更新日志在打包时生成。</template
            ></small
        >
        <PackageInfoDictionary
            v-model="browsing"
            :entries="dictionary"
            :configured="names"
            :attribution="attribution"
            @locate="locate"
        />
    </section>
</template>

<style scoped>
.info-panel {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 8px;
    min-width: 0;
    color: #183541;
    text-align: left;
    font-size: 14px;
    border-top: 1px solid #dce8ea;
    padding-top: 12px;
}
.heading {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
}
.info-panel .view-switch {
    display: flex;
    gap: 2px;
    background: #edf4f4;
    padding: 3px;
    border-radius: 7px;
}
.info-panel .heading .view-switch button {
    padding: 4px 8px;
    border: 0;
    color: #48616c;
    background: transparent;
    min-height: 26px;
    border-radius: 5px;
    font-size: 12px;
}
.info-panel .view-switch button[aria-pressed="true"] {
    background: white;
    color: #086b63;
    box-shadow: 0 1px 3px #16474625;
}
.info-panel .view-switch button:hover {
    color: #08756a;
}
.info-panel {
    container: info / inline-size;
}
@container info (max-width:415px) {
    .view-switch {
        order: 3;
        width: 100%;
    }
    .view-switch button {
        flex: 1;
    }
}
.heading span,
.info-panel > small {
    font-size: 12px;
    color: #506977;
    line-height: 1.5;
}
.info-panel .heading button {
    min-height: 32px;
    padding: 4px 10px;
    font-size: 13px;
    width: auto;
}
.info-panel .heading .dictionary-link {
    margin-left: auto;
}
.info-panel .heading .add {
    font-size: 22px;
    line-height: 1;
    width: 34px;
    padding: 3px;
}
.properties {
    border: 1px solid #cddfe2;
    border-radius: 9px;
    overflow: auto;
    max-height: 305px;
    scroll-padding-top: 36px;
    background: white;
}
.columns {
    display: grid;
    grid-template-columns: minmax(0, 2fr) minmax(0, 3fr) 28px;
    align-items: center;
    gap: 8px;
    padding: 5px 8px;
}
.columns.linked {
    grid-template-columns: minmax(0, 2fr) minmax(0, 3fr) 94px;
}
.locked-row {
    color: #46606d;
    border-top: 1px solid #e8eff0;
    min-height: 40px;
    font-size: 12px;
}
.locked-row.active {
    background: #eef9f7;
}
.locked-row code {
    padding-left: 6px;
    overflow-wrap: anywhere;
}
.info-panel .locked-row input.value {
    font-size: 13px;
    min-height: 28px;
    padding: 4px 6px;
    border-color: transparent;
    background: transparent;
    text-overflow: ellipsis;
    color: #2e4955;
}
.info-panel .locked-row .locate,
.locked-row > span {
    padding: 4px;
    border: 0;
    background: transparent;
    min-height: 28px;
    font-size: 12px;
    text-align: left;
    justify-content: start;
}
.info-panel .locked-row .locate:hover {
    background: #e9f4f2;
}
@container info (max-width: 415px) {
    .columns.linked {
        grid-template-columns: minmax(0, 1fr) 96px;
    }
    .linked > :nth-child(2) {
        grid-row: 2;
        grid-column: 1/-1;
    }
    .linked.header > :nth-child(2) {
        display: none;
    }
    .locked-row {
        gap: 2px;
    }
}
.info-panel button.name-error {
    background: #fff1ef;
    border-color: transparent;
    color: #92261c;
    text-align: left;
    justify-content: start;
    white-space: normal;
    overflow-wrap: anywhere;
}
.info-panel .property input[aria-invalid="true"] {
    border-color: #b03022;
}
.header {
    position: sticky;
    top: 0;
    z-index: 1;
    background: #edf5f5;
    color: #44616e;
    font-size: 13px;
    font-weight: 600;
    line-height: 22px;
}
.header span {
    padding-left: 8px;
}
.property.active {
    background: #e8f6f4;
}
.info-panel .property input {
    box-sizing: border-box;
    width: 100%;
    min-width: 0;
    font-size: 14px;
    height: 34px;
    min-height: 34px;
    padding: 5px 8px;
    background: white;
}
.info-panel .property .name {
    font:
        13px ui-monospace,
        monospace;
}
.info-panel .property button.remove {
    width: 28px;
    min-height: 28px;
    font-size: 20px;
    line-height: 1;
    padding: 0;
    background: transparent;
    color: #546b75;
    border-color: transparent;
}
.info-panel .property button.remove:hover {
    color: #a42325;
    background: #ffeded;
}
.empty {
    text-align: center;
    padding: 16px;
    color: #536c7a;
    font-size: 14px;
}
.hint,
.info-panel button.issue {
    color: #42606d;
    font-size: 13px;
    font-weight: 400;
    line-height: 1.6;
    overflow-wrap: anywhere;
}
.hint strong {
    color: #105e58;
    display: block;
}
.example {
    display: block;
    color: #536674;
}
.issues {
    display: grid;
    gap: 5px;
    min-width: 0;
}
.warnings {
    background: #fff7e6;
    color: #85500c;
    font-size: 13px;
    border-radius: 7px;
    padding: 7px 10px;
    line-height: 1.5;
}
.warnings summary {
    cursor: pointer;
    overflow-wrap: anywhere;
}
.info-panel button.issue {
    text-align: left;
    white-space: normal;
    display: block;
    width: 100%;
    background: transparent;
    padding: 6px 10px;
    min-height: auto;
    color: #85500c;
    border: 0;
}
.info-panel .warnings button.issue:hover {
    background: #ffedc1;
}
.info-panel .issues button.error {
    background: #fff0ee;
    color: #a42620;
}
.issue strong {
    margin-right: 4px;
}
.preview-heading {
    justify-content: space-between;
    margin-top: 6px;
}
.info-panel pre {
    margin: 0;
    padding: 12px;
    background: #f6f9fb;
    color: #1c3c4d;
    font:
        13px/1.65 ui-monospace,
        monospace;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
    border: 1px solid #d2e2e6;
    border-radius: 8px;
    max-height: 228px;
    overflow: auto;
}
.highlight {
    background: #d4f1e9;
    color: #075f55;
}
</style>
