<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { latestBuildCandidate } from "../api/buildTasks";
import { request } from "../api/request";
import type { AcceptanceModule } from "../types/autoAcceptance";
import { moduleLabels, parsePolicy } from "../utils/autoAcceptance";
import { onboardingReview, type ReviewSource } from "../utils/onboardingReview";

const props = defineProps<{ projectId: string; disabled?: boolean }>();
const model = defineModel<string>({ required: true });
const selected = ref<AcceptanceModule[]>([]);
const busy = ref(false);
const error = ref("");
const notice = ref("");
const report = ref<(ReviewSource & { commitSha: string }) | null>(null);
const suggestions = computed(
    () => report.value && onboardingReview(report.value),
);
let generation = 0;

function reset() {
    generation++;
    selected.value = [];
    report.value = null;
    busy.value = false;
    error.value = "";
    notice.value = "";
}
watch(() => props.projectId, reset, { flush: "sync" });

async function readSuggestions() {
    const id = props.projectId;
    if (!id || busy.value || props.disabled) return;
    reset();
    const current = generation;
    busy.value = true;
    try {
        const candidate = await latestBuildCandidate(id);
        if (generation !== current) return;
        if (!candidate?.commitSha || !candidate.checkedAt)
            throw new Error("请先在「上游资源」检测项目版本，分析对应提交。");
        const query = new URLSearchParams({ commitSha: candidate.commitSha });
        const saved = await request<{
            analysis?: ReviewSource & { commitSha: string };
            errorMessage?: string;
            errorCode?: string;
        }>(
            "/api/admin/upstream/projects/" +
                encodeURIComponent(id) +
                "/analysis?" +
                query,
        );
        if (generation !== current) return;
        if (
            saved?.errorCode ||
            saved?.errorMessage ||
            saved?.analysis?.commitSha !== candidate.commitSha
        )
            throw new Error(
                "当前提交没有可用的仓库分析，请在「上游资源」重新分析。",
            );
        report.value = saved.analysis;
    } catch (failure) {
        if (generation === current)
            error.value =
                failure instanceof Error
                    ? failure.message
                    : "读取仓库分析失败。";
    } finally {
        if (generation === current) busy.value = false;
    }
}

function applySuggestions() {
    if (props.disabled || busy.value || !suggestions.value) return;
    error.value = "";
    notice.value = "";
    const modules = suggestions.value.checks
        .flatMap((check) => check.modules)
        .filter((name) => selected.value.includes(name));
    if (!modules.length) return;
    try {
        const draft = parsePolicy(model.value);
        const required = [...new Set([...(draft.required ?? []), ...modules])];
        model.value = JSON.stringify({ ...draft, required }, null, 2);
        selected.value = [];
        notice.value = "已合并到草稿，请核对运行参数与验收模式后保存。";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "请先修正策略草稿。";
    }
}
</script>

<template>
    <section aria-label="仓库验收建议" class="suggested-checks">
        <button
            type="button"
            class="secondary"
            :disabled="!projectId || disabled || busy"
            @click="readSuggestions"
        >
            {{ busy ? "读取中…" : "读取仓库建议" }}
        </button>
        <p v-if="error" role="alert">{{ error }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <fieldset v-if="report && suggestions" :disabled="disabled || busy">
            <legend>
                已分析提交 · <code>{{ report.commitSha.slice(0, 12) }}</code>
            </legend>
            <p>
                选择要加入项目策略的必测项。端口、数据路径和接口请求需单独核实，合并后保留当前模式和其他设置。
            </p>
            <div
                v-for="group in suggestions.checks"
                :key="group.modules[0]"
                class="recommendation"
            >
                <label class="check" v-for="key in group.modules" :key="key">
                    <input type="checkbox" v-model="selected" :value="key" />
                    {{ moduleLabels[key] }}
                </label>
                <span>{{ group.evidence }}</span>
            </div>
            <button
                type="button"
                :disabled="!selected.length"
                @click="applySuggestions"
            >
                将所选必测项加入草稿
            </button>
        </fieldset>
    </section>
</template>

<style scoped>
.suggested-checks fieldset {
    margin: 0.75rem 0;
    min-width: 0;
}
.recommendation {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 0.4rem 1rem;
    margin-bottom: 0.8rem;
}
.recommendation label {
    display: inline-flex;
    align-items: center;
    gap: 0.3rem;
}
.recommendation input {
    width: auto;
}
</style>
