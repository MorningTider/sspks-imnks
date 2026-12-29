<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listDevices, type Device } from "../api/devices";
import {
    loadExternalCatalogMatrix,
    type CatalogTarget,
} from "../api/externalSources";
import { snapshotStale } from "../utils/deviceInventory";
import type { PublicationTarget } from "../api/deviceAcceptance";

const props = defineProps<{
    modelValue: PublicationTarget | null;
    sourceId?: string;
    disabled: boolean;
    label?: string;
}>();
const emit = defineEmits<{
    "update:modelValue": [target: PublicationTarget | null];
}>();
const devices = ref<Device[]>([]);
const matrix = ref<CatalogTarget[] | null>(null);
const loading = ref(false);
const error = ref("");
const now = ref(Date.now());

function unavailable(device: Device) {
    const s = device.snapshot;
    if (!device.enabled) return "已停用";
    if (!s?.model || !s.architecture || !s.dsmVersion)
        return "请先同步完整清单";
    if (snapshotStale(device.lastSyncAt, device.status, now.value))
        return "请先刷新清单";
    if (
        matrix.value &&
        !matrix.value.some(
            (row) =>
                row.unique === s.model &&
                row.arch === s.architecture &&
                row.firmware === s.dsmVersion,
        )
    )
        return "未加入目标矩阵";
    return "";
}

const selected = computed(() => {
    const target = props.modelValue;
    if (!target) return "";
    const device = devices.value.find((d) => d.id === target.deviceId);
    if (!device || unavailable(device)) return "";
    const s = device.snapshot;
    return s?.model === target.model &&
        s.architecture === target.architecture &&
        s.dsmVersion === target.firmware
        ? device.id
        : "";
});

async function load() {
    if (loading.value) return;
    loading.value = true;
    error.value = "";
    try {
        const [registered, targets] = await Promise.all([
            listDevices(),
            props.sourceId ? loadExternalCatalogMatrix(props.sourceId) : null,
        ]);
        devices.value = registered;
        matrix.value = props.sourceId ? (targets ?? []) : null;
        now.value = Date.now();
    } catch (failure) {
        devices.value = [];
        error.value =
            failure instanceof Error ? failure.message : "无法读取设备。";
    } finally {
        loading.value = false;
    }
}

function choose(event: Event) {
    const id = (event.currentTarget as HTMLSelectElement).value;
    const device = devices.value.find((d) => d.id === id);
    now.value = Date.now();
    const s = device?.snapshot;
    emit(
        "update:modelValue",
        device && s && !unavailable(device)
            ? {
                  deviceId: device.id,
                  model: s.model,
                  architecture: s.architecture,
                  firmware: s.dsmVersion,
              }
            : null,
    );
}

onMounted(load);
</script>

<template>
    <div class="publication-target">
        <label>
            {{ label || "发布验收设备" }}
            <select
                :value="selected"
                :disabled="disabled || loading"
                required
                @change="choose"
            >
                <option value="" disabled>请选择已登记设备</option>
                <option
                    v-for="device in devices"
                    :key="device.id"
                    :value="device.id"
                    :disabled="!!unavailable(device)"
                >
                    {{ device.name }}
                    <template v-if="device.snapshot">
                        · {{ device.snapshot.model }} ·
                        {{ device.snapshot.architecture }} · DSM
                        {{ device.snapshot.dsmVersion }}</template
                    >
                    <template v-if="unavailable(device)"
                        >（{{ unavailable(device) }}）</template
                    >
                </option>
            </select>
        </label>
        <button
            type="button"
            class="secondary"
            :disabled="loading || disabled"
            @click="load"
        >
            {{ loading ? "读取中…" : "刷新设备列表" }}
        </button>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p
            v-else-if="!loading && modelValue && !selected"
            class="warn"
            role="alert"
        >
            原选择 {{ modelValue.model }} · {{ modelValue.architecture }} · DSM
            {{ modelValue.firmware }} 已变化或不可用，请重新选择。
        </p>
        <p v-else-if="!loading && !devices.length">
            请先在「群晖服务器」登记设备并同步清单。
        </p>
        <p v-if="sourceId">
            所选机型、架构和 DSM 版本须已保存到该套件源的目标矩阵。
        </p>
    </div>
</template>

<style scoped>
.publication-target {
    display: grid;
    gap: 8px;
    min-width: 0;
}
.publication-target button {
    justify-self: start;
}
.publication-target select {
    display: block;
    width: 100%;
    max-width: 100%;
}
.publication-target p {
    margin: 0;
    overflow-wrap: anywhere;
}
</style>
