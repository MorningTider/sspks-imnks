<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { myDevices, type SpaceDevice } from "../api/memberSpace";
import { terminalTargets, watchAccess } from "../utils/memberSpace";
import { snapshotStale } from "../utils/deviceInventory";
import PlatformDateTime from "../components/PlatformDateTime.vue";

const emit = defineEmits<{ openTerminal: [deviceId: string] }>();
const devices = ref<SpaceDevice[]>([]);
const targets = computed(
    () => new Set(terminalTargets(devices.value).map((d) => d.id)),
);
const busy = ref(false);
const now = ref(Date.now());
const error = ref("");
const statuses = {
    ONLINE: "在线",
    OFFLINE: "离线",
    NEVER: "未同步",
    DISABLED: "已停用",
};
const running = { RUNNING: "运行中", STOPPED: "已停用", UNKNOWN: "未知" };
async function load() {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        devices.value = await myDevices();
    } catch (e) {
        devices.value = [];
        error.value =
            e instanceof Error ? e.message : "设备清单不可用，请刷新。";
    } finally {
        busy.value = false;
        now.value = Date.now();
    }
}
function openTerminal(id: string) {
    if (targets.value.has(id)) emit("openTerminal", id);
}
onMounted(load);
watchAccess(load);
</script>
<template>
    <div class="device-space">
        <section class="card">
            <div class="section-head">
                <h2>已授权设备 · {{ devices.length }}</h2>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="load"
                >
                    刷新授权与清单
                </button>
            </div>
            <p>
                只显示平台已同步的数据。刷新不会连接
                NAS。使用命令行需要单独的测试机授权和本人工作台密码。
            </p>
            <p v-if="busy" role="status">正在读取设备…</p>
            <p v-else-if="error" class="error" role="alert">{{ error }}</p>
            <p v-else-if="!devices.length">目前没有已授权的设备。</p>
        </section>
        <section class="card" v-for="device in devices" :key="device.deviceId">
            <div class="section-head">
                <h2>
                    {{ device.name }} ·
                    {{ device.environment === "TEST" ? "测试" : "生产" }}
                </h2>
                <button
                    v-if="targets.has(device.deviceId)"
                    :disabled="busy"
                    type="button"
                    @click="openTerminal(device.deviceId)"
                >
                    打开命令行
                </button>
            </div>
            <template v-if="device.view">
                <p>
                    {{ statuses[device.status] ?? device.status }} ·
                    {{ device.model || "未知机型" }} ·
                    {{ device.architecture || "未知架构" }} · DSM
                    {{ device.dsmVersion || "—" }}
                </p>
                <p>
                    上次同步 <PlatformDateTime :value="device.lastSyncAt" />
                    <strong
                        v-if="
                            snapshotStale(device.lastSyncAt, device.status, now)
                        "
                        >清单可能已过期</strong
                    >
                </p>
                <details v-if="device.packages?.length">
                    <summary>套件清单 · {{ device.packages.length }}</summary>
                    <div class="inventory">
                        <table>
                            <thead>
                                <tr>
                                    <th>套件</th>
                                    <th>版本</th>
                                    <th>运行状态</th>
                                </tr>
                            </thead>
                            <tbody>
                                <tr
                                    v-for="pkg in device.packages"
                                    :key="pkg.packageId"
                                >
                                    <th scope="row">
                                        {{ pkg.name }}<br /><small>{{
                                            pkg.packageId
                                        }}</small>
                                    </th>
                                    <td>{{ pkg.version }}</td>
                                    <td>
                                        {{ running[pkg.status] ?? pkg.status }}
                                    </td>
                                </tr>
                            </tbody>
                        </table>
                    </div>
                </details>
                <p v-else>暂无套件清单。</p>
            </template>
            <p v-else>未授权查看设备清单。</p>
        </section>
    </div>
</template>
<style scoped>
.device-space {
    min-width: 0;
    overflow-wrap: anywhere;
}
.inventory {
    overflow-x: auto;
}
.inventory table {
    min-width: 28rem;
}
strong {
    color: #915313;
}
summary {
    cursor: pointer;
    color: #0b675f;
    font-weight: 700;
    padding: 10px 0;
}
</style>
