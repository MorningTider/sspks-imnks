<script setup lang="ts">
import { computed } from "vue";
import { levelNames, logLevel, markMatches } from "../utils/buildLog";
const props = defineProps<{ text: string; keyword: string }>();
const lines = computed(() =>
    props.text.split(/\r?\n/).map((line) => ({
        level: logLevel(line),
        parts: markMatches(line, props.keyword),
    })),
);
</script>
<template>
    <div class="log-text">
        <div v-for="(line, i) in lines" :key="i" :data-level="line.level">
            <strong>{{ levelNames[line.level] }}</strong>
            <code
                ><template v-for="(part, index) in line.parts" :key="index"
                    ><mark v-if="index % 2">{{ part }}</mark
                    ><template v-else>{{ part }}</template></template
                ></code
            >
        </div>
    </div>
</template>
<style scoped>
.log-text {
    min-width: 0;
}
.log-text > div {
    --ink: #41596d;
    --tint: #edf2f6;
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    align-items: start;
    gap: 9px;
    color: var(--ink);
    padding: 3px 0;
}
.log-text [data-level="error"] {
    --ink: #a42132;
    --tint: #ffe3e5;
}
.log-text [data-level="success"] {
    --ink: #096846;
    --tint: #d9f5e8;
}
.log-text [data-level="warning"] {
    --ink: #8b4b06;
    --tint: #fff0cc;
}
.log-text [data-level="phase"] {
    --ink: #5143a1;
    --tint: #ece8ff;
}
strong {
    background: var(--tint);
    padding: 2px 6px;
    border-radius: 4px;
    font: 600 0.74rem/1.45 system-ui;
}
code {
    font:
        0.85rem/1.65 ui-monospace,
        SFMono-Regular,
        Consolas,
        monospace;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
mark {
    background: #ffdc66;
    color: #281b00;
    border-radius: 2px;
    font-weight: bold;
}
</style>
