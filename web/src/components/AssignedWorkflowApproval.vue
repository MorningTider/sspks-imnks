<script setup lang="ts">
import { onMounted, ref } from "vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    readAssignedApproval,
    submitAssignedApproval,
    type AssignedApproval,
} from "../api/upstreamWorkflow";

const props = defineProps<{
    project: string;
    run: string;
    node: string;
    actor: string;
}>();
const task = ref<AssignedApproval>();
const error = ref("");
const note = ref("");
const busy = ref(false);
async function refresh() {
    busy.value = true;
    error.value = "";
    try {
        task.value =
            (await readAssignedApproval(
                props.project,
                props.run,
                props.node,
            )) ?? undefined;
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取审批待办。";
    } finally {
        busy.value = false;
    }
}
async function decide(approved: boolean) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await submitAssignedApproval(
            props.project,
            props.run,
            props.node,
            approved,
            note.value,
        );
        await refresh();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法提交审批。";
    } finally {
        busy.value = false;
    }
}
onMounted(refresh);
</script>

<template>
    <section class="card assigned-approval">
        <h2>{{ task?.project ? task.project + " · 审批" : "流水线审批" }}</h2>
        <p>
            当前登录账号 <strong>{{ actor }}</strong>
        </p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="busy && !task" role="status">正在读取审批待办…</p>
        <template v-if="task">
            <dl>
                <dt>审批节点</dt>
                <dd>{{ task.node || "审批" }}</dd>
                <dt>版本</dt>
                <dd>{{ task.ref || "—" }}</dd>
                <template v-if="task.artifactId"
                    ><dt>安装包 ID</dt>
                    <dd>{{ task.artifactId }}</dd></template
                >
                <template v-if="task.instructions"
                    ><dt>审批说明</dt>
                    <dd>{{ task.instructions }}</dd></template
                >
            </dl>
            <template v-if="task.status === 'WAITING'">
                <label
                    >审批意见 <input v-model.trim="note" maxlength="500"
                /></label>
                <div class="table-actions">
                    <button
                        type="button"
                        :disabled="busy"
                        @click="decide(true)"
                    >
                        批准
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy"
                        @click="decide(false)"
                    >
                        拒绝
                    </button>
                </div>
            </template>
            <p v-else role="status">
                <strong>{{
                    task.status === "APPROVED" ? "已批准" : "已拒绝"
                }}</strong>
                · {{ task.reviewer }} ·
                <PlatformDateTime :value="task.reviewedAt" />
            </p>
        </template>
    </section>
</template>
<style scoped>
.assigned-approval {
    display: grid;
    gap: 12px;
    max-width: 760px;
}
.assigned-approval h2,
.assigned-approval p,
dl {
    margin: 0;
}
dl {
    display: grid;
    grid-template-columns: auto 1fr;
    gap: 10px;
}
dd {
    margin: 0;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
