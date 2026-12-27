<script setup lang="ts">
import { computed, ref } from "vue";
import type { BuildEnvironment, WorkerStatus } from "../api/buildEnvironment";
import {
    groupHosts,
    isStale,
    metrics,
    percent,
} from "../utils/workerResources";
import PlatformDateTime from "./PlatformDateTime.vue";
import WorkerNode from "./WorkerNode.vue";

const props = defineProps<{
    workers: WorkerStatus[];
    now: number;
    executor?: BuildEnvironment["executor"];
}>();
const search = ref("");
const hosts = computed(() => groupHosts(props.workers, props.now));
const knownHosts = computed(() => hosts.value.filter((host) => host.hostId));
const missingHosts = computed(
    () =>
        props.workers.filter((worker) => !worker.check?.resources?.hostId)
            .length,
);
const online = computed(() =>
    props.workers.filter((worker) => !isStale(worker, props.now)),
);
const running = computed(
    () => online.value.filter((worker) => worker.taskId).length,
);
const visibleHosts = computed(() => {
    const text = search.value.trim().toLowerCase();
    if (!text) return hosts.value;
    return hosts.value.filter(
        (host) =>
            host.hostId?.toLowerCase().includes(text) ||
            host.members.some((worker) =>
                worker.name.toLowerCase().includes(text),
            ),
    );
});
function systemName(sample: WorkerStatus) {
    const os = sample.check?.resources?.os;
    if (os === "macos") return "macOS";
    if (os === "linux") return "Linux";
    return "系统未上报";
}
</script>

<template>
    <div class="fleet">
        <div class="overview">
            <span v-if="executor">{{
                executor === "JAVA_LOCAL" ? "本地调度" : "HTTP Worker"
            }}</span>
            <span
                >已识别主机
                <strong>{{ knownHosts.length || "—" }}</strong></span
            >
            <span
                >在线节点
                <strong
                    >{{ online.length }} / {{ workers.length }}</strong
                ></span
            >
            <span
                >执行中 <strong>{{ running }}</strong></span
            >
            <span class="late" v-if="online.length < workers.length"
                >{{ workers.length - online.length }} 个节点未报告近期状态</span
            >
            <input
                v-if="hosts.length > 1 || search"
                v-model="search"
                type="search"
                placeholder="节点名或主机标识"
                aria-label="查找所在主机"
            />
        </div>
        <p class="hint">
            每 15
            秒刷新。色条表示占用比例。主机资源取同机最近一次上报，调度快照反映上次领取判断。<template
                v-if="missingHosts"
                >{{ missingHosts }} 个节点未上报主机标识，分别列出。</template
            >
        </p>
        <p v-if="!visibleHosts.length" class="hint">未找到匹配的主机或节点。</p>
        <section
            v-for="host in visibleHosts"
            :key="host.key"
            class="host"
            :aria-label="host.hostId || host.sample.name"
        >
            <div class="host-head">
                <h3>
                    {{ systemName(host.sample) }} ·
                    {{ host.sample.hostArchitecture || "架构未上报" }}
                </h3>
                <code v-if="host.hostId" :title="host.hostId">{{
                    host.hostId.slice(0, 12)
                }}</code>
                <span v-else>主机标识未上报</span>
                <span
                    >节点 {{ host.online }} / {{ host.members.length }} 在线 ·
                    执行中 {{ host.running }}</span
                >
                <span class="report" :class="{ late: host.outdated }">
                    {{ host.outdated ? "上次上报" : "资源上报" }}
                    <PlatformDateTime
                        v-if="host.sample.checkedAt"
                        :value="host.sample.checkedAt"
                    />
                    <template v-else>时间未知</template>
                </span>
            </div>
            <div
                class="metrics"
                v-if="
                    host.sample.check?.resources ||
                    host.sample.check?.freeBytes != null ||
                    host.sample.check?.availableMemoryBytes != null
                "
            >
                <div
                    class="metric"
                    v-for="item in metrics(host.sample)"
                    :key="item.label"
                >
                    <span>{{ item.label }}</span>
                    <div>
                        <strong>{{ item.value }}</strong>
                        <span>{{ item.detail }}</span>
                    </div>
                    <div
                        class="meter"
                        v-if="item.load != null"
                        :title="'占用 ' + percent(item.load)"
                        role="meter"
                        :aria-label="item.label.replace('可用', '') + '占用率'"
                        aria-valuemin="0"
                        aria-valuemax="100"
                        :aria-valuenow="item.load"
                    >
                        <i :style="{ width: item.load + '%' }"></i>
                    </div>
                </div>
            </div>
            <p class="no-sample" v-if="!host.sample.check?.resources">
                尚未收到主机资源数据。请核对 Worker 版本和最近预检。
            </p>
            <WorkerNode
                v-for="worker in host.members"
                :key="worker.name"
                :worker="worker"
                :now="now"
            />
        </section>
    </div>
</template>

<style scoped>
.fleet {
    container-type: inline-size;
    min-width: 0;
    color: #405c68;
    overflow-wrap: anywhere;
    font-size: 13px;
    line-height: 1.55;
}
.overview,
.host-head {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px 18px;
}
.overview strong {
    font-size: 18px;
    margin-left: 4px;
    color: var(--admin-ink);
}
.fleet .overview input[type="search"] {
    margin-left: auto;
    width: min(100%, 230px);
}
.hint {
    color: #576e77;
    margin: 10px 0 14px;
}
.late {
    color: #9c3b19;
}
.host {
    border: 1px solid #cfdfdf;
    border-radius: 10px;
    overflow: hidden;
    background: white;
}
.host + .host {
    margin-top: 16px;
}
.host-head {
    padding: 12px 16px;
    background: #ebf5f4;
    gap: 6px 14px;
}
.host-head h3 {
    font-size: 15px;
    margin: 0;
    color: #123b43;
}
.report {
    margin-left: auto;
    font-size: 12px;
}
.metrics {
    display: grid;
    grid-template-columns: repeat(5, minmax(0, 1fr));
    gap: 14px 20px;
    padding: 14px 16px;
    background: #f7fafb;
}
.metric {
    display: grid;
    grid-template-rows: auto 1fr auto;
    gap: 4px;
    font-size: 12px;
}
.metric strong {
    font-size: 15px;
    color: var(--admin-ink);
    margin-right: 5px;
}
.meter {
    height: 5px;
    border-radius: 4px;
    background: #dfe9ea;
    overflow: hidden;
}
.meter i {
    display: block;
    height: 100%;
    border-radius: inherit;
    background: #128478;
}
.no-sample {
    margin: 10px 16px;
    color: #6e5a2b;
}
@container (max-width:840px) {
    .metrics {
        grid-template-columns: repeat(3, minmax(0, 1fr));
    }
    .report {
        margin-left: 0;
    }
}
@container (max-width:560px) {
    .metrics {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .fleet .overview input[type="search"] {
        width: 100%;
        margin: 0;
    }
}
@container (max-width:340px) {
    .metrics {
        grid-template-columns: minmax(0, 1fr);
        gap: 10px;
    }
    .host-head {
        padding: 10px 12px;
    }
}
</style>
