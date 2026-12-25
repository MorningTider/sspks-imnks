<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { myDevices, type SpaceDevice } from "../api/memberSpace";
import { terminalTargets, watchAccess } from "../utils/memberSpace";
import { snapshotStale } from "../utils/deviceInventory";
import AdminFormDialog from "../components/AdminFormDialog.vue";
import AdminPagination from "../components/AdminPagination.vue";
import PlatformDateTime from "../components/PlatformDateTime.vue";

const emit = defineEmits<{ openTerminal: [deviceId: string] }>();
const devices = ref<SpaceDevice[]>([]);
const targets = computed(
    () => new Set(terminalTargets(devices.value).map((d) => d.id)),
);
const selectedId = ref("");
const selected = computed(() =>
    devices.value.find((device) => device.deviceId === selectedId.value),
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
const inventoryOpen = ref(false);
const page = ref(1);
const query = ref("");
const keyword = computed({
    get: () => query.value,
    set(value: string) {
        query.value = value;
        page.value = 1;
    },
});
const pageSize = 10;
const scroller = ref<HTMLElement>();
const packages = computed(() =>
    selected.value?.view ? (selected.value.packages ?? []) : [],
);
const matches = computed(() => {
    const term = keyword.value.trim().toLowerCase();
    return packages.value.filter((pkg) =>
        (pkg.name + " " + pkg.packageId).toLowerCase().includes(term),
    );
});
const pageCount = computed(() =>
    Math.max(1, Math.ceil(matches.value.length / pageSize)),
);
const rows = computed(() =>
    matches.value.slice((page.value - 1) * pageSize, page.value * pageSize),
);
watch([keyword, page], () => scroller.value?.scrollTo(0, 0), { flush: "post" });

function openInventory() {
    keyword.value = "";
    inventoryOpen.value = true;
}
function select(id: string) {
    inventoryOpen.value = false;
    keyword.value = "";
    selectedId.value = id;
}
function back() {
    select("");
}
async function load() {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        const incoming = await myDevices();
        const previous = selected.value;
        devices.value = incoming;
        if (
            previous &&
            (!selected.value ||
                (previous.view && !selected.value.view) ||
                (previous.terminal && !selected.value.terminal))
        ) {
            back();
        }
        page.value = Math.min(page.value, pageCount.value);
    } catch (e) {
        devices.value = [];
        back();
        error.value =
            e instanceof Error ? e.message : "设备清单不可用，请刷新。";
    } finally {
        busy.value = false;
        now.value = Date.now();
    }
}
function openTerminal() {
    if (!busy.value && targets.value.has(selectedId.value)) {
        emit("openTerminal", selectedId.value);
    }
}
onMounted(load);
watchAccess(load);
</script>
<template>
    <section class="card device-space">
        <template v-if="!selected">
            <h2>已授权设备 · {{ devices.length }}</h2>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <p v-if="!busy && !error && !devices.length">
                目前没有已授权的设备。
            </p>
            <button
                v-if="!devices.length && !busy"
                type="button"
                class="secondary"
                @click="load"
            >
                刷新授权与清单
            </button>
            <button
                v-for="device in devices"
                :key="device.deviceId"
                type="button"
                class="secondary server-entry"
                :disabled="busy"
                @click="select(device.deviceId)"
            >
                <span
                    >{{ device.name }} ·
                    {{ device.environment === "TEST" ? "测试" : "生产" }}</span
                >
                <span v-if="device.view">{{
                    statuses[device.status] ?? device.status
                }}</span>
                <span aria-hidden="true">›</span>
            </button>
        </template>
        <template v-else>
            <div class="section-head">
                <h2>
                    {{ selected.name }} ·
                    {{ selected.environment === "TEST" ? "测试" : "生产" }}
                </h2>
                <button type="button" class="secondary" @click="back">
                    返回我的设备
                </button>
            </div>
            <p>只显示平台已同步的数据。刷新不会连接 NAS。</p>
            <div class="row-actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="load"
                >
                    刷新授权与清单
                </button>
                <button
                    v-if="selected.view && packages.length"
                    class="secondary"
                    type="button"
                    aria-haspopup="dialog"
                    @click="openInventory"
                >
                    套件清单 · {{ packages.length }}
                </button>
                <button
                    v-if="targets.has(selected.deviceId)"
                    :disabled="busy"
                    type="button"
                    aria-haspopup="dialog"
                    @click="openTerminal"
                >
                    打开命令行
                </button>
            </div>
            <template v-if="selected.view">
                <p>
                    {{ statuses[selected.status] ?? selected.status }} ·
                    {{ selected.model || "未知机型" }} ·
                    {{ selected.architecture || "未知架构" }} · DSM
                    {{ selected.dsmVersion || "—" }}
                </p>
                <p>
                    上次同步 <PlatformDateTime :value="selected.lastSyncAt" />
                    <strong
                        v-if="
                            snapshotStale(
                                selected.lastSyncAt,
                                selected.status,
                                now,
                            )
                        "
                        >清单可能已过期</strong
                    >
                </p>
                <p v-if="!packages.length">暂无套件清单。</p>
                <AdminFormDialog
                    v-model="inventoryOpen"
                    :title="'套件清单 · ' + selected.name"
                    class="inventory-dialog"
                >
                    <input
                        type="search"
                        v-model="keyword"
                        aria-label="查找套件"
                        placeholder="搜索套件名称或 ID"
                    />
                    <div
                        v-if="rows.length"
                        ref="scroller"
                        class="inventory"
                        tabindex="0"
                        role="region"
                        aria-label="套件列表"
                    >
                        <table>
                            <thead>
                                <tr>
                                    <th scope="col">套件</th>
                                    <th scope="col">版本</th>
                                    <th scope="col">运行状态</th>
                                </tr>
                            </thead>
                            <tbody>
                                <tr v-for="pkg in rows" :key="pkg.packageId">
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
                    <p v-else role="status">没有匹配的套件。</p>
                    <AdminPagination
                        v-model:page="page"
                        label="套件清单分页"
                        :page-count="pageCount"
                        :page-size="pageSize"
                        :total="matches.length"
                    />
                </AdminFormDialog>
            </template>
            <p v-else>未授权查看设备清单。</p>
        </template>
        <p v-if="busy" role="status">正在读取设备…</p>
    </section>
</template>
<style scoped>
.device-space {
    min-width: 0;
    overflow-wrap: anywhere;
}
.section-head {
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
}
h2 {
    margin: 0;
}
.server-entry {
    justify-content: flex-start;
    text-align: left;
    margin-top: 12px;
    width: 100%;
    white-space: normal;
}
.server-entry span:first-child {
    margin-right: auto;
}
.server-entry span:last-child {
    font-size: 20px;
}
.inventory-dialog[open] {
    display: flex;
    flex-direction: column;
    overscroll-behavior: contain;
}
.inventory-dialog :deep(.dialog-header button) {
    flex-shrink: 0;
}
.inventory {
    overflow: auto;
    min-height: 8rem;
    max-height: 55dvh;
    margin-top: 12px;
    overscroll-behavior: contain;
}
.inventory table {
    display: table;
    table-layout: fixed;
    overflow: visible;
    margin: 0;
}
.inventory td,
.inventory th {
    padding: 10px 6px;
}
.inventory thead th {
    position: sticky;
    top: 0;
}
.inventory tbody th {
    background: transparent;
    color: var(--admin-ink);
}
strong {
    color: #915313;
}
@media (max-width: 480px) {
    .admin-pagination {
        justify-content: space-between;
        padding: 6px;
        gap: 4px;
    }
    .admin-pagination :deep(button) {
        padding-inline: 6px;
    }
    .admin-pagination :deep(.admin-page-status) {
        display: grid;
        gap: 2px;
        font-size: 12px;
        text-align: center;
    }
}
</style>
