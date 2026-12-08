<script setup lang="ts">
import PlatformDateTime from "./PlatformDateTime.vue";
import type { WorkflowRun } from "../api/upstreamWorkflow";

defineProps<{
    runs: WorkflowRun[];
    labels: Record<WorkflowRun["state"], string>;
    failureSummary: (run: WorkflowRun) => string;
    deletable?: boolean;
    busy?: boolean;
}>();
const emit = defineEmits<{
    track: [run: WorkflowRun];
    remove: [run: WorkflowRun];
}>();
</script>

<template>
    <div class="config-table">
        <table>
            <thead>
                <tr>
                    <th scope="col">运行入口 / 版本</th>
                    <th scope="col">时间</th>
                    <th scope="col">状态</th>
                    <th scope="col">操作</th>
                </tr>
            </thead>
            <tbody>
                <tr v-for="run in runs" :key="run.id">
                    <th scope="row">{{ run.entryName || run.ref }}</th>
                    <td><PlatformDateTime :value="run.createdAt" /></td>
                    <td>
                        {{ labels[run.state] }}
                        <small v-if="run.state === 'FAILED'">
                            {{ failureSummary(run) }}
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
                                        run.state === 'FAILED')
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
small {
    display: block;
    margin-top: 4px;
    color: #526675;
}
</style>
