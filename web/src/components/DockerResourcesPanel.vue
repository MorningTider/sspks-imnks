<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import {
    readDockerLifecycle,
    reclaimImage,
    type DockerLifecycle,
    type LifecycleImage,
} from "../api/buildImages";
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatDateTime } from "../utils/dateTime";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import { capacity, poolRate } from "../utils/workerResources";
import AdminFormDialog from "./AdminFormDialog.vue";
import AdminPagination from "./AdminPagination.vue";
import RefreshInterval from "./RefreshInterval.vue";

const emit = defineEmits<{ project: [projectId: string] }>();
const preview = ref<DockerLifecycle>();
const loading = ref(false);
const saving = ref(false);
const error = ref("");
const result = ref("");
const interval = useRefreshInterval("docker-resources", 60);
const showEligible = ref(false);
const containerProjectId = ref("");
const containerProject = computed(() =>
    preview.value?.projects.find(
        (item) => item.projectId === containerProjectId.value,
    ),
);
const containerDialog = computed({
    get: () => !!containerProject.value,
    set: (open: boolean) => {
        if (!open) containerProjectId.value = "";
    },
});
const roles: Record<string, string> = {
    step: "步骤容器",
    builder: "BuildKit 后台",
};
const containerStates: Record<string, string> = {
    running: "运行中",
    exited: "已退出",
    created: "已创建",
    restarting: "重启中",
    paused: "已暂停",
    removing: "移除中",
    dead: "异常终止",
};
function inspectContainers(projectId: string) {
    containerProjectId.value = projectId;
}
const imageQuery = ref("");
const imagePage = ref(1);
const imagePageSize = 20;
const images = computed(() => {
    const query = imageQuery.value.trim().toLowerCase();
    return (preview.value?.images ?? []).filter(
        (row) =>
            (!showEligible.value || canReclaim(row)) &&
            (!query ||
                [row.image, row.actualImageId, ...row.protectedBy].some(
                    (value) => value?.toLowerCase().includes(query),
                )),
    );
});
const imagePageCount = computed(() =>
    Math.max(1, Math.ceil(images.value.length / imagePageSize)),
);
const visibleImages = computed(() => {
    const start =
        (Math.min(imagePage.value, imagePageCount.value) - 1) * imagePageSize;
    return images.value.slice(start, start + imagePageSize);
});
const poolStates = {
    READY: "已采样",
    PARTIAL: "部分采样",
    STALE: "已过期",
    UNAVAILABLE: "无法采样",
};
const reclaimStates = {
    QUEUED: "排队中",
    DISPATCHED: "已派发，等待回执",
    SUCCEEDED: "上次回收成功",
    BLOCKED: "复核未通过或镜像仍被占用",
    FAILED: "回收失败",
    EXPIRED: "已过期，未确认结果",
};
function bytes(value: number | null) {
    return value == null ? "缺测" : capacity(value);
}

async function refresh() {
    if (loading.value || saving.value) return;
    loading.value = true;
    error.value = "";
    result.value = "";
    try {
        const data = await readDockerLifecycle();
        if (!data) throw new Error("未取得资源预览，请刷新。");
        preview.value = data;
        imagePage.value = Math.min(imagePage.value, imagePageCount.value);
        if (!containerProject.value) containerProjectId.value = "";
    } catch (reason) {
        preview.value = undefined;
        containerProjectId.value = "";
        error.value =
            reason instanceof Error ? reason.message : "读取 Docker 资源失败。";
    } finally {
        loading.value = false;
    }
}

function canReclaim(row: LifecycleImage) {
    return (
        row.eligible &&
        row.protectedBy.length === 0 &&
        row.actualImageId === row.image &&
        row.preparedAt != null &&
        row.state !== "QUEUED" &&
        row.state !== "DISPATCHED"
    );
}
let closed = false;
async function reclaim(row: LifecycleImage) {
    if (
        loading.value ||
        saving.value ||
        !preview.value?.images.includes(row) ||
        !canReclaim(row) ||
        !row.actualImageId ||
        row.preparedAt == null
    )
        return;
    const target = {
        image: row.image,
        actualImageId: row.actualImageId,
        preparedAt: row.preparedAt,
    };
    saving.value = true;
    let message = "";
    try {
        const approved = await confirmAdmin({
            title: "确认回收这个执行镜像？",
            message:
                "试构建镜像 " +
                target.actualImageId +
                "。平台和 Worker 会再次核对占用。若回收成功，后续需要此镜像的任务可能要重新准备环境。",
            confirmLabel: "提交回收",
        });
        if (!approved || closed) return;
        result.value = "";
        const reply = await reclaimImage(target);
        if (!reply) throw new Error("未收到回收请求的响应，请刷新确认状态。");
        message = reply.message;
    } catch (reason) {
        preview.value = undefined;
        error.value =
            reason instanceof Error
                ? reason.message
                : "提交失败，请刷新后复核。";
        return;
    } finally {
        saving.value = false;
    }
    if (closed) return;
    await refresh();
    if (
        preview.value?.images.some(
            (item) =>
                item.actualImageId === target.actualImageId &&
                (item.state === "QUEUED" || item.state === "DISPATCHED"),
        )
    )
        result.value = message;
}

onMounted(refresh);
onBeforeUnmount(() => {
    closed = true;
});
usePolling(interval, refresh);
</script>

<template>
    <section class="card resources" :aria-busy="loading || saving">
        <header>
            <h2>Docker 资源</h2>
            <div class="controls">
                <RefreshInterval v-model="interval" />
                <button
                    class="secondary"
                    type="button"
                    @click="refresh"
                    :disabled="loading || saving"
                >
                    {{ loading ? "读取中…" : "刷新" }}
                </button>
            </div>
        </header>
        <p v-if="error" role="alert">{{ error }}</p>
        <p v-if="result" role="status">{{ result }}</p>
        <template v-if="preview">
            <h3>Worker 采样</h3>
            <p class="muted">
                只统计 Worker
                能确认归属的容器、镜像和缓存。主机采样过期或不完整时，项目用量标为缺测，回收暂停。
            </p>
            <div v-if="preview.pools.length" class="pools">
                <article
                    v-for="pool in preview.pools"
                    :key="pool.pool + '/' + pool.hostId"
                >
                    <header>
                        <strong>{{ pool.pool }}</strong>
                        <span :class="{ warning: pool.status !== 'READY' }">{{
                            poolStates[pool.status]
                        }}</span>
                    </header>
                    <small
                        >主机 {{ pool.hostId }} ·
                        {{ formatDateTime(pool.sampledAt) }}</small
                    >
                    <div>
                        容器 {{ pool.containers ?? "缺测" }} · 缓存
                        {{ bytes(pool.cacheBytes) }}
                    </div>
                </article>
            </div>
            <p v-else role="status">尚未收到 Worker 的 Docker 采样。</p>

            <h3>项目资源 · {{ preview.projects.length }}</h3>
            <p class="muted">
                残留指任务已结束、最近采样仍能看到的容器。镜像和备份按各主机记录的项目用量统计，包括独立的
                BuildKit
                后台镜像。共享镜像会计入多个项目，磁盘占用不能直接相加。缓存统计汇总各任务最后一次日志预览中的
                BuildKit 步骤，日志截断时可能不完整。
            </p>
            <div
                v-if="preview.projects.length"
                class="config-table schedule-table"
            >
                <table aria-label="项目资源">
                    <thead>
                        <tr>
                            <th scope="col">项目</th>
                            <th scope="col">任务与版本锁</th>
                            <th scope="col">容器</th>
                            <th scope="col">执行镜像与占用</th>
                            <th scope="col">BuildKit 缓存</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr
                            v-for="project in preview.projects"
                            :key="project.projectId"
                        >
                            <th scope="row">
                                <strong>{{
                                    project.projectName ||
                                    "已删除或未登记的项目"
                                }}</strong>
                                <button
                                    v-if="project.projectName"
                                    type="button"
                                    class="secondary"
                                    @click="emit('project', project.projectId)"
                                    :aria-label="
                                        '查看' +
                                        project.projectName +
                                        '的构建任务'
                                    "
                                >
                                    查看任务
                                </button>
                                <code v-else>{{ project.projectId }}</code>
                            </th>
                            <td data-label="引用">
                                <div>
                                    活跃任务 {{ project.activeTasks }} /
                                    {{ project.tasks }}
                                </div>
                                <div>
                                    当前锁 {{ project.currentLocks }} /
                                    {{ project.locks }}
                                </div>
                            </td>
                            <td data-label="容器">
                                <div>
                                    运行
                                    {{ project.runningContainers ?? "缺测" }} /
                                    {{ project.containers ?? "缺测" }}
                                </div>
                                <div
                                    :class="{
                                        warning: project.residualContainers,
                                    }"
                                >
                                    残留
                                    {{ project.residualContainers ?? "缺测" }}
                                </div>
                                <button
                                    v-if="project.containerDetails?.length"
                                    type="button"
                                    class="secondary"
                                    :aria-label="
                                        '查看' +
                                        (project.projectName ||
                                            project.projectId) +
                                        '的容器明细'
                                    "
                                    @click="
                                        inspectContainers(project.projectId)
                                    "
                                >
                                    容器明细
                                </button>
                                <small
                                    v-else-if="project.containerDetails == null"
                                    >容器明细缺测</small
                                >
                                <small v-else>本次采样无容器</small>
                            </td>
                            <td data-label="执行镜像">
                                <div>镜像 {{ bytes(project.imageBytes) }}</div>
                                <div>备份 {{ bytes(project.backupBytes) }}</div>
                                <details
                                    v-if="
                                        project.images.length ||
                                        project.observedImages.length
                                    "
                                >
                                    <summary>
                                        引用 {{ project.images.length }} · 实测
                                        {{ project.observedImages.length }}
                                    </summary>
                                    <small v-if="project.images.length"
                                        >配置引用</small
                                    >
                                    <code
                                        v-for="image in project.images"
                                        :key="image"
                                        >{{ image }}</code
                                    >
                                    <small v-if="project.observedImages.length"
                                        >实测 ID</small
                                    >
                                    <code
                                        v-for="id in project.observedImages"
                                        :key="id"
                                        >{{ id }}</code
                                    >
                                </details>
                            </td>
                            <td data-label="缓存统计">
                                <template
                                    v-if="
                                        project.cacheHits != null &&
                                        project.cacheMisses != null
                                    "
                                >
                                    <div>
                                        命中率
                                        {{
                                            poolRate(
                                                project.cacheHits,
                                                project.cacheMisses,
                                            )
                                        }}
                                    </div>
                                    <div>命中 {{ project.cacheHits }}</div>
                                    <div>未命中 {{ project.cacheMisses }}</div>
                                </template>
                                <span v-else>暂无缓存日志</span>
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <p v-else role="status">暂无项目资源记录。</p>
            <AdminFormDialog v-model="containerDialog" title="项目容器明细">
                <div v-if="containerProject" class="containers">
                    <strong>{{
                        containerProject.projectName ||
                        containerProject.projectId
                    }}</strong>
                    <p
                        v-if="containerProject.containerDetails == null"
                        role="status"
                    >
                        容器明细缺测，请核对主机采样。
                    </p>
                    <p
                        v-else-if="!containerProject.containerDetails.length"
                        role="status"
                    >
                        本次采样无容器。
                    </p>
                    <article
                        v-for="container in containerProject.containerDetails"
                        :key="container.id"
                    >
                        <header>
                            <strong>{{
                                roles[container.role] || container.role
                            }}</strong>
                            <span>{{
                                containerStates[container.state] ||
                                container.state
                            }}</span>
                        </header>
                        <dl>
                            <dt>容器 ID</dt>
                            <dd>
                                <code>{{ container.id }}</code>
                            </dd>
                            <dt>任务 ID</dt>
                            <dd>
                                <code>{{ container.taskId ?? "未上报" }}</code>
                            </dd>
                            <dt>镜像 ID</dt>
                            <dd>
                                <code>{{ container.imageId }}</code>
                            </dd>
                        </dl>
                    </article>
                </div>
            </AdminFormDialog>

            <header>
                <h3>镜像回收预览 · {{ images.length }}</h3>
                <div class="controls">
                    <input
                        type="search"
                        v-model="imageQuery"
                        @input="imagePage = 1"
                        placeholder="镜像、实测 ID 或保护原因"
                        aria-label="搜索镜像、实测 ID 或保护原因"
                    />
                    <label
                        ><input
                            type="checkbox"
                            v-model="showEligible"
                            @change="imagePage = 1"
                        />只看可回收</label
                    >
                </div>
            </header>
            <p class="muted">
                仅可回收超过
                {{ preview.retentionDays }}
                天未使用、没有受保护引用的受管试构建镜像。镜像可能共享存储层，显示的大小不代表能释放的空间。提交后请刷新查看
                Worker 回执。
            </p>
            <div v-if="images.length" class="config-table schedule-table">
                <table aria-label="镜像回收预览">
                    <thead>
                        <tr>
                            <th scope="col" class="reference">镜像与实测 ID</th>
                            <th scope="col">引用</th>
                            <th scope="col">占用与时间</th>
                            <th scope="col">保护原因与回收状态</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr
                            v-for="row in visibleImages"
                            :key="row.image + '/' + row.actualImageId"
                        >
                            <th scope="row">
                                <code>{{ row.image }}</code>
                                <small v-if="!row.actualImageId"
                                    >缺少实测 ID</small
                                >
                                <template
                                    v-else-if="row.actualImageId !== row.image"
                                >
                                    <small>实测 ID</small>
                                    <code>{{ row.actualImageId }}</code>
                                </template>
                            </th>
                            <td data-label="引用">
                                <div>项目 {{ row.projects }}</div>
                                <div>活跃任务 {{ row.activeTasks }}</div>
                                <div>
                                    当前锁 {{ row.currentLocks }} /
                                    {{ row.locks }}
                                </div>
                            </td>
                            <td data-label="占用">
                                <div>镜像 {{ bytes(row.bytes) }}</div>
                                <div>备份 {{ bytes(row.backupBytes) }}</div>
                                <small>准备或使用时间</small>
                                <div>{{ formatDateTime(row.preparedAt) }}</div>
                            </td>
                            <td data-label="回收">
                                <div v-if="row.state" class="receipt">
                                    {{ reclaimStates[row.state] }}
                                </div>
                                <div
                                    v-for="reason in row.protectedBy"
                                    :key="reason"
                                >
                                    {{ reason }}
                                </div>
                                <button
                                    type="button"
                                    v-if="canReclaim(row)"
                                    class="secondary danger-action"
                                    :disabled="loading || saving"
                                    @click="reclaim(row)"
                                >
                                    回收镜像
                                </button>
                                <span
                                    v-else-if="
                                        !row.protectedBy.length && !row.state
                                    "
                                    >暂不可回收</span
                                >
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <p v-else role="status">
                {{
                    imageQuery.trim()
                        ? "没有匹配的镜像。"
                        : showEligible
                          ? "没有可回收的镜像。"
                          : "暂无镜像记录。"
                }}
            </p>
            <AdminPagination
                v-if="imagePageCount > 1"
                label="镜像回收预览分页"
                v-model:page="imagePage"
                :page-count="imagePageCount"
                :page-size="imagePageSize"
                :total="images.length"
                :busy="loading || saving"
            />
        </template>
    </section>
</template>

<style scoped>
.resources,
.containers,
article {
    display: grid;
    min-width: 0;
    gap: 12px;
    overflow-wrap: anywhere;
}
h2,
h3,
p {
    margin: 0;
}
h3,
.resources > header:not(:first-child) {
    margin-top: 8px;
}
header,
.controls,
label {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px 14px;
}
header {
    justify-content: space-between;
}
header,
article,
.controls {
    margin: 0;
    min-width: 0;
}
header label {
    font-size: 0.875rem;
    letter-spacing: normal;
}
.controls input[type="search"] {
    min-width: 0;
    width: min(18rem, 100%);
}
.muted,
small {
    color: #536d79;
}
.warning,
[role="alert"] {
    color: #a13c2e;
}
.receipt,
[role="status"] {
    color: #145d58;
    font-weight: 600;
}
.pools {
    display: grid;
    gap: 12px;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 19rem), 1fr));
}
article {
    border: 1px solid #d9e7e6;
    border-radius: 10px;
    padding: 16px;
    gap: 8px;
}
table {
    table-layout: fixed;
    width: 100%;
    margin: 0;
}
.reference {
    width: 36%;
}
th,
td {
    vertical-align: top;
    line-height: 1.55;
}
small,
code,
th button,
td button {
    display: block;
    margin-top: 6px;
}
.containers dl {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    margin: 0;
    gap: 10px 12px;
}
.containers dt {
    color: #536d79;
    font-size: 0.875rem;
}
.containers dd,
.containers code {
    margin: 0;
}
code {
    white-space: normal;
    overflow-wrap: anywhere;
    font-size: 0.86rem;
    line-height: 1.4;
}
summary {
    cursor: pointer;
    color: #145d58;
    font-weight: 600;
}
</style>
