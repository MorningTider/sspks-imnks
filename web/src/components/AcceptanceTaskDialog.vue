<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
    authorizeTask,
    cancelTask,
    type AcceptanceTask,
} from "../api/acceptance";
import {
    taskLabels,
    canAuthorize,
    canCancel,
    guidance,
} from "../utils/acceptance";
import PlatformDateTime from "./PlatformDateTime.vue";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{
    task: AcceptanceTask;
    now: number;
    loading: boolean;
    loadError: string;
}>();
const open = defineModel<boolean>({ required: true });
const emit = defineEmits<{ changed: [task: AcceptanceTask]; reload: [] }>();
const busy = ref(false);
const confirmed = ref(false);
const cancelling = ref(false);
const failure = ref("");
const password = ref<HTMLInputElement>();
const verdicts = { PASS: "通过", BLOCKED: "未通过", UNKNOWN: "待核实" };
const policy = computed(() => props.task.policy);
const waiting = computed(() => canAuthorize(props.task, props.now));
const upgrade = computed(() => policy.value.mode === "UPGRADE");

function reset() {
    if (password.value) password.value.value = "";
    confirmed.value = false;
    cancelling.value = false;
    failure.value = "";
}
watch([open, () => props.task.id, () => props.task.revision], reset);

async function submit(cancel: boolean) {
    if (busy.value || !open.value || props.loading || props.loadError) return;
    const task = props.task;
    if (
        cancel
            ? !cancelling.value || !canCancel(task.state)
            : !confirmed.value ||
              !canAuthorize(task, Date.now()) ||
              !password.value?.value
    )
        return;
    busy.value = true;
    failure.value = "";
    try {
        const action = cancel
            ? cancelTask(task.id)
            : authorizeTask(task, password.value!.value);
        reset();
        const response = await action;
        if (open.value && task.id === props.task.id) emit("changed", response);
    } catch (error) {
        failure.value =
            error instanceof Error
                ? error.message
                : "提交失败，请先刷新报告核实任务状态。";
    } finally {
        busy.value = false;
    }
}
function authorize() {
    return submit(false);
}
function confirmCancel() {
    return submit(true);
}
function beginCancel() {
    reset();
    cancelling.value = true;
}
function reload() {
    reset();
    emit("reload");
}
</script>

<template>
    <AdminFormDialog v-model="open" :busy="busy" title="实机验收报告">
        <article class="task">
            <div class="section-head">
                <h3>{{ task.packageId }} {{ task.version }}</h3>
                <strong :data-state="task.state">{{
                    taskLabels[task.state]
                }}</strong>
            </div>
            <p v-if="task.message">{{ task.message }}</p>
            <p class="guide" role="status">{{ guidance(task.state) }}</p>
            <dl class="facts">
                <div>
                    <dt>测试设备</dt>
                    <dd>{{ task.deviceName }} · {{ task.host }}</dd>
                </div>
                <div>
                    <dt>机型 / 架构 / DSM</dt>
                    <dd>
                        {{ task.model || "—" }} /
                        {{ task.architecture || "—" }} /
                        {{ task.dsmVersion || "—" }}
                    </dd>
                </div>
                <div>
                    <dt>安装方式</dt>
                    <dd>
                        {{
                            upgrade
                                ? "从 " + policy.baseline + " 升级"
                                : "全新安装"
                        }}
                    </dd>
                </div>
                <div>
                    <dt>安装前版本</dt>
                    <dd>{{ task.installedVersion || "未记录" }}</dd>
                </div>
                <div class="full">
                    <dt>候选 SPK · SHA-256</dt>
                    <dd>
                        <code>{{ task.sha256 }}</code>
                    </dd>
                </div>
                <div>
                    <dt>创建时间</dt>
                    <dd><PlatformDateTime :value="task.createdAt" /></dd>
                </div>
                <div>
                    <dt>授权人及时间</dt>
                    <dd>
                        {{ task.actor || "未授权" }}
                        <PlatformDateTime
                            v-if="task.authorizedAt"
                            :value="task.authorizedAt"
                        />
                    </dd>
                </div>
                <div>
                    <dt>开始时间</dt>
                    <dd><PlatformDateTime :value="task.startedAt" /></dd>
                </div>
                <div>
                    <dt>
                        {{
                            task.completedAt
                                ? "结束时间"
                                : task.authorizedAt
                                  ? "执行截止"
                                  : "授权截止"
                        }}
                    </dt>
                    <dd>
                        <PlatformDateTime
                            :value="task.completedAt ?? task.deadline"
                        />
                    </dd>
                </div>
                <div class="full">
                    <dt>流水线运行 / 节点</dt>
                    <dd>
                        <code>{{ task.runId }} / {{ task.nodeId }}</code>
                    </dd>
                </div>
            </dl>
            <h4>本次验收策略</h4>
            <p>
                {{
                    policy.groupName
                        ? "测试组 " + policy.groupName
                        : "单台测试设备"
                }}
                · 超时 {{ policy.timeoutSeconds }} 秒 ·
                {{ policy.restart ? "停止并重启" : "不额外重启" }}
            </p>
            <p>
                {{ policy.checkMenu ? "检查主菜单注册" : "不查主菜单" }} ·
                {{
                    policy.checkBackup
                        ? "检查受管升级备份和清理"
                        : "不查升级备份"
                }}
                ·
                {{
                    policy.healthPort
                        ? "HTTP " + policy.healthPort + policy.healthPath
                        : "不查 HTTP"
                }}
            </p>
            <p v-if="policy.dataPaths.length">
                核对 var 下的样本文件 · {{ policy.dataPaths.join("、") }}
            </p>
            <p class="hint">
                主菜单显示和外部数据库恢复仍需人工核实。样本结果仅覆盖上述文件。
            </p>
            <h4>检查结果</h4>
            <div v-if="task.checks.length" class="scroll">
                <table>
                    <thead>
                        <tr>
                            <th>检查项</th>
                            <th>预期</th>
                            <th>实际</th>
                            <th>结果</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="(entry, index) in task.checks" :key="index">
                            <th scope="row">{{ entry.item }}</th>
                            <td>{{ entry.expected }}</td>
                            <td>{{ entry.actual }}</td>
                            <td :data-state="entry.verdict">
                                {{ verdicts[entry.verdict] }}
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <p v-else class="hint">暂无检查记录。</p>
            <p v-if="failure" class="error" role="alert">{{ failure }}</p>
            <p v-if="busy" role="status">正在提交，请勿重复操作…</p>
            <p v-else-if="loading" role="status">正在刷新报告…</p>
            <template v-else-if="loadError">
                <p class="error" role="alert">{{ loadError }}</p>
                <button type="button" class="secondary" @click="reload">
                    重试刷新
                </button>
            </template>
            <section v-else-if="cancelling" class="confirm">
                <strong>确认取消 {{ task.deviceName }} 的验收任务？</strong>
                <p>
                    相关发布将停止。取消无法撤销已经发出的安装或升级，请核对设备实际状态。
                </p>
                <div class="row-actions">
                    <button type="button" class="danger" @click="confirmCancel">
                        确认取消任务
                    </button>
                    <button type="button" class="secondary" @click="reset">
                        保留任务
                    </button>
                </div>
            </section>
            <template v-else>
                <form
                    v-if="waiting"
                    class="confirm"
                    @submit.prevent="authorize"
                >
                    <strong
                        >仅授权本次{{ upgrade ? "升级" : "安装" }} ·
                        {{ task.host }}</strong
                    >
                    <p>
                        通过预检后将实际修改测试设备，可能中断服务。请确认具备可恢复的数据备份。
                    </p>
                    <label class="choice"
                        ><input
                            type="checkbox"
                            v-model="confirmed"
                            required
                        />我已核对设备、候选版本和上方完整
                        SHA-256，确认执行本次变更。</label
                    >
                    <label
                        >当前工作台管理员密码<input
                            ref="password"
                            type="password"
                            required
                            autocomplete="current-password"
                    /></label>
                    <button type="submit" :disabled="!confirmed">
                        授权此设备
                    </button>
                </form>
                <p v-else-if="task.state === 'AWAITING_AUTH'" class="error">
                    授权窗口已结束，请刷新任务状态。
                </p>
                <div class="row-actions actions">
                    <button type="button" class="secondary" @click="reload">
                        刷新报告
                    </button>
                    <button
                        v-if="canCancel(task.state)"
                        type="button"
                        class="secondary danger"
                        @click="beginCancel"
                    >
                        取消任务
                    </button>
                </div>
            </template>
        </article>
    </AdminFormDialog>
</template>

<style scoped>
.task {
    overflow-wrap: anywhere;
    line-height: 1.55;
}
.task h3,
.task p {
    margin: 6px 0;
}
.task h4 {
    margin: 18px 0 6px;
}
.task [data-state] {
    font-weight: 700;
    color: #175a87;
}
.task :is([data-state="PASS"], [data-state="PASSED"]) {
    color: #006449;
}
.task
    :is(
        [data-state="REVIEW"],
        [data-state="UNKNOWN"],
        [data-state="AWAITING_AUTH"]
    ) {
    color: #8b4c06;
}
.task :is([data-state="FAILED"], [data-state="BLOCKED"]) {
    color: #aa2936;
}
.task .hint,
.task dt {
    color: #516b79;
    font-size: 13px;
}
.task .guide {
    background: #eff6f7;
    padding: 10px 14px;
    border-radius: 8px;
}
.facts {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px 18px;
    margin: 16px 0;
}
.full {
    grid-column: 1/-1;
}
.task dd {
    margin: 0;
    font-size: 14px;
}
.scroll {
    overflow-x: auto;
}
.scroll table {
    min-width: 500px;
}
.scroll td,
.scroll th {
    white-space: normal;
    text-align: left;
}
.task .confirm {
    display: grid;
    gap: 12px;
    padding: 16px;
    border-radius: 8px;
    border: 1px solid #d2dfe3;
    margin-top: 16px;
}
.task label.choice {
    display: flex;
    gap: 8px;
    align-items: flex-start;
}
.task label.choice input {
    flex: none;
    width: 16px;
    height: 16px;
    margin: 4px 0 0;
}
.task .actions {
    margin-top: 12px;
}
@media (max-width: 600px) {
    .facts {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
