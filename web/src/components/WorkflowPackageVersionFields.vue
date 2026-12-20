<script setup lang="ts">
import { computed } from "vue";
import type { WorkflowStep } from "../api/upstreamWorkflow";

const props = defineProps<{ step: WorkflowStep; source?: string | null }>();
const tagged = computed(() =>
    ["RELEASE", "TAG", "LATEST_TAG"].includes(props.source ?? ""),
);
const fromTag = computed({
    get: () => props.step.versionFromTag === true,
    set: (enabled: boolean) => {
        props.step.versionFromTag = enabled;
        if (!enabled && props.step.settings?.incrementRevision)
            increment.value = false;
    },
});
const increment = computed({
    get: () => props.step.settings?.incrementRevision === true,
    set: (enabled: boolean) => {
        props.step.settings = {
            ...props.step.settings,
            incrementRevision: enabled || null,
        };
    },
});
</script>
<template>
    <template v-if="step.kind === 'BUILD_SPK' || step.kind === 'PACKAGE_SPK'">
        <label v-if="tagged" class="schedule-switch"
            ><input type="checkbox" v-model="fromTag" />使用上游标签作为 SPK
            版本</label
        >
        <label
            v-if="source === 'BRANCH' || (tagged && fromTag)"
            class="schedule-switch"
        >
            <input type="checkbox" v-model="increment" />
            {{
                tagged
                    ? "在标签版本后递增 SPK 修订号"
                    : "按分支提交递增 SPK 修订号"
            }}
        </label>
        <small v-if="tagged && fromTag">
            {{
                increment
                    ? "标签 v1.2.3 从 1.2.3-1 开始，v1.2.3-r42 从 1.2.3-42 开始。已占用的修订号自动跳过。更改组包配置或源码提交后递增，补试沿用原号。"
                    : "从本次 Git 标签取版本号，例如 v1.2.3-r42 对应 1.2.3-42。同版本需要更换图标或重新组包时，请启用修订号。"
            }}
        </small>
        <small v-if="source === 'BRANCH' && increment"
            >配方版本如
            1.0-1。新提交从该修订号或下一可用号开始，补试沿用原号。更改流水线执行配置会分配新号。</small
        >
    </template>
</template>
