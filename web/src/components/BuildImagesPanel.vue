<script setup lang="ts">
import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    computed,
    onActivated,
    onDeactivated,
    onMounted,
    ref,
    useTemplateRef,
} from "vue";
import {
    importBuildImage,
    listBuildImages,
    prepareBuildImage,
    type BuildImage,
    type BuildImageSettings,
} from "../api/buildImages";

import { requestErrorCode } from "../api/request";
import BuildEnvironmentStatus from "./BuildEnvironmentStatus.vue";
import NetworkCatalogDialog from "./NetworkCatalogDialog.vue";
import type { NetworkCatalog } from "../api/networkCatalog";

const emit = defineEmits<{ directory: []; network: [] }>();
const editor = ref<InstanceType<typeof NetworkCatalogDialog>>();
const catalogMessage = ref("");
function catalogSaved(value: NetworkCatalog) {
    catalogMessage.value = "已保存仓库与代理，修订 " + value.revision + "。";
    void refresh();
}
const settings = ref<BuildImageSettings>();
const image = ref("");
const targetPlatform = ref("linux/amd64");
const offlineImage = ref("");
const archiveInput = useTemplateRef<HTMLInputElement>("archiveInput");
const loading = ref(false);
const saving = ref(false);
const resolving = ref(false);
const resolved = ref<{ input: string; task: BuildImage }>();
const loadError = ref("");
const error = ref("");
const tagExample = computed(() => {
    const registries = settings.value?.registries ?? [];
    return registries.includes("docker.io")
        ? "alpine:3.21.3"
        : registries[0] + "/team/app:1.2";
});
const pending = computed(() =>
    settings.value?.images.some(
        (entry) => entry.state === "QUEUED" || entry.state === "RUNNING",
    ),
);
const states: Record<BuildImage["state"], string> = {
    QUEUED: "排队中",
    RUNNING: "正在准备",
    SUCCEEDED: "已缓存",
    FAILED: "失败",
};
const failures: Record<string, string> = {
    MIRROR_UNAVAILABLE:
        "执行节点未授权所选镜像源，请核对网络出口与 Worker 配置。",
    REGISTRY_AUTH: "仓库拒绝访问，请检查构建节点的仓库凭证。",
    REGISTRY_UNAVAILABLE: "镜像仓库暂时无法访问或请求受限，请稍后重试。",
    PULL_FAILED: "镜像下载失败，请检查仓库连接与摘要。",
    PULL_TIMEOUT: "镜像准备超时。",
    ARCHIVE_MISSING: "执行节点找不到镜像归档。",
    ARCHIVE_INVALID: "归档与镜像 ID 或镜像层摘要不一致。",
    ARCHIVE_SPACE: "执行节点磁盘空间不足。",
    LOAD_FAILED: "Docker 无法导入已校验的镜像。",
    WRONG_PLATFORM: "镜像架构与所选目标不一致。",
    VERIFY_FAILED: "无法核对本地镜像标识。",
    WORKER_ERROR: "执行端未能完成检查。",
    REGISTRY_DISABLED: "该镜像仓库已停用。",
    TIMED_OUT: "等待执行端回传超时。",
};
const registryFailures: Record<string, string> = {
    "0040093": "连接镜像仓库超时，请稍后重试。",
    "0040094": "无法解析镜像仓库或代理的主机名，请检查 DNS 配置。",
    "0040095": "无法连接镜像仓库，请检查平台网络出口。",
    "0040096": "镜像仓库或代理拒绝访问，请检查授权。",
    "0040097": "镜像仓库的 HTTPS 认证失败，请核对证书和系统时间。",
    "0040098": "镜像仓库限制了请求频率，请稍后重试。",
    "0040099": "镜像仓库暂时不可用，请稍后重试。",
    "0040100": "镜像仓库代理配置无效，请核对部署出口。",
    "0040101": "镜像仓库返回了未授权的跳转，请核对来源。",
    "0040102": "镜像仓库返回的内容或摘要未通过校验。",
    "0040103": "镜像来源或网络出口已改变，请刷新后重试。",
};

async function refresh() {
    if (loading.value || saving.value || editor.value?.visible) return;
    loading.value = true;
    loadError.value = "";
    try {
        settings.value = (await listBuildImages()) ?? undefined;
    } catch (failure) {
        loadError.value =
            failure instanceof Error ? failure.message : "无法读取镜像缓存。";
    } finally {
        loading.value = false;
    }
}

async function enqueue(reference: string, platform: string, fromInput = false) {
    if (loading.value || saving.value) return;
    resolved.value = undefined;
    const tag =
        !reference.includes("@") && !/^sha256:[a-f0-9]{64}$/.test(reference);
    if (
        tag &&
        !/^[^:]+:[^:]+$/.test(reference.slice(reference.lastIndexOf("/") + 1))
    ) {
        error.value =
            "请填写镜像名称和版本标签，例如 " + tagExample.value + "。";
        return;
    }
    saving.value = true;
    resolving.value = tag;
    error.value = "";
    try {
        const task = await prepareBuildImage(reference, platform);
        if (!task) throw new Error("平台未返回镜像准备任务，请刷新后检查。");
        showTask(task);
        if (tag) resolved.value = { input: reference, task };
        if (fromInput && reference === image.value.trim()) image.value = "";
    } catch (failure) {
        error.value =
            registryFailures[requestErrorCode(failure) ?? ""] ??
            (failure instanceof Error ? failure.message : "无法准备镜像。");
    } finally {
        resolving.value = false;
        saving.value = false;
    }
}

function showTask(task: BuildImage) {
    if (!settings.value) return;
    const otherImages = settings.value.images.filter(
        (entry) => entry.id !== task.id,
    );
    settings.value.images = [task, ...otherImages].slice(0, 50);
}

async function uploadArchive() {
    const file = archiveInput.value?.files?.[0];
    if (
        !settings.value?.offlineEnabled ||
        loading.value ||
        saving.value ||
        !file
    )
        return;
    error.value = "";
    resolved.value = undefined;
    if (file.size > settings.value.maxArchiveBytes) {
        error.value = "镜像归档超过上传上限。";
        return;
    }
    saving.value = true;
    try {
        const task = await importBuildImage(
            file,
            offlineImage.value,
            targetPlatform.value,
        );
        if (!task) return;
        showTask(task);
        offlineImage.value = "";
        if (archiveInput.value) archiveInput.value.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法上传镜像归档。";
    } finally {
        saving.value = false;
    }
}

function submit() {
    return enqueue(image.value.trim(), targetPlatform.value, true);
}

const visible = ref(true);
onMounted(refresh);
onDeactivated(() => {
    visible.value = false;
});
onActivated(() => {
    if (!visible.value) void refresh();
    visible.value = true;
});
const interval = useRefreshInterval("build-images", 5);
const environment =
    useTemplateRef<InstanceType<typeof BuildEnvironmentStatus>>("environment");
function reload() {
    void environment.value?.refresh();
    void refresh();
}
usePolling(
    computed(() => (visible.value && pending.value ? interval.value : 0)),
    refresh,
);
</script>

<template>
    <section class="card" aria-label="构建镜像缓存">
        <div class="section-head">
            <h2>构建镜像缓存</h2>
            <RefreshInterval v-model="interval" />
            <button
                type="button"
                class="secondary"
                :disabled="loading || saving"
                @click="reload"
            >
                刷新
            </button>
        </div>
        <div class="section-head">
            <h3>手动预热镜像</h3>
            <button
                type="button"
                class="secondary"
                :disabled="saving || loading"
                @click="editor?.open()"
            >
                管理仓库与代理
            </button>
        </div>
        <NetworkCatalogDialog ref="editor" @saved="catalogSaved" />
        <p v-if="catalogMessage" role="status">{{ catalogMessage }}</p>
        <details class="registry-help">
            <summary>在哪里配置镜像仓库？</summary>
            <p>
                <strong>预热仓库</strong
                >　在「管理仓库与代理」维护仓库、镜像站、备用站和 HTTP
                代理。部署未启用在线管理时，配置只读。
            </p>
            <p>
                <strong>查询版本</strong>　在「工具目录 →
                配置版本目录」管理标签和摘要的查询来源。
                备用站能拉取指定版本，也可能不支持查询完整标签列表。
            </p>
            <p>
                <strong>下载镜像</strong>　点击「配置网络」，在「服务连接与代理
                → 网络出口 → Docker 镜像拉取」选择 Docker Hub
                官方镜像的下载来源。
            </p>
            <div class="registry-actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="saving"
                    @click="emit('directory')"
                >
                    配置版本目录
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="saving"
                    @click="emit('network')"
                >
                    配置网络
                </button>
            </div>
        </details>
        <p class="muted">
            可按版本和架构分别准备多个镜像。准备成功后，可在「环境预设」填写完整镜像
            ID，或到「项目构建环境 → 项目环境适配」点「查看预热镜像」加入候选。
        </p>
        <p v-if="loadError" class="error" role="alert">{{ loadError }}</p>
        <p v-if="loading && !settings" role="status">正在读取镜像缓存…</p>
        <template v-if="settings">
            <label v-if="settings.registries.length || settings.offlineEnabled">
                镜像目标平台
                <select v-model="targetPlatform" :disabled="saving || loading">
                    <option value="linux/amd64">x86_64 · linux/amd64</option>
                    <option value="linux/arm64">ARM64 · linux/arm64</option>
                </select>
            </label>
            <template v-if="settings.registries.length">
                <p class="registry-list">
                    已启用仓库 {{ settings.registries.join("、") }}
                </p>
                <details
                    v-if="settings.mirrorRoutes?.length"
                    class="mirror-routes"
                >
                    <summary>
                        自动故障切换 · {{ settings.mirrorRoutes.length }} 条规则
                    </summary>
                    <p>
                        按下列顺序尝试主站和备用站。连接超时、限流或服务暂时不可用时切换，认证或校验失败时停止。
                    </p>
                    <ul>
                        <li
                            v-for="route in settings.mirrorRoutes"
                            :key="route.registry"
                        >
                            <strong>{{
                                route.registry === "docker.io"
                                    ? "docker.io/library/*"
                                    : route.registry
                            }}</strong>
                            <span>{{ route.hosts.join(" → ") }}</span>
                        </li>
                    </ul>
                </details>
                <form
                    class="image-form"
                    @submit.prevent="submit"
                    :aria-busy="resolving"
                >
                    <label>
                        镜像名称和版本标签（也可用摘要）
                        <input
                            v-model="image"
                            :placeholder="tagExample"
                            aria-describedby="image-input-hint"
                            autocapitalize="none"
                            autocorrect="off"
                            required
                            maxlength="512"
                            spellcheck="false"
                        />
                    </label>
                    <button type="submit" :disabled="saving || loading">
                        {{ resolving ? "正在解析…" : "预热镜像" }}
                    </button>
                </form>
                <p id="image-input-hint" class="muted">
                    输入
                    <code>{{ tagExample }}</code>，平台会按目标架构获取并锁定
                    SHA-256。也可粘贴 <code>仓库/镜像@sha256:完整摘要</code>。
                    「重新准备」沿用原摘要。要获取标签指向的新镜像，请再次输入标签。
                </p>
                <p v-if="resolved" role="status" class="image-resolved">
                    <strong>{{ resolved.input }}</strong> 已锁定
                    {{ resolved.task.targetPlatform }} 的镜像摘要
                    <code>{{ resolved.task.image }}</code>
                </p>
            </template>
            <p v-else>部署尚未启用镜像仓库。</p>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <div v-if="settings.offlineEnabled" class="image-archive">
                <h3>导入离线镜像</h3>
                <form class="image-form" @submit.prevent="uploadArchive">
                    <label>
                        Docker 归档（未压缩 tar，最大
                        {{ Math.floor(settings.maxArchiveBytes / 1048576) }}
                        MiB）
                        <input
                            ref="archiveInput"
                            type="file"
                            accept=".tar,application/x-tar"
                            required
                        />
                    </label>
                    <label>
                        完整镜像 ID
                        <input
                            v-model.trim="offlineImage"
                            pattern="sha256:[a-f0-9]{64}"
                            maxlength="71"
                            placeholder="sha256:完整镜像 ID"
                            required
                            spellcheck="false"
                        />
                    </label>
                    <button type="submit" :disabled="saving || loading">
                        导入镜像
                    </button>
                </form>
            </div>
        </template>
        <BuildEnvironmentStatus
            ref="environment"
            :refresh-seconds="interval"
            :active="visible"
        />
        <div v-if="settings?.images.length" class="image-list">
            <table>
                <thead>
                    <tr>
                        <th scope="col">镜像</th>
                        <th scope="col">结果</th>
                        <th scope="col">更新时间</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="entry in settings.images" :key="entry.id">
                        <th scope="row">
                            <small>{{ entry.targetPlatform }}</small>
                            <code>{{ entry.image }}</code>
                        </th>
                        <td>
                            {{ states[entry.state] }}
                            <small v-if="entry.failure">
                                {{ failures[entry.failure] }}
                            </small>
                            <small v-if="entry.actualImageId">
                                <code :title="entry.actualImageId">
                                    {{ entry.actualImageId.slice(0, 19) }}
                                </code>
                            </small>
                        </td>
                        <td>
                            <PlatformDateTime :value="entry.updatedAt" />
                        </td>
                        <td>
                            <button
                                v-if="
                                    entry.state === 'FAILED' ||
                                    entry.state === 'SUCCEEDED'
                                "
                                type="button"
                                class="secondary"
                                :disabled="saving || loading"
                                @click="
                                    enqueue(entry.image, entry.targetPlatform)
                                "
                            >
                                重新准备
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
</template>

<style scoped>
.registry-list,
.registry-help,
.mirror-routes,
.image-resolved,
#image-input-hint {
    overflow-wrap: anywhere;
}
.mirror-routes {
    margin-bottom: 1rem;
}
.registry-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
}
.registry-help summary,
.mirror-routes summary {
    cursor: pointer;
    font-weight: 600;
    color: #165958;
}
.mirror-routes li {
    display: grid;
    grid-template-columns: minmax(10rem, 28%) 1fr;
    gap: 0.5rem;
}
.mirror-routes ul {
    padding: 0;
}
.image-resolved {
    padding: 0.75rem;
    border-radius: 8px;
    background: #edf7f5;
    color: #165958;
}
.image-resolved code {
    display: block;
}
.image-form {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 0.75rem;
    align-items: end;
}

.image-archive .image-form {
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
}
@media (max-width: 760px) {
    .image-archive .image-form {
        grid-template-columns: 1fr;
    }
}
.image-list {
    margin-top: 1rem;
    overflow-x: auto;
}

.image-list th,
.image-list td {
    text-align: left;
    vertical-align: top;
}

.image-list code {
    overflow-wrap: anywhere;
}

.image-list small {
    display: block;
}

@media (max-width: 600px) {
    .image-form,
    .mirror-routes li {
        grid-template-columns: minmax(0, 1fr);
    }
    .mirror-routes li + li {
        margin-top: 0.75rem;
    }
}
</style>
