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

import ToolchainMirrorEditor from "./ToolchainMirrorEditor.vue";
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
const checking = ref("");
const editor = ref<InstanceType<typeof ToolchainMirrorEditor>>();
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
const managed = computed(() =>
    sources.value?.managed?.find((item) => item.id === selected.value),
);
const current = computed(() => selected.value === sources.value?.selected);
const templates = computed(() =>
    props.automatic.filter((item) => item !== "dotnet"),
);
function defaultTemplate() {
    return templates.value.includes(props.template)
        ? props.template
        : (templates.value[0] ?? "");
}
// 核验可独立于上方预览进行，切换核验目标不重置预览中的版本约束。
const probeTemplate = ref(defaultTemplate());
const probePlatform = ref(props.platform);
watch([() => props.template, templates], () => {
    probeTemplate.value = defaultTemplate();
});
watch(
    () => props.platform,
    (value) => {
        probePlatform.value = value;
    },
);
const blocked = computed(() => {
    if (selected.value === official) return "";
    if (!probeTemplate.value)
        return "当前没有可检测的 Docker Hub 模板。请先启用公开查询。";
    if (managed.value && status.value?.route !== "direct")
        return "平台添加的镜像站仅支持直连。请在「配置网络」将工具版本目录出口切换为直连。";
    return "";
});
const stages = [
    ["tags", "版本标签"],
    ["architecture", "目标架构"],
    ["digest", "清单摘要"],
    ["download", "配置与镜像层下载"],
] as const;
watch(
    [
        selected,
        probeTemplate,
        probePlatform,
        () => managed.value?.revision,
        () => status.value?.route,
    ],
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
async function load(sync = false, preferred?: string) {
    if (pending.value || editor.value?.visible) return;
    pending.value = true;
    failure.value = "";
    try {
        const [summary, options] = await Promise.all([
            cacheStatus(sync),
            catalogSources(),
        ]);
        if (!summary || !options) throw new Error("无法读取工具目录状态。");
        status.value = summary;
        const previous = sources.value;
        sources.value = options;
        const changed = previous && previous.selected !== options.selected;
        if (changed) emit("changed");
        const choice =
            preferred ??
            (!previous || changed ? options.selected : selected.value);
        selected.value =
            Object.hasOwn(options.mirrors, choice) || choice === official
                ? choice
                : official;
        emit("context", active.value, routeLabel(summary.route));
    } catch (e) {
        failure.value = e instanceof Error ? e.message : "读取目录状态失败";
    } finally {
        pending.value = false;
    }
}
async function saved(id?: string) {
    report.value = undefined;
    await load(false, id ?? sources.value?.selected);
    notice.value = id
        ? "已保存镜像站 " + id + "，当前版本目录保持不变。"
        : "已删除镜像站。";
}
async function verify(apply: boolean) {
    if (pending.value || blocked.value || (apply && current.value)) return;
    const id = selected.value;
    const template = probeTemplate.value;
    const target = probePlatform.value;
    checking.value =
        id === official
            ? "正在恢复官方目录…"
            : apply
              ? "正在核验镜像站，通过后将启用…"
              : "正在检测镜像站能力…";
    pending.value = true;
    failure.value = notice.value = "";
    report.value = undefined;
    try {
        const result = await checkSource(
            id,
            template,
            target,
            apply,
            managed.value?.revision ?? 0,
        );
        if (!result) throw new Error("没有收到目录检测结果");
        if (
            template === probeTemplate.value &&
            target === probePlatform.value &&
            id !== official
        )
            report.value = result;
        if (apply && !result.failure && (id === official || result.download)) {
            // 切换已经完成，即使随后的状态读取失败，也要清除上个来源的预览。
            if (sources.value) sources.value.selected = id;
            emit("changed");
            notice.value =
                "版本目录已切换，请重新预览。已保存的流水线不会被改写。";
        }
    } catch (e) {
        failure.value = e instanceof Error ? e.message : "目录检查失败";
    } finally {
        pending.value = false;
        checking.value = "";
        if (apply && notice.value) await load();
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
                <strong>查版本</strong>　点「配置版本目录」为 Docker Hub
                模板选择提供标签和摘要的站点。可登记多个站点，每次启用一个。切换后，可在「项目环境适配」点「同步可信目录」更新候选版本。
                <br />
                <strong>下载镜像</strong>　点「配置网络」，在「网络出口 → Docker
                镜像拉取」选择下载来源。切换版本目录不会改变 Worker 的拉取地址。
            </p>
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
                <summary>镜像站管理</summary>
                <div class="controls">
                    <label class="host"
                        >Docker 版本目录
                        <select v-model="selected" :disabled="pending">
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
                        </select>
                    </label>
                    <button
                        type="button"
                        :disabled="pending"
                        @click="editor?.start()"
                    >
                        新增镜像站
                    </button>
                    <template v-if="managed && !current">
                        <button
                            type="button"
                            class="secondary"
                            :disabled="pending"
                            @click="editor?.start(managed)"
                        >
                            编辑镜像站
                        </button>
                        <button
                            type="button"
                            class="secondary danger-action"
                            :disabled="pending"
                            @click="editor?.start(managed, true)"
                        >
                            删除镜像站
                        </button>
                    </template>
                    <button
                        v-if="selected === official && !current"
                        type="button"
                        class="secondary"
                        :disabled="pending"
                        @click="verify(true)"
                    >
                        恢复官方目录
                    </button>
                </div>
                <p class="source">
                    <strong>{{ current ? "使用中" : "未启用" }}</strong>
                    <template v-if="selected === official"
                        >Docker Hub 官方目录</template
                    >
                    <template v-else-if="managed">
                        平台管理 · 仅直连
                        <span v-if="managed.cdn"
                            >下载 CDN · {{ managed.cdn }}</span
                        >
                        <span v-if="current"
                            >切换至其他目录后可编辑或删除。</span
                        >
                    </template>
                    <template v-else
                        >部署配置 · 只读，可新增其他镜像站。</template
                    >
                </p>
                <p v-if="!Object.keys(sources.mirrors).length" class="muted">
                    点击「新增镜像站」填写地址，保存后即可核验，无需重启平台。
                </p>
                <div v-if="selected !== official" class="controls probe">
                    <label
                        >检测模板
                        <select
                            v-model="probeTemplate"
                            :disabled="pending || !templates.length"
                        >
                            <option v-if="!templates.length" value="">
                                暂无可用模板
                            </option>
                            <option
                                v-for="item in templates"
                                :key="item"
                                :value="item"
                            >
                                {{ item }}
                            </option>
                        </select>
                    </label>
                    <label
                        >检测架构
                        <select v-model="probePlatform" :disabled="pending">
                            <option value="linux/amd64">
                                x86_64 · linux/amd64
                            </option>
                            <option value="linux/arm64">
                                ARM64 · linux/arm64
                            </option>
                        </select>
                    </label>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="pending || !!blocked"
                        @click="verify(false)"
                    >
                        检测能力
                    </button>
                    <button
                        type="button"
                        v-if="!current"
                        :disabled="pending || !!blocked"
                        @click="verify(true)"
                    >
                        核验并启用
                    </button>
                </div>
                <p v-if="blocked || checking" role="status">
                    {{ blocked || checking }}
                </p>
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
                <p class="muted">
                    检测只下载镜像层样本。要验证 Worker
                    能否拉取完整镜像，请在「镜像缓存」选择目标架构，按版本标签或摘要准备镜像。
                </p>
                <ToolchainMirrorEditor ref="editor" @saved="saved" />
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
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr));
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
.directory .bar,
.directory .links,
.controls,
.source,
.stages {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 12px;
    margin: 12px 0;
}
.directory .bar,
.directory .links {
    align-items: center;
    gap: 8px;
    margin: 0;
}
.directory .bar {
    justify-content: space-between;
}
.controls label {
    display: grid;
    gap: 6px;
    min-width: 0;
    width: min(100%, 13rem);
}
.controls .host {
    width: min(100%, 28rem);
}
.directory .source {
    font-size: 14px;
    margin-bottom: 12px;
    align-items: center;
    gap: 8px;
}
.source strong {
    color: var(--admin-accent);
}

.probe {
    border-top: 1px solid var(--admin-border);
    padding-top: 16px;
}
@media (max-width: 540px) {
    .directory .links {
        display: grid;
        grid-template-columns: repeat(2, minmax(0, 1fr));
        width: 100%;
    }
    .directory .links :deep(label) {
        grid-column: 1/-1;
    }
    .controls {
        gap: 8px;
    }
    .controls label {
        width: 100%;
    }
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
</style>
