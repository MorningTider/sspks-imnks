<script setup lang="ts">
import { formatDateTime } from "../utils/dateTime";
import { upstreamVersionChanges } from "../utils/upstreamChanges";
import { computed, onMounted, ref } from "vue";
import WebhookStatusPanel from "./WebhookStatusPanel.vue";
import {
    listPlatformEvents,
    markPlatformEventsRead,
    type PlatformEvent,
} from "../api/platformEvents";

const category = ref("");
const items = ref<PlatformEvent[]>([]);
const busy = ref(false);
const error = ref("");
const unreadOnly = ref(false);
const unread = computed(() => items.value.filter((event) => !event.read));
const displayed = computed(() =>
    unreadOnly.value ? unread.value : items.value,
);

async function markDisplayedRead() {
    if (busy.value || !unread.value.length) return;
    busy.value = true;
    error.value = "";
    try {
        await markPlatformEventsRead(category.value, unread.value);
        items.value = (await listPlatformEvents(category.value)) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法更新已读状态。";
    } finally {
        busy.value = false;
    }
}

const categories: Record<string, string> = {
    UPSTREAM: "上游项目",
    EXTERNAL: "第三方套件源",
    OPERATIONS: "运行告警",
    PACKAGE: "套件发布",
    WORKFLOW: "流水线",
};
const outcomes: Record<string, string> = {
    DELETED: "已删除",
    RUN_DELETED: "已删除运行记录",
    AUTO_BUILD_PUBLISHED: "验证通过并自动发布",
    AUTO_PUBLICATION_HELD: "套件回退后暂停自动发布",
    AUTO_PUBLICATION_RESUMED: "已恢复套件自动发布",
    AUTO_BUILD_QUEUED: "自动构建已入队",
    AUTO_BUILD_SUPERSEDED: "旧候选已从自动队列取消",
    AUTO_BUILD_BASELINE_RECORDED: "已记录首次候选，等待后续变更",
    AUTO_BUILD_PAUSED: "自动构建和发布已暂停",
    BRANCH_REWRITTEN: "分支历史已改写",
    VERSION_DECREASED: "上游候选版本退回",
    RELEASE_ASSETS_CHANGED: "发行附件已变更",
    FIRST_SEEN: "发现首个候选",
    CANDIDATE_REVIEWED: "已确认上游变更",
    FIRST: "首次发现",
    CHANGED: "目录已变化",
    COMMIT_CHANGED: "提交已变化",
    REFERENCE_CHANGED: "引用已变化",
    NO_CANDIDATE: "暂无候选",
    RECOVERED: "恢复查询",
    ACCEPTANCE_REVIEW: "实机验收中断或结果不一致，请复核",
    ACCEPTANCE_FAILED: "实机验收失败，请查看验收任务",
    CHANNEL_ASSIGN: "已分配私有渠道",
    CHANNEL_REVOKE: "已撤销订阅",
    CHANNEL_ROLLBACK: "已回退供源",
    CHANNEL_PAUSE: "已暂停供源",
    CHANNEL_RESUME: "已恢复供源",
    CHANNEL_ROTATE: "已重置订阅地址",
    CHANNEL_BIND: "已更新订阅证书绑定",
    CHANNEL_UNBIND: "已解除订阅证书绑定",
    CHANNEL_AUTO_PAUSED: "灰度异常，已自动暂停供源",
    CHANNEL_AUTO_ROLLED_BACK: "灰度异常，已自动回退供源",
    CHANNEL_AUTO_ROLLBACK_BLOCKED: "灰度回退受阻，已暂停供源",
    FULL_CHECK_CONFIGURED: "已设置完整下载巡检预算",
    FULL_CHECK_DISABLED: "已恢复抽样巡检",
    ALERT_OPEN: "告警触发",
    ALERT_RESOLVED: "告警解除",
    FAILED: "检测失败",
    APPROVED: "审核通过",
    PUBLISHED: "已发布",
    UNLISTED: "已下架",
    WITHDRAWN: "已撤回",
    ARCHIVED: "已归档",
    DRAFT: "恢复为草稿",
    PURGING: "清理中",
    PURGED: "已清理",
};
const upstreamOutcomes: Record<string, string> = {
    ...outcomes,
    ...upstreamVersionChanges,
};
function outcomeLabel(item: PlatformEvent) {
    const labels = item.category === "UPSTREAM" ? upstreamOutcomes : outcomes;
    return labels[item.outcome] ?? item.outcome;
}
const errorMessages: Record<string, string> = {
    "0030003": "GitHub 请求限流",
    "0060012": "目录认证失败",
    "0060013": "文件认证失败",
    "0060017": "第三方套件源限流",
    "0060020": "同版本安装包冲突",
};

async function refresh() {
    busy.value = true;
    error.value = "";
    try {
        items.value = (await listPlatformEvents(category.value)) ?? [];
    } catch (failure) {
        items.value = [];
        error.value =
            failure instanceof Error ? failure.message : "无法读取平台事件。";
    } finally {
        busy.value = false;
    }
}
onMounted(refresh);
</script>

<template>
    <section class="card">
        <div class="row-actions">
            <select
                v-model="category"
                aria-label="事件分类"
                :disabled="busy"
                @change="refresh"
            >
                <option value="">全部事件</option>
                <option
                    v-for="(label, value) in categories"
                    :key="value"
                    :value="value"
                >
                    {{ label }}
                </option>
            </select>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="refresh"
            >
                {{ busy ? "正在读取…" : "刷新" }}
            </button>
            <label class="unread-toggle">
                <input v-model="unreadOnly" type="checkbox" />
                仅未读（{{ unread.length }}）
            </label>
            <button
                type="button"
                class="secondary"
                :disabled="busy || !unread.length"
                @click="markDisplayedRead"
            >
                将当前列表标为已读
            </button>
        </div>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-else-if="!busy && !displayed.length" class="empty">暂无事件。</p>
        <div v-if="displayed.length" class="events-table">
            <table>
                <thead>
                    <tr>
                        <th>对象</th>
                        <th>分类</th>
                        <th>结果</th>
                        <th>时间</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="item in displayed"
                        :key="item.category + item.id"
                    >
                        <td>
                            <strong v-if="!item.read">{{
                                item.subject
                            }}</strong>
                            <span v-else>{{ item.subject }}</span>
                            <small v-if="!item.read">未读</small>
                        </td>
                        <td>{{ categories[item.category] }}</td>
                        <td>
                            {{ outcomeLabel(item) }}
                            <small v-if="item.errorCode">{{
                                errorMessages[item.errorCode] ?? item.errorCode
                            }}</small>
                        </td>
                        <td>
                            <time
                                :datetime="
                                    new Date(item.occurredAt).toISOString()
                                "
                            >
                                {{ formatDateTime(item.occurredAt) }}
                            </time>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
    <WebhookStatusPanel />
</template>

<style scoped>
.row-actions select {
    width: auto;
    min-width: 9rem;
}
.unread-toggle {
    display: inline-flex;
    align-items: center;
    gap: 4px;
}
.events-table {
    overflow-x: auto;
    overflow-wrap: anywhere;
}
</style>
