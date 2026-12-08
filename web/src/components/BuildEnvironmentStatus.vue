<script setup lang="ts">
import PlatformDateTime from "./PlatformDateTime.vue";
import { onMounted, onUnmounted, ref } from "vue";
import {
    getBuildEnvironment,
    type BuildEnvironment,
    type BuildEnvironmentState,
} from "../api/buildEnvironment";

const environment = ref<BuildEnvironment>();
const failed = ref(false);
let pending = false;
let timer: number | undefined;

const states: Record<BuildEnvironmentState, string> = {
    READY: "预检通过",
    DISK_LOW: "工作目录剩余磁盘空间不足",
    MEMORY_LOW: "构建节点可用内存不足",
    MEMORY_UNAVAILABLE: "无法读取构建节点可用内存",
    DOCKER_UNAVAILABLE: "Docker 不可用",
    BUILD_TOOLS_UNAVAILABLE: "构建工具缺失或不可执行",
    DEPENDENCY_CACHE_UNAVAILABLE: "构建依赖缓存目录不可用",
    WORKSPACE_UNAVAILABLE: "构建工作目录或锁不可用",
    INVALID_CONFIGURATION: "资源预检配置无效",
    ROOT_ACCOUNT: "构建工具须由非 root 服务账号运行",
    NO_RESPONSE: "未收到构建工具预检结果",
};
const number = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 1 });

function formatSpace(bytes: number) {
    return `${number.format(bytes / 1073741824)} GiB`;
}

async function refresh() {
    if (pending) return;
    pending = true;
    try {
        environment.value = (await getBuildEnvironment()) ?? undefined;
        failed.value = false;
    } catch {
        failed.value = true;
    } finally {
        pending = false;
    }
}

onMounted(() => {
    void refresh();
    timer = window.setInterval(refresh, 15000);
});
onUnmounted(() => window.clearInterval(timer));
</script>

<template>
    <p v-if="failed" class="muted">暂时无法读取构建环境预检。</p>
    <p v-else-if="environment" class="environment-status">
        <span>
            {{
                environment.executor === "JAVA_LOCAL"
                    ? "Java 本地调度"
                    : "HTTP Worker"
            }}
        </span>
        <template v-if="environment.state">
            <strong>{{ states[environment.state] }}</strong>
            <span
                v-if="
                    environment.freeBytes != null &&
                    environment.minimumFreeBytes != null
                "
                class="muted"
            >
                磁盘可用 {{ formatSpace(environment.freeBytes) }}，要求
                {{ formatSpace(environment.minimumFreeBytes) }}
            </span>
            <span
                v-if="
                    environment.availableMemoryBytes != null &&
                    environment.minimumAvailableMemoryBytes != null
                "
                class="muted"
            >
                内存可用
                {{ formatSpace(environment.availableMemoryBytes) }}，要求
                {{ formatSpace(environment.minimumAvailableMemoryBytes) }}
            </span>
            <span v-if="environment.checkedAt" class="muted">
                {{ environment.stale ? "上次预检" : "最近预检" }}
                <PlatformDateTime :value="environment.checkedAt" />
            </span>
        </template>
        <span v-else class="muted">平台启动后尚未收到预检报告</span>
    </p>
</template>

<style scoped>
.environment-status {
    display: flex;
    flex-wrap: wrap;
    gap: 0.35rem 0.9rem;
}
</style>
