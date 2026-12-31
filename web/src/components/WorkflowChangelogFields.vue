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
                <option value="UPSTREAM">自动提取公开发行说明或提交标题</option>
                <option value="COMMIT">使用本次提交标题（含私有仓库）</option>
                <option value="AI">AI 中文摘要</option>
                <option value="AI_CUSTOM">AI 中文摘要 + 自定义说明</option>
                <option value="MANUAL">手动填写（固定内容）</option>
            </select>
        </label>
        <div :id="hintId" aria-live="polite">
            <small v-if="mode === 'MANUAL'">
                每次打包都会复用同一份手填内容，留空则省略。更换上游版本时不会自动更新。
            </small>
            <template v-else-if="mode === 'COMMIT'">
                <strong>
                    提交标题会随套件向用户公开，包括私有仓库的提交标题。请确认其中没有敏感信息。
                </strong>
                <small>
                    按本次锁定的提交 SHA
                    读取提交信息的第一行，即使有发行说明也使用该标题。
                    需要认证时仅使用本次绑定的 Git 凭据。标题不会发送给
                    AI。读取失败时写入套件名称和版本。
                </small>
            </template>
            <template v-else>
                <small>
                    对 GitHub、GitLab、Gitee 或 Forgejo
                    的公开仓库，优先读取本次标签的发行说明。
                    构建分支或没有发行说明时，尝试读取本次锁定的提交标题。读不到标题时使用上游名称和标签或提交号。
                    绑定 Git 凭据或无公开来源时，仅写入套件名称和版本。
                </small>
                <small v-if="mode === 'AI' || mode === 'AI_CUSTOM'">
                    优先按项目设置的顺序选择 AI 服务，未指定时按名称选择。
                    仅发送公开发行说明或公开提交标题（最多 12000
                    个字符），计入项目调用预算。 未配置
                    AI、预算不足或生成失败时使用原文。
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
.changelog strong {
    color: #92400e;
    font-size: 14px;
    line-height: 1.5;
}
</style>
