<script setup lang="ts">
import { onMounted, ref } from "vue";
import { listPlatformEvents, type PlatformEvent } from "../api/platformEvents";

const category = ref("");
const items = ref<PlatformEvent[]>([]);
const busy = ref(false);
const error = ref("");
const categories: Record<string, string> = {
    UPSTREAM: "上游项目",
    EXTERNAL: "第三方套件源",
    PACKAGE: "套件发布",
};
const outcomes: Record<string, string> = {
    FIRST_SEEN: "发现首个候选",
    FIRST: "首次发现",
    CHANGED: "目录已变化",
    COMMIT_CHANGED: "提交已变化",
    REFERENCE_CHANGED: "引用已变化",
    NO_CANDIDATE: "暂无候选",
    RECOVERED: "恢复查询",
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
        </div>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-else-if="!busy && !items.length" class="empty">暂无事件。</p>
        <div v-if="items.length" class="events-table">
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
                    <tr v-for="item in items" :key="item.category + item.id">
                        <td>{{ item.subject }}</td>
                        <td>{{ categories[item.category] }}</td>
                        <td>
                            {{ outcomes[item.outcome] ?? item.outcome }}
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
                                {{ new Date(item.occurredAt).toLocaleString() }}
                            </time>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
</template>

<style scoped>
.row-actions select {
    width: auto;
    min-width: 9rem;
}
.events-table {
    overflow-x: auto;
    overflow-wrap: anywhere;
}
</style>
