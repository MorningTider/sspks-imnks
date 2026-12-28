<script setup lang="ts">
import { computed } from "vue";
import type { WorkerStatus } from "../api/buildEnvironment";
import {
    capacity,
    cpu,
    isStale,
    outdatedCheck,
    shortWorkerName,
    states,
} from "../utils/workerResources";
import PlatformDateTime from "./PlatformDateTime.vue";

const props = defineProps<{ worker: WorkerStatus; now: number }>();
const offline = computed(() => isStale(props.worker, props.now));
const delayed = computed(() => outdatedCheck(props.worker, props.now));
const decision = computed(() => props.worker.scheduling);
const sample = computed(() => props.worker.check?.resources);
const currentHost = computed(() => sample.value?.hostId && !delayed.value);
</script>

<template>
    <div class="node">
        <div class="identity">
            <strong :title="worker.name">{{
                shortWorkerName(worker.name)
            }}</strong>
            <span class="activity" :class="{ late: offline }">{{
                !worker.lastSeen
                    ? "未收到通信记录"
                    : offline
                      ? "超过 90 秒未上报"
                      : worker.activity || "活动未知"
            }}</span>
            <span v-if="worker.taskId" :title="worker.taskId"
                >{{ offline ? "上次任务" : "任务" }}
                <code>{{ worker.taskId.slice(0, 8) }}</code></span
            >
            <div>目标 {{ worker.targetPlatform || "未上报" }}</div>
            <div
                v-if="worker.check?.state"
                :class="{ issue: worker.check.state !== 'READY' || delayed }"
            >
                {{ delayed ? "上次" : "" }}{{ states[worker.check.state] }}
            </div>
            <div v-else>未收到预检</div>
        </div>
        <div>
            <div>最后通信 <PlatformDateTime :value="worker.lastSeen" /></div>
            <template v-if="worker.taskId">
                <div class="label">
                    {{ offline || delayed ? "上次任务采样" : "任务实测" }}
                </div>
                <div>
                    CPU {{ cpu(sample?.taskCpuMillis) }} · 内存
                    {{ capacity(sample?.taskMemoryBytes) }}
                </div>
            </template>
            <details>
                <summary>构建配置</summary>
                <div v-if="shortWorkerName(worker.name) !== worker.name">
                    实例 ID <code>{{ worker.name }}</code>
                </div>
                <div>宿主 {{ worker.hostArchitecture || "未上报" }}</div>
                <div v-if="worker.checkedAt">
                    最近上报 <PlatformDateTime :value="worker.checkedAt" />
                </div>
                <div v-if="worker.schema">
                    流水线 v{{ worker.schema }} · 执行协议
                    {{
                        worker.executionVersion
                            ? "v" + worker.executionVersion
                            : "未上报"
                    }}
                </div>
                <div v-if="worker.executionVersion">
                    时限 {{ worker.buildSeconds }} 秒 · BuildKit 客户端
                    {{ worker.clientGiB }} GiB / 后端
                    {{ worker.builderGiB }} GiB
                </div>
                <div v-if="worker.snapshotter">
                    BuildKit · {{ worker.snapshotter }} ·
                    {{ worker.controlledNetwork ? "受控网络" : "断网" }}
                </div>
            </details>
        </div>
        <div class="decision">
            <div v-if="!decision">尚无调度快照</div>
            <template v-else>
                <div>
                    上次调度 ·
                    <strong>{{ decision.reason || "未返回原因" }}</strong>
                </div>
                <div class="limits">
                    <span v-if="decision.hostLimit > 0 && currentHost"
                        >本机并发 {{ decision.hostRunning }} /
                        {{ decision.hostLimit }}</span
                    >
                    <span v-else-if="decision.hostLimit > 0"
                        >本机并发待采集 · 上限 {{ decision.hostLimit }}</span
                    >
                    <span v-else>未启用资源调度</span>
                    <span
                        >全局并发 {{ decision.globalRunning }} /
                        {{ decision.globalLimit }}</span
                    >
                </div>
                <div v-if="decision.hostLimit > 0 && currentHost">
                    本机预留 {{ cpu(decision.reservedCpuMillis) }} ·
                    {{ capacity(decision.reservedMemoryBytes) }}
                </div>
                <div
                    v-if="
                        decision.taskCpuMillis > 0 ||
                        decision.taskMemoryBytes > 0
                    "
                >
                    任务申请 {{ cpu(decision.taskCpuMillis) }} ·
                    {{ capacity(decision.taskMemoryBytes) }}
                </div>
                <div v-if="decision.basis" class="basis">
                    {{ decision.basis }}
                </div>
            </template>
        </div>
    </div>
</template>

<style scoped>
.node {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(0, 1.1fr) minmax(0, 1.45fr);
    gap: 12px 20px;
    padding: 14px 16px;
    border-top: 1px solid #dce6e8;
    line-height: 1.8;
}
.identity strong {
    font-size: 15px;
    color: var(--admin-ink);
    margin-right: 8px;
}
.activity {
    display: inline-block;
    padding: 0 7px;
    border-radius: 5px;
    background: #e1f2ef;
    color: #165d58;
    font-weight: 600;
    font-size: 12px;
    margin-right: 6px;
}
.issue,
.late {
    color: #923914;
}
.late {
    background: #fff0dc;
}
.decision strong {
    color: var(--admin-ink);
}
.limits {
    display: flex;
    flex-wrap: wrap;
    gap: 0 14px;
    font-variant-numeric: tabular-nums;
}
.basis {
    font-size: 12px;
    color: #576e77;
}
summary {
    cursor: pointer;
    font-weight: 600;
    color: #0c6c65;
}
@container (max-width:840px) {
    .node {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .decision {
        grid-column: 1/-1;
    }
}
@container (max-width:560px) {
    .node {
        grid-template-columns: minmax(0, 1fr);
        gap: 6px;
        padding: 10px 12px;
    }
}
</style>
