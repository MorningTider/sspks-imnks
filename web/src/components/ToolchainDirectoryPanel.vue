<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    cacheStatus,
    catalogSources,
    checkSource,
    routeLabel,
    type CatalogStatus,
    type CatalogSources,
    type SourceReport,
    type ToolchainPlatform,
} from "../api/toolchainResolution";

import RefreshInterval from "./RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";

const props = defineProps<{
    template: string;
    platform: ToolchainPlatform;
    automatic: string[];
}>();
const emit = defineEmits<{
    context: [source: string, route: string];
    changed: [];
    network: [];
}>();
const status = ref<CatalogStatus>();
const sources = ref<CatalogSources>();
const selected = ref("");
const report = ref<SourceReport>();
const failure = ref("");
const notice = ref("");
const pending = ref(false);
const official = "@official";
const sourcePanel = ref<HTMLDetailsElement>();
function showSources() {
    if (!sourcePanel.value) return;
    sourcePanel.value.open = true;
    sourcePanel.value.querySelector("summary")?.focus({ preventScroll: true });
    sourcePanel.value.scrollIntoView({ block: "start" });
}
const active = computed(() =>
    sources.value?.selected === official
        ? "hub.docker.com"
        : (sources.value?.mirrors[sources.value.selected] ?? "来源未授权"),
);
const enabled = computed(
    () =>
        props.automatic.includes(props.template) && props.template !== "dotnet",
);
const stages = [
    ["tags", "版本标签"],
    ["architecture", "目标架构"],
    ["digest", "清单摘要"],
    ["download", "配置与镜像层下载"],
] as const;
watch(
    () => [selected.value, props.template, props.platform],
    () => {
        report.value = undefined;
        notice.value = failure.value = "";
    },
    { flush: "sync" },
);
const seconds = useRefreshInterval("toolchain-sync", 5);
usePolling(
    computed(() => (status.value?.syncing ? seconds.value : 0)),
    () => load(),
);
async function load(sync = false) {
    if (pending.value) return;
    pending.value = true;
    failure.value = "";
    try {
        const [summary, options] = await Promise.all([
            cacheStatus(sync),
            catalogSources(),
        ]);
        if (!summary || !options) throw new Error("无法读取工具目录状态。");
        status.value = summary;
        if (
            sources.value &&
            sources.value.selected !== options.selected &&
            !notice.value
        )
            emit("changed");
        if (!sources.value || sources.value.selected !== options.selected)
            selected.value = options.selected;
        sources.value = options;
        emit("context", active.value, routeLabel(summary.route));
    } catch (e) {
        failure.value = e instanceof Error ? e.message : "读取目录状态失败";
    } finally {
        pending.value = false;
    }
}
async function verify(apply: boolean) {
    if (pending.value) return;
    const id = selected.value;
    const template = props.template;
    const target = props.platform;
    pending.value = true;
    failure.value = notice.value = "";
    report.value = undefined;
    try {
        const result = await checkSource(id, template, target, apply);
        if (!result) throw new Error("没有收到目录检测结果");
        if (
            template === props.template &&
            target === props.platform &&
            id !== official
        )
            report.value = result;
        if (apply && !result.failure) {
            notice.value =
                "版本目录已切换，请重新预览。已保存的流水线不会被改写。";
            emit("changed");
        }
    } catch (e) {
        failure.value = e instanceof Error ? e.message : "目录检查失败";
    } finally {
        pending.value = false;
        if ((apply && notice.value) || status.value?.syncing) await load();
    }
}
function time(value: number | null) {
    return value
        ? new Date(value).toLocaleString("zh-CN", { hour12: false })
        : "暂无";
}
onMounted(() => load());
defineExpose({ load, showSources });
</script>
<template>
    <section class="directory card">
        <header class="bar">
            <h2>版本目录与本地缓存</h2>
            <div class="links">
                <RefreshInterval
                    v-if="status?.syncing"
                    v-model="seconds"
                    label="进度刷新"
                />
                <button
                    v-if="sources"
                    type="button"
                    class="secondary"
                    @click="showSources"
                >
                    配置版本目录
                </button>
                <button
                    type="button"
                    class="secondary"
                    @click="emit('network')"
                >
                    配置网络
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="pending"
                    @click="load()"
                >
                    刷新状态
                </button>
                <button
                    type="button"
                    :disabled="pending || status?.syncing"
                    @click="load(true)"
                >
                    {{ status?.syncing ? "同步中…" : "同步目录" }}
                </button>
            </div>
        </header>
        <template v-if="status && sources">
            <dl>
                <div>
                    <dt>Docker 版本目录</dt>
                    <dd>{{ active }}</dd>
                </div>
                <div>
                    <dt>查询出口</dt>
                    <dd>{{ routeLabel(status.route) }}</dd>
                </div>
                <div>
                    <dt>有效缓存 / 可离线复用</dt>
                    <dd>{{ status.fresh }} / {{ status.stale }}</dd>
                </div>
                <div>
                    <dt>最近核验</dt>
                    <dd>{{ time(status.lastVerifiedAt) }}</dd>
                </div>
            </dl>
            <p class="muted">
                优先使用 {{ status.ttlMinutes }} 分钟内的匹配结果。{{
                    status.offlineHours
                        ? "临时网络故障时，可复用核验后 " +
                          status.offlineHours +
                          " 小时内的过期记录。"
                        : "过期后必须重新联网核验。"
                }}首次同步会查询已启用的模板和架构。{{
                    status.lastSyncAt
                        ? "上次同步 " +
                          time(status.lastSyncAt) +
                          "，失败 " +
                          status.lastFailures +
                          " 次。"
                        : ""
                }}
            </p>
            <details ref="sourcePanel">
                <summary>检测与切换镜像源</summary>
                <p class="muted">
                    目录决定版本对应的摘要，镜像拉取出口单独配置。检测读取标签、多架构清单、配置文件并试读最小镜像层。超过
                    8 MiB 的层只读前 64 KiB，完整镜像由 Worker
                    拉取核验。只可选择部署授权的来源。
                </p>
                <div class="controls">
                    <label
                        >Docker 版本目录<select
                            v-model="selected"
                            :disabled="pending"
                        >
                            <option :value="official">
                                官方 · hub.docker.com
                            </option>
                            <option
                                v-for="(host, id) in sources.mirrors"
                                :key="id"
                                :value="id"
                            >
                                {{ id }} · {{ host }}
                            </option>
                        </select></label
                    >
                    <button
                        type="button"
                        v-if="selected !== official"
                        class="secondary"
                        :disabled="pending || !enabled"
                        @click="verify(false)"
                    >
                        检测能力
                    </button>
                    <button
                        type="button"
                        :disabled="
                            pending ||
                            selected === sources.selected ||
                            (selected !== official && !enabled)
                        "
                        @click="verify(true)"
                    >
                        {{
                            selected === official
                                ? "恢复官方目录"
                                : "核验并启用"
                        }}
                    </button>
                </div>
                <p v-if="selected !== official" class="muted">
                    {{
                        enabled
                            ? "按上方 " +
                              template +
                              " · " +
                              platform +
                              " 核验。"
                            : "请先选择支持公开查询的 Docker 模板和目标架构。"
                    }}
                </p>
                <p
                    v-else-if="!Object.keys(sources.mirrors).length"
                    class="muted"
                >
                    目前只有官方目录。请按下方说明登记可直连的镜像站。
                </p>
                <details class="registration">
                    <summary>如何登记镜像站（SPK_TOOLCHAIN_MIRRORS）</summary>
                    <p>
                        在平台的启动环境中登记可信 HTTPS 主机。Mac
                        单机版使用安装目录下的 <code>config.env</code>，每行以
                        <code>export</code> 开头。以下域名仅作示例。
                    </p>
                    <pre>
export SPK_TOOLCHAIN_MIRRORS=edge=https://registry.example.org
export SPK_TOOLCHAIN_CDN_HOSTS=edge=cdn.example.org</pre>
                    <p>
                        多站用逗号分隔。只有文件下载跳转时才填写对应的 CDN
                        域名。重启平台后，选择模板、架构和镜像站，点击「检测能力」，通过后再「核验并启用」。切换版本目录不会修改
                        Docker 引擎配置。
                    </p>
                </details>
                <div v-if="report" class="stages" role="status">
                    <span v-for="([key, title], i) in stages" :key="key"
                        >{{ title }} ·
                        {{
                            report[key]
                                ? "通过"
                                : i === 0 || report[stages[i - 1][0]]
                                  ? "失败"
                                  : "未检测"
                        }}</span
                    ><strong>{{ report.version }}</strong>
                </div>
                <p v-if="report?.failure" class="error" role="alert">
                    {{ report.failure }}
                </p>
            </details>
        </template>
        <p role="alert" class="error" v-if="failure">{{ failure }}</p>
        <p role="status" v-if="notice">{{ notice }}</p>
    </section>
</template>
<style scoped>
.directory {
    display: grid;
    gap: 16px;
    min-width: 0;
    overflow-wrap: anywhere;
}
.directory :is(p, h2, dd, dl) {
    margin: 0;
}
dl {
    display: grid;
    gap: 16px;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 210px), 1fr));
    background: var(--soft, #f2f8f7);
    border-radius: 8px;
    padding: 16px;
}
dt {
    font-size: 13px;
    color: var(--muted);
}
dd {
    font-weight: 650;
    padding-top: 6px;
}
.controls,
.stages {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 12px;
    margin: 12px 0;
}
.controls label {
    min-width: 0;
    max-width: 100%;
}
.stages span {
    padding: 6px;
    background: var(--soft, #f2f8f7);
    border-radius: 4px;
}
details summary {
    cursor: pointer;
    margin-bottom: 12px;
}
.directory details {
    scroll-margin-top: 80px;
    min-width: 0;
}
.registration {
    padding: 12px;
    background: var(--soft, #f2f8f7);
    border-radius: 8px;
    margin: 12px 0;
}
.registration pre {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
