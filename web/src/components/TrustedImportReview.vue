<script setup lang="ts">
import type { TrustedReview } from "../api/trustedImport";
import { scopeLabels, statusLabels } from "../utils/autoAcceptance";
import PlatformDateTime from "./PlatformDateTime.vue";

defineProps<{ review: TrustedReview }>();

const statuses: Record<TrustedReview["status"], string> = {
    RUNNING: "核验中",
    VERIFIED: "待人工审核",
    FAILED: "核验失败",
    APPROVED: "已授权",
    REVOKED: "已撤销",
    STALE: "凭据过期，需重新核验",
};
</script>

<template>
    <article>
        <strong :data-status="review.status">{{
            statuses[review.status] ?? review.status
        }}</strong>
        <span>
            · {{ review.actor }} 提交于
            <PlatformDateTime :value="review.createdAt"
        /></span>
        <p v-if="review.message">{{ review.message }}</p>
        <dl class="version-facts">
            <dt>核验目标</dt>
            <dd>
                {{ review.model }} · {{ review.arch }} · DSM
                {{ review.firmware }}
            </dd>
            <dt>来源</dt>
            <dd>{{ review.source }}</dd>
            <template v-if="review.scope">
                <dt>验收范围</dt>
                <dd>
                    {{ scopeLabels[review.scope] ?? review.scope
                    }}<span v-if="review.scope === 'REPLAY'"
                        >，未验证跨版本迁移</span
                    >
                </dd>
            </template>
            <dt>SHA-256</dt>
            <dd>
                <code>{{ review.sha256 }}</code>
            </dd>
            <template v-if="review.reviewer">
                <dt>审核人</dt>
                <dd>
                    {{ review.reviewer }} ·
                    <PlatformDateTime :value="review.reviewedAt" />
                </dd>
            </template>
            <template v-if="review.revokedBy">
                <dt>撤销人</dt>
                <dd>
                    {{ review.revokedBy }} ·
                    <PlatformDateTime :value="review.revokedAt" />
                </dd>
            </template>
        </dl>
        <ul v-if="review.checks.length">
            <li v-for="check in review.checks" :key="check.id">
                <b
                    >{{ check.id }} ·
                    {{ statusLabels[check.status] ?? check.status }}</b
                >
                {{ check.detail }}
            </li>
        </ul>
    </article>
</template>

<style scoped>
article {
    margin-top: 12px;
    border-left: 3px solid #c0d7d7;
    padding-left: 12px;
}
strong {
    color: #764d12;
}
strong[data-status="APPROVED"] {
    color: #086456;
}
strong:is([data-status="FAILED"], [data-status="REVOKED"]) {
    color: #962b24;
}
dl.version-facts {
    margin: 10px 0;
}
ul {
    margin: 8px 0 0;
    padding-left: 1.2em;
}
li + li {
    margin-top: 6px;
}
</style>
