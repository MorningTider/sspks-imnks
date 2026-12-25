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
const physicalResults: Record<string, string> = {
    PASSED: "通过",
    FAILED: "失败",
    INCOMPLETE: "未完成",
};
const deviceResults: Record<string, string> = {
    SUCCEEDED: "已通过",
    FAILED: "失败",
    WAITING: "等待中",
    PENDING: "待执行",
    SKIPPED: "已跳过",
    RUNNING: "执行中",
};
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
            <section
                v-if="task.artifacts?.length"
                class="approval-evidence"
                aria-label="待审安装包和校验证据"
            >
                <h3>安装包与校验证据</h3>
                <article v-for="artifact in task.artifacts" :key="artifact.id">
                    <h4>
                        {{
                            artifact.displayName ||
                            artifact.packageId ||
                            artifact.id
                        }}
                    </h4>
                    <p v-if="!artifact.available" class="error">
                        安装包记录已不可用。
                    </p>
                    <template v-else>
                        <dl>
                            <dt>套件 ID</dt>
                            <dd>{{ artifact.packageId }}</dd>
                            <dt>套件版本</dt>
                            <dd>{{ artifact.version }}</dd>
                            <dt>架构</dt>
                            <dd>{{ artifact.architecture }}</dd>
                            <dt>最低 DSM 版本</dt>
                            <dd>{{ artifact.minimumDsm || "未声明" }}</dd>
                            <template v-if="artifact.maximumDsm"
                                ><dt>最高 DSM 版本</dt>
                                <dd>{{ artifact.maximumDsm }}</dd></template
                            >
                            <dt>SHA-256</dt>
                            <dd>
                                <code>{{ artifact.sha256 }}</code>
                            </dd>
                        </dl>
                        <h5>流水线静态校验</h5>
                        <ul v-if="artifact.staticChecks.length">
                            <li
                                v-for="(check, index) in artifact.staticChecks"
                                :key="index"
                            >
                                {{ check.node || "校验套件" }} ·
                                {{
                                    check.targetDsm
                                        ? "DSM " + check.targetDsm
                                        : "默认兼容规则"
                                }}
                                ·
                                {{
                                    check.state === "SUCCEEDED"
                                        ? "通过"
                                        : "失败"
                                }}
                                · <PlatformDateTime :value="check.checkedAt" />
                            </li>
                        </ul>
                        <p v-else>本次运行没有与此安装包关联的静态校验记录。</p>
                        <h5>流水线实机验收</h5>
                        <template v-if="artifact.deviceChecks?.length">
                            <ul>
                                <li
                                    v-for="check in artifact.deviceChecks"
                                    :key="check.nodeId"
                                >
                                    {{ check.node || check.nodeId }} ·
                                    {{
                                        deviceResults[check.state] ??
                                        check.state
                                    }}
                                    <template v-if="check.checkedAt">
                                        ·
                                        <PlatformDateTime
                                            :value="check.checkedAt"
                                    /></template>
                                    <p v-if="check.message">
                                        {{ check.message }}
                                    </p>
                                </li>
                            </ul>
                            <p>
                                以上为运行时记录，审批通过前会重新核对验收证据。
                            </p>
                        </template>
                        <p v-else>本次运行未关联流水线实机验收记录。</p>
                        <h5>人工实机验证</h5>
                        <ul v-if="artifact.runtimeChecks.length">
                            <li
                                v-for="(check, index) in artifact.runtimeChecks"
                                :key="index"
                            >
                                人工 ·
                                {{ check.model || "DS920+（原验收方式）" }} ·
                                DSM {{ check.firmware }} ·
                                {{
                                    physicalResults[check.result] ??
                                    check.result
                                }}
                                · <PlatformDateTime :value="check.checkedAt" />
                            </li>
                        </ul>
                        <p v-else>该安装包暂无人工实机验证记录。</p>
                    </template>
                </article>
            </section>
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
            <p v-if="task.note" class="approval-note">
                审批意见 {{ task.note }}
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
.approval-evidence,
.approval-evidence article {
    display: grid;
    gap: 8px;
}
.approval-evidence article {
    padding: 12px;
    border-radius: 8px;
    border: 1px solid #d4e5e5;
    background: #f5faf9;
}
.approval-evidence :is(h3, h4, h5, ul) {
    margin: 0;
}
.approval-note {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
