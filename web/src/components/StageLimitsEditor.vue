<script setup lang="ts">
import { stageLimits, type StageLimits } from "../api/buildTasks";
const props = defineProps<{ value: StageLimits }>();
function update(key: keyof StageLimits, event: Event) {
    const input = event.target as HTMLInputElement;
    props.value[key] = input.value === "" ? null : input.valueAsNumber;
}
</script>
<template>
    <details class="budgets">
        <summary>
            步骤额度 ·
            {{ stageLimits.filter(([key]) => value[key] != null).length }}
            项覆盖
        </summary>
        <p>
            Linux amd64 / arm64 · 空白继承平台额度。总时限优先。BuildKit
            步骤设置作用于客户端，构建器沿用平台限制。
        </p>
        <div>
            <label v-for="[key, label, min, max] in stageLimits" :key="key"
                >{{ label
                }}<input
                    type="number"
                    :value="value[key] ?? ''"
                    :min="min"
                    :max="max"
                    :placeholder="min + '–' + max"
                    @input="update(key, $event)"
            /></label>
        </div>
    </details>
</template>
<style scoped>
.budgets {
    grid-column: 1/-1;
    width: 100%;
    min-width: 0;
}
.budgets div {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 150px), 1fr));
    gap: 10px;
}
.budgets input {
    width: 100%;
    min-width: 0;
}
</style>
