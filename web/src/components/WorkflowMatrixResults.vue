<script setup lang="ts">
import { computed } from "vue";
import type {
    WorkflowRun,
    WorkflowStep,
    WorkflowNodeRun,
} from "../api/upstreamWorkflow";
import { matrixArchitectures } from "../utils/acceptance";
import { readTargets } from "../utils/spkMatrix";

const props = defineProps<{ matrix: WorkflowStep; run: WorkflowRun }>();
const emit = defineEmits<{ open: [id: string]; inspect: [id: string] }>();
const status: Record<WorkflowNodeRun["state"], string> = {
    PENDING: "待执行",
    STALE: "待刷新",
    RUNNING: "执行中",
    WAITING: "等待设备验收",
    SUCCEEDED: "通过",
    FAILED: "失败",
    SKIPPED: "已跳过",
};
const checks = computed(() =>
    props.run.steps.filter(
        (node) =>
            node.kind === "DEVICE_ACCEPTANCE" && node.input === props.matrix.id,
    ),
);
const rows = computed(() => {
    const parent = props.run.nodes.find((node) => node.id === props.matrix.id);
    const targets = readTargets(parent?.outputs?.targets);
    return matrixArchitectures(props.matrix).map((architecture) => {
        const candidates = targets.filter(
            (item) => item.architecture === architecture,
        );
        const gates = checks.value
            .filter((node) => node.targetArchitecture === architecture)
            .map((node) => ({
                id: node.id,
                name: node.name || "实机验收",
                state:
                    props.run.nodes.find((item) => item.id === node.id)
                        ?.state ?? "PENDING",
            }));
        return {
            architecture,
            target: candidates.length === 1 ? candidates[0] : undefined,
            gates,
        };
    });
});
function viewRun(id: string) {
    emit("open", id);
}
function inspect(id: string) {
    emit("inspect", id);
}
</script>
<template>
    <section class="matrix-results" aria-label="矩阵制品与验收">
        <h4>矩阵制品 · {{ rows.length }} 个架构</h4>
        <p>
            {{
                checks.length
                    ? "所有架构的实机验收通过后才能整批审批。"
                    : "本次仅做静态校验，未配置实机验收。"
            }}
        </p>
        <section v-for="row in rows" :key="row.architecture" class="variant">
            <strong>{{ row.architecture }}</strong>
            <template v-if="row.target">
                <p>
                    {{ row.target.model || "按架构匹配" }} ·
                    {{
                        row.target.firmware
                            ? "DSM " + row.target.firmware
                            : "检查 DSM 版本范围"
                    }}
                </p>
                <small>制品 ID</small>
                <code>{{ row.target.artifactId }}</code>
                <button
                    type="button"
                    class="secondary"
                    @click="viewRun(row.target.childRunId)"
                >
                    查看 {{ row.architecture }} 子运行
                </button>
            </template>
            <p v-else>暂未取得该架构的唯一制品，请查看子任务。</p>
            <button
                type="button"
                class="secondary"
                v-for="gate in row.gates"
                :key="gate.id"
                :data-state="gate.state"
                @click="inspect(gate.id)"
            >
                {{ gate.name }} · {{ status[gate.state] }}
            </button>
        </section>
    </section>
</template>
<style scoped>
.matrix-results,
.variant {
    display: grid;
    gap: 8px;
    min-width: 0;
    overflow-wrap: anywhere;
}
.variant {
    padding: 12px;
    border: 1px solid #d2e2e4;
    border-radius: 8px;
}
.variant button {
    white-space: normal;
    overflow-wrap: anywhere;
}
.matrix-results h4,
.matrix-results p {
    margin: 0;
}
.matrix-results p,
.matrix-results small {
    color: #526977;
    font-size: 13px;
}
.variant [data-state="FAILED"] {
    color: #aa2936;
}
.variant [data-state="WAITING"] {
    color: #925309;
}
</style>
