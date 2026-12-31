<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    environmentDirectory,
    type EnvironmentDirectoryStatus,
} from "../api/toolchainResolution";
import { formatDateTime } from "../utils/dateTime";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import RefreshInterval from "./RefreshInterval.vue";

const props = defineProps<{ projectId: string }>();
const status = ref<EnvironmentDirectoryStatus>();
const error = ref("");
const busy = ref(false);
const seconds = useRefreshInterval("environment-directory", 5);

async function load(sync = false) {
    if (busy.value || (sync && status.value?.syncing)) return;
    busy.value = true;
    error.value = "";
    try {
        const result = await environmentDirectory(props.projectId, sync);
        if (!result) throw new Error("未取得可信目录状态。");
        status.value = result;
    } catch (failure) {
        status.value = undefined;
        error.value =
            failure instanceof Error ? failure.message : "无法读取可信目录。";
    } finally {
        busy.value = false;
    }
}

usePolling(
    computed(() => (status.value?.syncing ? seconds.value : 0)),
    () => load(),
);
onMounted(() => load());
</script>
<template>
    <section :aria-busy="busy" aria-label="可信工具目录">
        <div>
            <strong>可信工具目录</strong>
            <span v-if="status"
                >{{ status.entries }} 项 ·
                {{ status.platforms.join("、") || "暂无架构记录" }}</span
            >
            <span v-if="status?.convertedAt"
                >更新于 {{ formatDateTime(status.convertedAt) }}</span
            >
            <span v-if="status?.failures" class="failure"
                >最近同步有 {{ status.failures }} 项失败</span
            >
        </div>
        <div>
            <RefreshInterval
                v-if="status?.syncing"
                v-model="seconds"
                label="进度刷新"
            />
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="load()"
            >
                刷新目录状态
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="busy || status?.syncing"
                @click="load(true)"
            >
                {{ status?.syncing ? "同步中…" : "同步可信目录" }}
            </button>
        </div>
        <p v-if="error" role="alert" class="failure">{{ error }}</p>
        <p v-else-if="busy && !status" role="status">正在读取目录…</p>
        <p v-else-if="status?.syncing" role="status">
            正在同步可信目录。同步完成后请核对目标架构。
        </p>
        <p v-else-if="status?.entries === 0" role="status">
            暂无可用版本。请确认「目录与上传设置 →
            公开工具版本查询」已开启，再同步可信目录。离线时可手动添加候选镜像。
        </p>
        <p v-else>
            同步只更新版本与镜像摘要。构建需要时才下载镜像，项目授权仍需单独保存。
        </p>
        <details v-if="status?.sources?.length">
            <summary>查看各工具的版本与查询出口</summary>
            <ul>
                <li v-for="row in status.sources" :key="row.template">
                    <strong>{{ row.template }}</strong> ·
                    {{
                        row.origin
                            ? row.origin +
                              (row.proxied ? "（经代理）" : "（直连）")
                            : "查询出口不可用"
                    }}
                    <span v-if="row.failure" class="failure">{{
                        row.failure === "NO_MATCH"
                            ? "无匹配版本"
                            : "同步失败 · " + row.failure
                    }}</span>
                    <div v-else-if="!Object.keys(row.versions).length">
                        等待同步
                    </div>
                    <div
                        v-for="(versions, platform) in row.versions"
                        :key="platform"
                    >
                        {{ platform }} ·
                        {{ versions.join("、") || "无匹配版本" }}
                    </div>
                </li>
            </ul>
        </details>
        <details>
            <summary>自动选型如何使用镜像源？</summary>
            <ol>
                <li>
                    <strong>查询版本</strong>　在「工具目录 → 配置版本目录」选择
                    Docker Hub
                    官方目录或已核验的镜像站。这里的「同步可信目录」按已授权的内置模板和架构更新版本与摘要。
                </li>
                <li>
                    <strong>匹配执行环境</strong>　Worker
                    先检查当前镜像，再按顺序检查手动添加的候选镜像。仍有工具不满足要求时，才从任务入队时记录的可信目录中匹配兼容版本。
                </li>
                <li>
                    <strong>下载镜像</strong>　对可信目录中匹配的镜像，Worker
                    优先使用本地缓存，缺少时按摘要拉取。Docker Hub
                    官方镜像的下载来源在「网络与下载 → 服务连接与代理 → 网络出口
                    → Docker 镜像拉取」单独配置。
                </li>
            </ol>
        </details>
    </section>
</template>
<style scoped>
section,
div {
    display: flex;
    gap: 8px 14px;
    flex-wrap: wrap;
    align-items: center;
    min-width: 0;
    overflow-wrap: anywhere;
}
section {
    background: white;
    border-radius: 8px;
    padding: 12px;
    border: 1px solid #d9e7e6;
    color: #526a75;
    justify-content: space-between;
    font-size: 0.875rem;
}
strong {
    color: #194249;
}
details {
    width: 100%;
    line-height: 1.6;
}
summary {
    cursor: pointer;
    font-weight: 600;
    color: #145d58;
}
ol {
    margin: 8px 0 0;
    padding-inline-start: 1.4rem;
}
li + li {
    margin-top: 6px;
}
p {
    margin: 0;
    width: 100%;
    line-height: 1.6;
}
.failure {
    color: #a13c2e;
}
</style>
