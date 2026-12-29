<script setup lang="ts">
import { moduleLabels } from "../utils/autoAcceptance";
import type { onboardingReview } from "../utils/onboardingReview";

defineProps<{ review: ReturnType<typeof onboardingReview> }>();
defineEmits<{ acceptance: [] }>();
</script>

<template>
    <section class="onboarding-review" aria-label="接入复核">
        <div v-if="review.issues.length" role="status">
            <strong>启用前需要确认</strong>
            <ul>
                <li v-for="issue in review.issues" :key="issue">{{ issue }}</li>
            </ul>
        </div>
        <details>
            <summary>验收建议 · {{ review.checks.length }} 组</summary>
            <ul>
                <li v-for="check in review.checks" :key="check.modules[0]">
                    <strong>{{
                        check.modules.map((key) => moduleLabels[key]).join("、")
                    }}</strong>
                    {{ check.evidence }}
                </li>
            </ul>
            <p>
                建议来自本次提交，未写入项目。流水线按项目已保存的验收策略执行，未配置时使用自动模式。
            </p>
            <button
                type="button"
                class="secondary"
                @click="$emit('acceptance')"
            >
                查看自动验收策略
            </button>
        </details>
    </section>
</template>

<style scoped>
.onboarding-review {
    display: grid;
    gap: 0.6rem;
    min-width: 0;
    overflow-wrap: anywhere;
}
.onboarding-review summary {
    cursor: pointer;
    font-weight: 650;
}
.onboarding-review ul {
    padding-inline-start: 1.25rem;
    margin-block: 0.5rem;
}
.onboarding-review li + li {
    margin-top: 0.35rem;
}
.onboarding-review p {
    margin: 0 0 0.6rem;
}
</style>
