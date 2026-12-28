<script setup lang="ts">
import RefreshInterval from "../components/RefreshInterval.vue";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import { computed, onMounted, onUnmounted, ref } from "vue";
import {
    listAcceptanceTasks,
    type AcceptanceTask,
    type AcceptanceState,
} from "../api/acceptance";
import { canAuthorize, canCancel, taskLabels } from "../utils/acceptance";
import AcceptanceTaskDialog from "../components/AcceptanceTaskDialog.vue";
import PlatformDateTime from "../components/PlatformDateTime.vue";

const props = withDefaults(
    defineProps<{ active?: boolean; runId?: string; nodeId?: string }>(),
    { active: true },
);
const emit = defineEmits<{
    track: [projectId: string, runId: string, nodeId: string];
}>();
const tasks = ref<AcceptanceTask[]>([]);
const busy = ref(false);
const error = ref("");
const keyword = ref("");
const state = ref<AcceptanceState | "">("");
const selectedId = ref("");
const open = ref(false);
const now = ref(Date.now());
const selected = computed(() =>
    tasks.value.find((value) => value.id === selectedId.value),
);
const waiting = computed(
    () => tasks.value.filter((task) => canAuthorize(task, now.value)).length,
);
const passed = computed(
    () => tasks.value.filter((task) => task.state === "PASSED").length,
);
const failed = computed(
    () =>
        tasks.value.filter((task) =>
            ["FAILED", "CANCELLED", "REVIEW"].includes(task.state),
        ).length,
);
const filtered = computed(() => {
    const search = keyword.value.trim().toLowerCase();
    return tasks.value.filter(
        (task) =>
            (!state.value || task.state === state.value) &&
            [
                task.id,
                task.deviceName,
                task.host,
                task.packageId,
                task.version,
                task.runId,
            ].some((field) => field.toLowerCase().includes(search)),
    );
});
let timer: number;
const interval = useRefreshInterval("device-acceptance", 10);
async function load() {
    if (busy.value || !props.active) return;
    busy.value = true;
    try {
        const items = await listAcceptanceTasks(props.runId);
        tasks.value = items.filter(
            (task) =>
                (!props.runId || task.runId === props.runId) &&
                (!props.nodeId || task.nodeId === props.nodeId),
        );
        error.value = "";
        if (open.value && !selected.value) {
            open.value = false;
            error.value =
                "当前任务不在最近的记录中，请从对应运行的验收节点查看。";
        }
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取验收任务";
    } finally {
        now.value = Date.now();
        busy.value = false;
    }
}
function show(task: AcceptanceTask) {
    selectedId.value = task.id;
    open.value = true;
}
function update(task: AcceptanceTask) {
    const index = tasks.value.findIndex((value) => value.id === task.id);
    if (index >= 0) tasks.value[index] = task;
}
function track(task: AcceptanceTask) {
    emit("track", task.projectId, task.runId, task.nodeId);
}
function refresh() {
    if (!props.active || open.value) return;
    if (
        !props.runId ||
        !tasks.value.length ||
        tasks.value.some((task) => canCancel(task.state))
    )
        return load();
}
usePolling(interval, refresh);
onMounted(() => {
    void load();
    timer = window.setInterval(() => (now.value = Date.now()), 2000);
});
onUnmounted(() => window.clearInterval(timer));
</script>
<template>
    <section
        class="acceptance"
        :class="{ card: !runId, inline: runId }"
        aria-label="实机验收任务"
        :aria-busy="busy"
    >
        <div class="section-head">
            <h2>{{ runId ? "设备验收" : "验收任务" }}</h2>
            <RefreshInterval v-model="interval" />
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="load"
            >
                {{ busy ? "读取中…" : "刷新" }}
            </button>
        </div>
        <p v-if="!runId" class="hint">
            最近 100
            条设备任务。仅在已授权的测试设备上执行，每个设备单独确认。时间为北京时间。
        </p>
        <p v-if="tasks.length" class="summary">
            待授权 {{ waiting }} · 已通过 {{ passed }} · 未通过或待核实
            {{ failed }} · 共 {{ tasks.length }} 台次
        </p>
        <p v-if="runId" class="hint">
            验收失败后请先检查设备与备份，再新建流水线运行。此节点不能在原运行内重试。
        </p>
        <div v-if="!runId" class="filters">
            <label
                >搜索验收任务<input
                    v-model="keyword"
                    type="search"
                    placeholder="任务编号、运行编号、设备、主机或套件版本"
            /></label>
            <label
                >任务状态<select v-model="state">
                    <option value="">全部状态</option>
                    <option
                        v-for="(name, code) in taskLabels"
                        :key="code"
                        :value="code"
                    >
                        {{ name }}
                    </option>
                </select></label
            >
        </div>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-if="busy && !tasks.length" role="status">正在读取验收记录…</p>
        <p v-else-if="!filtered.length && !error" class="hint">
            {{
                runId
                    ? "此节点暂无设备任务。"
                    : tasks.length
                      ? "没有符合筛选条件的任务。"
                      : "暂无验收任务，请在流水线的校验套件节点之后添加实机验收。"
            }}
        </p>
        <ul v-else-if="runId" class="inline-tasks">
            <li v-for="task in filtered" :key="task.id">
                <strong>{{ task.deviceName }} · {{ task.host }}</strong>
                <span>{{ task.packageId }} {{ task.version }}</span>
                <span :data-state="task.state">{{
                    taskLabels[task.state]
                }}</span>
                <span v-if="task.message">{{ task.message }}</span>
                <button
                    type="button"
                    :class="{ secondary: !canAuthorize(task, now) }"
                    :disabled="busy"
                    @click="show(task)"
                >
                    {{ canAuthorize(task, now) ? "查看并授权" : "验收报告" }}
                </button>
            </li>
        </ul>
        <div v-else-if="filtered.length" class="scroll">
            <table>
                <thead>
                    <tr>
                        <th>套件 / 运行</th>
                        <th>测试设备</th>
                        <th>验收方式</th>
                        <th>状态</th>
                        <th>创建时间</th>
                        <th>操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="task in filtered" :key="task.id">
                        <th scope="row">
                            {{ task.packageId }} {{ task.version
                            }}<small :title="task.id"
                                >任务 {{ task.id.slice(0, 8) }}</small
                            ><small :title="task.runId"
                                >运行 {{ task.runId.slice(0, 8) }}</small
                            >
                        </th>
                        <td>
                            {{ task.deviceName }}<small>{{ task.host }}</small>
                        </td>
                        <td>
                            {{ task.policy.mode === "UPGRADE" ? "升级" : "首装"
                            }}<small v-if="task.policy.baseline"
                                >基准 {{ task.policy.baseline }}</small
                            >
                        </td>
                        <td>
                            <span :data-state="task.state">{{
                                taskLabels[task.state]
                            }}</span><small v-if="task.message">{{
                                task.message
                            }}</small>
                        </td>
                        <td><PlatformDateTime :value="task.createdAt" /></td>
                        <td>
                            <div class="row-actions">
                                <button
                                    type="button"
                                    :disabled="busy"
                                    :class="{
                                        secondary: !canAuthorize(task, now),
                                    }"
                                    @click="show(task)"
                                >
                                    {{
                                        canAuthorize(task, now)
                                            ? "查看并授权"
                                            : "验收报告"
                                    }}
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    @click="track(task)"
                                >
                                    流程跟踪
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AcceptanceTaskDialog
            v-if="selected && open"
            v-model="open"
            :task="selected"
            :now="now"
            :loading="busy"
            :load-error="error"
            @changed="update"
            @reload="load"
        />
    </section>
</template>

<style scoped>
.acceptance {
    overflow-wrap: anywhere;
    min-width: 0;
}
.acceptance .section-head {
    gap: 10px;
    align-items: center;
}
.acceptance .section-head h2 {
    margin: 0;
}
.acceptance .summary {
    font-size: 14px;
    font-weight: 600;
    line-height: 1.65;
}
.acceptance .hint,
.acceptance small {
    color: #516b79;
    font-size: 13px;
    line-height: 1.6;
}
.acceptance small {
    display: block;
    margin-top: 4px;
    max-width: 32ch;
}
.filters {
    display: grid;
    grid-template-columns: minmax(0, 24rem) minmax(0, 11rem);
    gap: 12px;
    margin: 16px 0;
}
.filters label {
    min-width: 0;
}
.filters input,
.filters select {
    width: 100%;
}
.acceptance [data-state] {
    font-weight: 650;
    color: #1659a5;
}
.acceptance [data-state="PASSED"] {
    color: #006449;
}
.acceptance [data-state="FAILED"] {
    color: #aa2936;
}
.acceptance [data-state="CANCELLED"] {
    color: #526977;
}
.acceptance :is([data-state="REVIEW"], [data-state="AWAITING_AUTH"]) {
    color: #8b4c06;
}
.scroll {
    overflow-x: auto;
}
.scroll table {
    min-width: 860px;
}
.scroll th,
.scroll td {
    white-space: normal;
    text-align: left;
}
.inline .section-head h2 {
    font-size: 16px;
}
.inline-tasks {
    display: grid;
    gap: 8px;
    padding: 0;
    margin: 12px 0;
    list-style: none;
}
.inline-tasks li {
    display: grid;
    gap: 5px;
    border: 1px solid #d2dfe3;
    border-radius: 8px;
    padding: 12px;
    font-size: 14px;
}
@media (max-width: 640px) {
    .filters {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
