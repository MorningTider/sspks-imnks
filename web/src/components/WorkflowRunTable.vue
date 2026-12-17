<script setup lang="ts">
import WorkflowRunSource from "../components/WorkflowRunSource.vue";
import WorkflowRunBadge from "./WorkflowRunBadge.vue";
import WorkflowConclusion from "../components/WorkflowConclusion.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import { elapsedBetween, formatElapsedTime } from "../utils/dateTime";
import type { WorkflowRun, WorkflowRunSummary } from "../api/upstreamWorkflow";

defineProps<{
    runs: WorkflowRunSummary[];
    labels: Record<WorkflowRun["state"], string>;
    deletable?: boolean;
    busy?: boolean;
}>();
const emit = defineEmits<{
    track: [run: WorkflowRunSummary];
    remove: [run: WorkflowRunSummary];
}>();
const triggers = { CRON: "调度", MANUAL: "手动", WEBHOOK: "Webhook" };

function wallTime(run: WorkflowRunSummary) {
    return elapsedBetween(
        run.timing?.startedAt,
        run.timing?.completedAt ?? run.completedAt,
    );
}
</script>

<template>
    <div class="config-table">
        <table>
            <thead>
                <tr>
                    <th scope="col">运行入口 / 版本</th>
                    <th scope="col">开始时间</th>
                    <th scope="col">完成时间</th>
                    <th scope="col">累计执行</th>
                    <th scope="col">状态</th>
                    <th scope="col">操作</th>
                </tr>
            </thead>
            <tbody>
                <tr v-for="run in runs" :key="run.id">
                    <th scope="row">
                        {{ run.entryName || "默认入口" }}
                        <small
                            >{{ run.trigger ? triggers[run.trigger] : "—" }} ·
                            {{ run.ref || "—" }}</small
                        >
                        <small
                            >运行
                            <code :title="run.id">{{
                                run.id.slice(0, 8)
                            }}</code></small
                        >
                        <WorkflowRunSource :run="run" />
                    </th>
                    <td class="run-time">
                        <PlatformDateTime :value="run.timing?.startedAt" />
                    </td>
                    <td class="run-time">
                        <PlatformDateTime
                            :value="run.timing?.completedAt ?? run.completedAt"
                        />
                    </td>
                    <td
                        class="run-time"
                        title="各次执行时间累计，含重试，扣除等待审批"
                    >
                        {{ formatElapsedTime(run.timing?.executionMs) }}
                        <small v-if="wallTime(run) != null">
                            首尾 {{ formatElapsedTime(wallTime(run)) }}
                        </small>
                    </td>
                    <td>
                        <WorkflowRunBadge
                            :run="run"
                            :label="labels[run.state]"
                        />
                        <WorkflowConclusion
                            v-if="run.outcome"
                            :outcome="run.outcome"
                        />
                        <small v-else-if="run.state === 'FAILED'">
                            {{ run.message || "查看失败节点" }}
                        </small>
                        <small
                            v-else-if="
                                run.state === 'SUCCEEDED' && run.artifactId
                            "
                        >
                            已关联 SPK
                        </small>
                    </td>
                    <td>
                        <div class="table-actions">
                            <button
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                @click="emit('track', run)"
                            >
                                流程跟踪
                            </button>
                            <button
                                v-if="
                                    deletable &&
                                    (run.state === 'SUCCEEDED' ||
                                        run.state === 'FAILED' ||
                                        run.state === 'CANCELLED')
                                "
                                type="button"
                                class="secondary danger-action"
                                :disabled="busy"
                                @click="emit('remove', run)"
                            >
                                删除记录
                            </button>
                        </div>
                    </td>
                </tr>
            </tbody>
        </table>
    </div>
</template>

<style scoped>
.run-time {
    white-space: nowrap;
}

small {
    display: block;
    margin-top: 4px;
    color: #526675;
}
</style>
