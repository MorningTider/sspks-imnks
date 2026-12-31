<script setup lang="ts">
import { formatDateTime } from "../utils/dateTime";
import { computed, ref } from "vue";
import { listDevices, type Device } from "../api/devices";
import { snapshotStale } from "../utils/deviceInventory";
import DeviceAcceptancePanel from "./DeviceAcceptancePanel.vue";
import {
    listRuntimeChecks,
    recordRuntimeCheck,
    runtimeChecksPath,
    runtimeResultLabels,
    type RuntimeCheck,
} from "../api/runtimeChecks";

const props = defineProps<{
    packageId: string;
    version: string;
    artifactId: string;
    sha256: string;
    state: string;
}>();
const emit = defineEmits<{ recorded: []; rolledBack: [] }>();
const loaded = ref(false);
const devices = ref<Device[]>([]);
const deviceId = ref("");
const sampling = ref(false);
const device = computed(() =>
    devices.value.find((d) => d.id === deviceId.value),
);
const installed = computed(() =>
    device.value?.snapshot?.packages.find(
        (p) => p.packageId === props.packageId,
    ),
);
const installedMatches = computed(
    () =>
        installed.value?.version === props.version &&
        installed.value.status === "RUNNING",
);
const legacy = computed(() => deviceId.value === "legacy");
function sampled(record: Device) {
    devices.value = devices.value.map((d) => (d.id === record.id ? record : d));
    firmware.value = record.snapshot?.dsmVersion ?? "";
    result.value = "";
}
function working(value: boolean) {
    sampling.value = value;
}
function switchTarget() {
    error.value = "";
    notes.value = "";
    result.value = "";
    firmware.value = device.value?.snapshot?.dsmVersion ?? "";
}
function expand(event: Event) {
    if ((event.target as HTMLDetailsElement).open && !loaded.value) void load();
}
const records = ref<RuntimeCheck[]>([]);
const firmware = ref("");
const result = ref<RuntimeCheck["result"] | "">("");
const notes = ref("");
const busy = ref(false);
const error = ref("");
const restrictedStates = ["ARCHIVED", "PURGING", "PURGED"];

async function load() {
    if (busy.value || sampling.value) return;
    busy.value = true;
    error.value = "";
    loaded.value = true;
    try {
        records.value = (await listRuntimeChecks(props.artifactId)) ?? [];
        devices.value = await listDevices();
        if (deviceId.value && !legacy.value && !device.value) {
            deviceId.value = "";
            switchTarget();
        } else if (device.value) {
            sampled(device.value);
        }
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法读取实机验证记录。";
    } finally {
        busy.value = false;
    }
}

async function saveCheck() {
    if (busy.value || sampling.value || !result.value || !notes.value.trim())
        return;
    if (
        !legacy.value &&
        (!device.value?.enabled ||
            snapshotStale(
                device.value.lastSyncAt,
                device.value.status,
                Date.now(),
            ))
    ) {
        error.value = "请先同步此设备，登记时需要五分钟内的有效快照。";
        return;
    }
    busy.value = true;
    error.value = "";
    try {
        const record = await recordRuntimeCheck(props.artifactId, {
            ...(device.value
                ? {
                      deviceId: device.value.id,
                      sampledAt: device.value.lastSyncAt,
                  }
                : {}),
            sha256: props.sha256,
            firmware: firmware.value,
            result: result.value,
            notes: notes.value,
        });
        if (record) {
            records.value = [record, ...records.value].slice(0, 50);
            emit("recorded");
        }
        result.value = "";
        notes.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法保存实机验证记录。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <details class="runtime-checks" @toggle="expand">
        <summary>设备验收与供源回退</summary>
        <div class="chooser">
            <label
                >验收设备
                <select
                    v-model="deviceId"
                    :disabled="busy || sampling"
                    @change="switchTarget"
                >
                    <option value="" disabled>
                        选择已登记设备或原验收方式
                    </option>
                    <option v-for="d in devices" :key="d.id" :value="d.id">
                        {{ d.name }} ·
                        {{ d.environment === "TEST" ? "测试" : "生产" }} ·
                        {{ d.snapshot?.model || d.host
                        }}{{ d.enabled ? "" : "（已停用）" }}
                    </option>
                    <option value="legacy">DS920+ · 原手工验收方式</option>
                </select>
            </label>
            <button
                class="secondary"
                :disabled="busy || sampling"
                type="button"
                @click="load"
            >
                刷新设备与记录
            </button>
        </div>
        <p v-if="!busy && !devices.length">
            尚未登记设备，可先在「设备与验收 → 群晖服务器」添加设备。
        </p>
        <DeviceAcceptancePanel
            v-if="device && !restrictedStates.includes(state)"
            :key="device.id"
            :device="device"
            :locked="busy"
            :artifact-id="artifactId"
            :version="version"
            :package-id="packageId"
            :sha256="sha256"
            :state="state"
            @sampled="sampled"
            @pending="working"
            @rolled-back="emit('rolledBack')"
        />
        <h4>人工验证记录</h4>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="!records.length && !busy">暂无实机验证记录。</p>
        <ul v-else class="check-list">
            <li v-for="(record, index) in records" :key="index">
                <strong>{{ runtimeResultLabels[record.result] }}</strong>
                · {{ record.model || "DS920+（原验收方式）" }} · DSM
                {{ record.firmware }} · {{ record.actor }} ·
                <time :datetime="record.checkedAt">{{
                    formatDateTime(record.checkedAt)
                }}</time>
                <p v-if="record.deviceId" class="evidence">
                    {{
                        devices.find((d) => d.id === record.deviceId)?.name ||
                        record.deviceId
                    }}
                    · {{ record.channel || "来源未知" }} ·
                    {{ formatDateTime(record.sampledAt) }} ·
                    {{ record.installedVersion || "未安装" }}
                    {{ record.packageStatus || "" }}
                </p>
                <p>{{ record.notes }}</p>
            </li>
        </ul>
        <form
            v-if="
                (legacy || device?.enabled) && !restrictedStates.includes(state)
            "
            @submit.prevent="saveCheck"
        >
            <p>
                SHA-256 <code>{{ sha256 }}</code>
            </p>
            <a
                class="button-link secondary"
                :href="runtimeChecksPath(artifactId) + '/file'"
            >
                下载测试包
            </a>
            <p v-if="device">
                最近采集 {{ formatDateTime(device.lastSyncAt) }} ·
                {{ installed?.version || "未安装" }}
                {{
                    installed?.status || ""
                }}。仅安装版本与候选一致、运行中且兼容时可登记通过。此记录供人工复核，不触发旧版自动审批。
            </p>
            <label
                >DSM 版本
                <input
                    :readonly="!legacy"
                    v-model.trim="firmware"
                    placeholder="7.4-90080"
                    required
                    pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                    :disabled="busy"
                />
            </label>
            <label
                >验证结果
                <select v-model="result" required :disabled="busy">
                    <option disabled value="">选择实际结果</option>
                    <option
                        v-for="(label, status) in runtimeResultLabels"
                        :disabled="
                            !!device && status === 'PASSED' && !installedMatches
                        "
                        :key="status"
                        :value="status"
                    >
                        {{ label }}
                    </option>
                </select>
                <small v-if="result === 'INCOMPLETE'">
                    填写已完成和待验证的步骤。
                </small>
            </label>
            <label
                >实机记录
                <textarea
                    v-model="notes"
                    required
                    maxlength="1000"
                    rows="3"
                    placeholder="填写实际执行的安装、运行或升级步骤及结果"
                    :disabled="busy"
                ></textarea>
            </label>
            <button
                :disabled="
                    busy ||
                    sampling ||
                    !result ||
                    !notes.trim() ||
                    (!legacy && !device?.snapshot)
                "
            >
                保存验证结果
            </button>
        </form>
    </details>
</template>

<style scoped>
.runtime-checks {
    margin-top: 16px;
    border: 1px solid var(--admin-border);
    border-radius: 8px;
    padding: 12px;
}
.runtime-checks summary {
    font-weight: 650;
    cursor: pointer;
}
.chooser {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 8px 12px;
    margin-block: 16px 12px;
}
.runtime-checks .chooser label {
    flex: 1 1 16rem;
    min-width: 0;
    max-width: 32rem;
    margin: 0;
}
.chooser select {
    max-width: 100%;
}
.evidence {
    font-size: 13px;
    color: #45616c;
}
.runtime-checks label {
    display: grid;
    gap: 6px;
    margin-block: 12px;
}
.check-list {
    padding-inline-start: 20px;
    overflow-wrap: anywhere;
}
.check-list p {
    white-space: pre-wrap;
}
</style>
