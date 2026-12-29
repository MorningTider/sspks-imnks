<script setup lang="ts">
import { computed, useId } from "vue";
import {
    defaultChangelogMode,
    type WorkflowChangelogMode,
    type WorkflowStep,
} from "../api/upstreamWorkflow";

const props = defineProps<{ step: WorkflowStep; inLoop?: boolean }>();
const hintId = useId();
const mode = computed({
    get: () => props.step.settings?.changelogMode ?? defaultChangelogMode,
    set: (changelogMode: WorkflowChangelogMode) => {
        props.step.settings = { ...props.step.settings, changelogMode };
    },
});
</script>

<template>
    <div class="changelog">
        <label>
            <span>
                <template v-if="inLoop"
                    >{{ step.name || "生成 SPK" }} ·
                </template>
                更新日志生成方式
            </span>
            <select v-model="mode" :aria-describedby="hintId">
                <option value="UPSTREAM">自动提取上游发行说明</option>
                <option value="AI">AI 中文摘要</option>
                <option value="AI_CUSTOM">AI 中文摘要 + 自定义说明</option>
                <option value="MANUAL">手动填写（固定内容）</option>
            </select>
        </label>
        <div :id="hintId" aria-live="polite">
            <small v-if="mode === 'MANUAL'">
                每次打包都会复用同一份手填内容，留空则省略。更换上游版本时不会自动更新。
            </small>
            <template v-else>
                <small>
                    每次打包时按本次标签读取 GitHub、GitLab、Gitee 或 Forgejo
                    的公开
                    发行说明。没有正文时写入上游名称和标签，分支使用本次提交。无公开来源时写入套件名称和版本。
                </small>
                <small v-if="mode === 'AI' || mode === 'AI_CUSTOM'">
                    优先按项目设置的顺序选择 AI 服务，未指定时按名称选择。
                    仅发送公开发行说明（最多 12000 个字符），计入项目调用预算。
                    未配置 AI、预算不足或生成失败时使用原文。
                </small>
                <small v-if="mode === 'AI_CUSTOM'">
                    每次打包都会在自动生成的日志末尾追加同一份自定义说明。
                </small>
            </template>
            <small v-if="inLoop && (mode === 'MANUAL' || mode === 'AI_CUSTOM')"
                >各架构分别使用对应打包修订中的手填内容。</small
            >
        </div>
    </div>
</template>

<style scoped>
.changelog,
.changelog label,
.changelog div {
    display: grid;
    gap: 5px;
    min-width: 0;
}
.changelog small {
    color: #526975;
    font-size: 13px;
    line-height: 1.5;
}
</style>
