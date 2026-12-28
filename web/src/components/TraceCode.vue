<script setup lang="ts">
import { computed, ref } from "vue";
import {
    failurePattern,
    literalSearch,
    logLevel,
    levelNames,
    warningPattern,
    successPattern,
} from "../utils/buildLog";

const props = defineProps<{
    text: string;
    label: string;
    language?: "json" | "log";
    lineNumbers?: number[];
    highlighted?: number;
    search?: string;
    wrap?: boolean;
}>();

function tokenize(text: string, pattern: RegExp) {
    const parts: { text: string; kind?: string }[] = [];
    let offset = 0;
    for (const match of text.matchAll(pattern)) {
        const start = match.index;
        if (start > offset) parts.push({ text: text.slice(offset, start) });
        parts.push({
            text: match[0],
            kind: Object.keys(match.groups ?? {}).find(
                (name) => match.groups?.[name] !== undefined,
            ),
        });
        offset = start + match[0].length;
    }
    if (offset < text.length) parts.push({ text: text.slice(offset) });
    return parts;
}

const instructionTokens =
    /(?<phase>^---[^\n]*---(?=\r?$))|(?<keyword>\b(?:run|copy|from|exporting)\b)|(?<number>#\d+|\b\d+(?:\.\d+)?(?:ms|s|MiB|GiB|MB|GB)\b)|(?<symbol>[\[\]{}])/gim;
const logTokens = new RegExp(
    `(?<error>${failurePattern.source})|(?<warning>${warningPattern.source})|(?<success>${successPattern.source})|${instructionTokens.source}`,
    "gim",
);
function tokensFor(value: string, pattern = logTokens) {
    return tokenize(
        value,
        props.language === "json"
            ? /(?<key>"(?:[^"\\]|\\.)*"(?=\s*:))|(?<string>"(?:[^"\\]|\\.)*")|(?<number>-?\b\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)|(?<literal>\b(?:true|false|null)\b)|(?<symbol>[{}\[\],:])/g
            : pattern,
    );
}

const rows = computed(() => {
    const pattern = literalSearch(props.search ?? "");
    return props.text.split("\n").map((line) => {
        const level = logLevel(line);
        const syntax =
            level === "phase" || level === "info"
                ? instructionTokens
                : logTokens;
        const parts: ReturnType<typeof tokenize> = [];
        const plain = line.length > 32768;
        function append(value: string) {
            if (plain) parts.push({ text: value });
            else parts.push(...tokensFor(value, syntax));
        }
        let start = 0;
        if (pattern)
            for (const match of line.matchAll(pattern)) {
                if (parts.length >= 1000) break;
                append(line.slice(start, match.index));
                parts.push({ text: match[0], kind: "match" });
                start = match.index + match[0].length;
            }
        append(line.slice(start));
        return { parts, level };
    });
});
const tokens = computed(() =>
    props.language === "json"
        ? tokensFor(props.text)
        : rows.value.flatMap((row, index) =>
              index ? [{ text: "\n" }, ...row.parts] : row.parts,
          ),
);
const viewport = ref<HTMLPreElement>();
function moveTo(target: "top" | "bottom" | number) {
    const el = viewport.value;
    if (!el) return;
    if (typeof target === "number") {
        const row = el.querySelector<HTMLElement>(
            '[data-line="' + target + '"]',
        );
        if (row)
            el.scrollTop +=
                row.getBoundingClientRect().top -
                el.getBoundingClientRect().top -
                el.clientHeight / 3;
    } else {
        el.scrollTop = target === "top" ? 0 : el.scrollHeight;
    }
}
defineExpose({ moveTo });
</script>

<template>
    <pre
        ref="viewport"
        class="trace-code"
        :class="{ wrap: wrap || language === 'json' }"
        :style="
            lineNumbers
                ? {
                      '--gutter':
                          Math.max(6, String(lineNumbers.at(-1)).length + 2) +
                          'ch',
                  }
                : undefined
        "
        :aria-label="label"
        tabindex="0"
    ><code v-if="lineNumbers" class="numbered"><span v-for="(row, i) in rows" :key="lineNumbers[i]" class="code-row" :data-line="lineNumbers[i]" :data-level="row.level" :title="levelNames[row.level]+' · 第 '+lineNumbers[i]+' 行'" :class="{highlighted:lineNumbers[i]===highlighted}"><span v-for="(token, j) in row.parts" :key="j" :class="token.kind && 'token-' + token.kind">{{ token.text }}</span>{{ i + 1 === rows.length ? "" : "\n" }}</span></code><code v-else><span v-for="(token, index) in tokens" :key="index" :class="token.kind && 'token-' + token.kind">{{ token.text }}</span></code></pre>
</template>

<style scoped>
.trace-code {
    min-width: 0;
    margin: 0;
    max-height: var(--trace-height, 28rem);
    overflow: auto;
    padding: 10px 12px;
    --gutter-bg: #f3f7f8;
    background: #fff;
    color: var(--admin-ink, #17323b);
    border: 1px solid var(--admin-border, #dce7e8);
    scrollbar-color: #9eb7bc #f3f7f8;
    border-radius: 7px;
    white-space: pre;
    tab-size: 4;
    font:
        0.82rem/1.55 ui-monospace,
        SFMono-Regular,
        Consolas,
        monospace;
}

.trace-code code {
    font: inherit;
}

.trace-code.wrap {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}

.numbered {
    display: block;
    width: max-content;
    min-width: 100%;
}
.wrap .numbered {
    width: 100%;
}
.code-row {
    display: block;
    box-sizing: border-box;
    min-height: 1.55em;
    padding-inline-start: calc(var(--gutter, 6ch) + 1ch);
    white-space: inherit;
}
.code-row::before {
    content: attr(data-line);
    position: sticky;
    left: -12px;
    display: inline-block;
    background: var(--gutter-bg);
    box-shadow: inset -1px 0 #dce7e8;
    margin-left: calc(-1 * var(--gutter, 6ch) - 1ch);
    margin-right: 1ch;
    width: calc(var(--gutter, 6ch) - 1.2ch);
    padding-right: 1.2ch;
    color: #526b77;
    text-align: right;
    user-select: none;
}
.code-row[data-level="error"] {
    --gutter-bg: #ffe3e6;
    background: #fff1f2;
    color: #8c2030;
}
.code-row[data-level="warning"] {
    --gutter-bg: #ffedc3;
    background: #fff7e4;
    color: #764005;
}
.code-row[data-level="success"] {
    --gutter-bg: #d8f4e9;
    background: #edf9f4;
    color: #095e45;
}
.code-row[data-level="phase"] {
    --gutter-bg: #dbeafb;
    background: #eef5ff;
    color: #244778;
    font-weight: 600;
}
.code-row[data-level="error"]::before {
    color: #a42132;
    box-shadow: inset 3px 0 #c5404a;
}
.code-row[data-level="warning"]::before {
    color: #844702;
    box-shadow: inset 3px 0 #ce810b;
}
.code-row.highlighted {
    outline: 1px solid var(--admin-accent, #0b756e);
    outline-offset: -1px;
}
.code-row.highlighted::before {
    background: var(--admin-accent, #0b756e);
    color: #fff;
    font-weight: 700;
    box-shadow: none;
}
.trace-code ::selection {
    background: #bce5fc;
    color: #10394e;
}
.token-match {
    color: #281b00;
    background: #ffdc66;
    border-radius: 2px;
    font-weight: 700;
}
.token-key,
.token-keyword {
    color: #125594;
}
.token-string,
.token-success {
    color: #096446;
}
.token-number {
    color: #73411a;
}
.token-literal,
.token-phase {
    color: #5143a1;
}
.token-symbol {
    color: #4a6073;
}
.token-warning {
    color: #854705;
    font-weight: 600;
}
.token-error {
    color: #a3152a;
    font-weight: 650;
}
</style>
