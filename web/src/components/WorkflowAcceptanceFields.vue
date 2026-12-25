<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { listDevices, type Device } from "../api/devices";
import type { WorkflowStep } from "../api/upstreamWorkflow";
import {
    acceptanceError,
    defaultPolicy,
    isSpkMatrix,
    matrixArchitectures,
    readPolicy,
    testTargets,
    verificationInputs,
} from "../utils/acceptance";

const step = defineModel<WorkflowStep>({ required: true });
const props = defineProps<{ steps: WorkflowStep[] }>();
const policy = ref(readPolicy(step.value.value));
const grouped = ref(!!policy.value?.groupName);
const devices = ref<Device[]>([]);
const loading = ref(false);
const error = ref("");
const eligible = computed(() => testTargets(devices.value));
const selectedDevice = computed(() =>
    eligible.value.devices.find(
        (device) => device.id === policy.value?.deviceId,
    ),
);
const members = computed(() =>
    eligible.value.devices.filter(
        (device) => device.groupName === policy.value?.groupName,
    ),
);
const sources = computed(() => verificationInputs(step.value, props.steps));
const selectedSource = computed(() =>
    sources.value.find((source) => source.id === step.value.input),
);
const architectures = computed(() => matrixArchitectures(selectedSource.value));
const issue = computed(() => acceptanceError(step.value, props.steps));
const dataPaths = ref(policy.value?.dataPaths.join("\n") ?? "");

let loadingPolicy = false;
watch(
    () => step.value,
    (current) => {
        loadingPolicy = true;
        policy.value = readPolicy(current.value);
        grouped.value = !!policy.value?.groupName;
        dataPaths.value = policy.value?.dataPaths.join("\n") ?? "";
        loadingPolicy = false;
    },
);
watch(
    policy,
    (value) => {
        if (value && !loadingPolicy) step.value.value = JSON.stringify(value);
    },
    { deep: true, flush: "sync" },
);
watch(
    dataPaths,
    (value) => {
        if (policy.value && !loadingPolicy)
            policy.value.dataPaths = value
                .split(/\r?\n/)
                .map((item) => item.trim())
                .filter(Boolean);
    },
    { flush: "sync" },
);

function reset() {
    grouped.value = false;
    dataPaths.value = "";
    policy.value = defaultPolicy();
}
function changeScope() {
    if (!policy.value) return;
    delete policy.value.groupName;
    delete policy.value.deviceId;
}
function changeSource() {
    step.value.targetArchitecture = null;
}
watch(
    () => step.value.targetArchitecture,
    (next, previous) => {
        if (previous && step.value.name === "实机验收 · " + previous)
            step.value.name = next ? "实机验收 · " + next : null;
    },
);
function changeMode() {
    if (policy.value?.mode === "INSTALL") {
        delete policy.value.baseline;
        policy.value.checkBackup = false;
    }
}
function changePort() {
    const value = policy.value;
    if (!value) return;
    if (!String(value.healthPort ?? "")) {
        delete value.healthPort;
        delete value.healthPath;
    } else value.healthPath ??= "/";
}
async function load() {
    if (loading.value) return;
    loading.value = true;
    error.value = "";
    try {
        devices.value = await listDevices();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "读取测试设备失败";
    } finally {
        loading.value = false;
    }
}
onMounted(load);
</script>

<template>
    <section class="acceptance-fields">
        <p class="hint">
            接在「校验套件」或多架构矩阵之后、审批之前。每个节点只验收一个
            SPK。每台测试机须由管理员独立授权，全部验收通过后才能发布。
        </p>
        <template v-if="policy">
            <label
                >候选 SPK 来源
                <select v-model="step.input" @change="changeSource">
                    <option :value="null" disabled>
                        选择已连接的校验节点或矩阵
                    </option>
                    <option
                        v-for="source in sources"
                        :key="source.id"
                        :value="source.id"
                    >
                        {{
                            source.name ||
                            (isSpkMatrix(source) ? "多架构矩阵" : "校验套件")
                        }}
                        ·
                        {{ source.id.slice(0, 8) }}
                    </option>
                </select>
            </label>
            <label v-if="isSpkMatrix(selectedSource)">
                验收架构
                <select v-model="step.targetArchitecture">
                    <option :value="null" disabled>选择一个矩阵架构</option>
                    <option
                        v-for="arch in architectures"
                        :key="arch"
                        :value="arch"
                    >
                        {{ arch }}
                    </option>
                </select>
                <small
                    >各架构至少配置一个节点。请选用能安装该制品的测试设备。</small
                >
            </label>
            <label
                >验收范围
                <select v-model="grouped" @change="changeScope">
                    <option :value="false">单台测试设备</option>
                    <option :value="true">测试设备组</option>
                </select>
            </label>
            <label v-if="grouped"
                >测试组
                <select v-model="policy.groupName" :disabled="loading">
                    <option :value="undefined" disabled>请选择测试组</option>
                    <option
                        v-if="
                            policy.groupName &&
                            !eligible.groups.includes(policy.groupName)
                        "
                        disabled
                        :value="policy.groupName"
                    >
                        {{ policy.groupName }} · 需核对
                    </option>
                    <option
                        v-for="group in eligible.groups"
                        :key="group"
                        :value="group"
                    >
                        {{ group }}
                    </option>
                </select>
            </label>
            <label v-else
                >测试设备
                <select v-model="policy.deviceId" :disabled="loading">
                    <option :value="undefined" disabled>请选择测试设备</option>
                    <option
                        v-if="policy.deviceId && !selectedDevice"
                        disabled
                        :value="policy.deviceId"
                    >
                        {{ policy.deviceId }} · 需核对
                    </option>
                    <option
                        v-for="device in eligible.devices"
                        :key="device.id"
                        :value="device.id"
                    >
                        {{ device.name }} · {{ device.host }} ·
                        {{
                            device.acceptanceChannel === "AGENT"
                                ? "Agent"
                                : "SSH"
                        }}
                        {{
                            device.snapshot?.architecture
                                ? " · " + device.snapshot.architecture
                                : ""
                        }}
                    </option>
                </select>
            </label>
            <ul
                v-if="
                    grouped &&
                    policy.groupName &&
                    eligible.groups.includes(policy.groupName)
                "
                aria-label="当前组成员"
            >
                <li v-for="device in members" :key="device.id">
                    {{ device.name }} · {{ device.host }} ·
                    {{ device.acceptanceChannel === "AGENT" ? "Agent" : "SSH" }}
                    {{
                        device.snapshot?.architecture
                            ? " · " + device.snapshot.architecture
                            : ""
                    }}
                </li>
            </ul>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <p class="hint">
                仅显示已核对 SSH 指纹并保存凭证，或已单独启用 Agent
                验收并完成配对的测试机。组内每台设备都需符合条件。执行前仍需逐台授权。
            </p>
            <button
                type="button"
                class="secondary"
                :disabled="loading"
                @click="load"
            >
                {{ loading ? "正在读取…" : "刷新可选设备" }}
            </button>
            <label
                >安装方式
                <select v-model="policy.mode" @change="changeMode">
                    <option value="INSTALL">全新安装</option>
                    <option value="UPGRADE">从指定版本升级</option>
                </select>
            </label>
            <label v-if="policy.mode === 'UPGRADE'"
                >基准版本
                <input
                    v-model.trim="policy.baseline"
                    maxlength="128"
                    placeholder="设备当前安装的 SPK 版本"
                />
            </label>
            <label
                >不可变样本文件{{
                    policy.mode === "UPGRADE" ? "（必填）" : "（可选）"
                }}
                <textarea
                    v-model="dataPaths"
                    rows="3"
                    placeholder="相对套件 var 目录，每行一个文件"
                ></textarea>
            </label>
            <p class="hint">
                最多 16 个普通文件，单个不超过 64
                MiB。升级前后核对样本，请勿填写运行中的数据库、目录、链接或机密文件。
            </p>
            <label
                >授权后超时（秒）
                <input
                    v-model.number="policy.timeoutSeconds"
                    type="number"
                    min="120"
                    max="3600"
                    step="1"
                />
            </label>
            <label
                >HTTP 健康端口（可选）
                <input
                    v-model.number="policy.healthPort"
                    type="number"
                    min="1"
                    max="65535"
                    step="1"
                    placeholder="留空则不检查"
                    @input="changePort"
                />
            </label>
            <label v-if="policy.healthPort != null"
                >HTTP 路径（要求 2xx）
                <input
                    v-model.trim="policy.healthPath"
                    maxlength="200"
                    placeholder="/"
                />
            </label>
            <label class="toggle"
                ><input
                    type="checkbox"
                    v-model="policy.restart"
                />停止并重新启动套件</label
            >
            <label class="toggle"
                ><input type="checkbox" v-model="policy.checkMenu" />检查 DSM
                主菜单注册</label
            >
            <label v-if="policy.mode === 'UPGRADE'" class="toggle"
                ><input
                    type="checkbox"
                    v-model="policy.checkBackup"
                />检查受管升级备份和清理结果</label
            >
            <p v-if="policy.checkBackup" class="hint">
                仅用于支持新版受管备份协议的升级包。
            </p>
        </template>
        <button v-else type="button" class="secondary" @click="reset">
            重置验收配置
        </button>
        <p v-if="issue" class="error" role="alert">{{ issue }}</p>
    </section>
</template>

<style scoped>
.acceptance-fields {
    display: grid;
    gap: 12px;
    min-width: 0;
    grid-template-columns: minmax(0, 1fr);
    overflow-wrap: anywhere;
}
.acceptance-fields p,
.acceptance-fields ul {
    margin: 0;
    font-size: 13px;
    line-height: 1.6;
}
.acceptance-fields ul {
    padding-left: 20px;
}
.acceptance-fields .hint {
    color: #526977;
}
.acceptance-fields select,
.acceptance-fields textarea,
.acceptance-fields input:not([type="checkbox"]) {
    width: 100%;
    min-width: 0;
}
.acceptance-fields label.toggle {
    display: flex;
    gap: 8px;
    align-items: flex-start;
    line-height: 1.4;
}
.acceptance-fields .toggle input[type="checkbox"] {
    width: 16px;
    height: 16px;
    margin: 3px 0 0;
    flex: none;
}
</style>
