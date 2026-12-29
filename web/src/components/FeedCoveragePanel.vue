<script setup lang="ts">
import { computed, ref, watch } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import AdminPagination from "./AdminPagination.vue";
import { listDevices, type Device } from "../api/devices";
import { formatDateTime } from "../utils/dateTime";
import {
    checkFeedCoverage,
    inventoryProblem,
    inventoryWarning,
} from "../utils/feedCoverage";

const open = ref(false);
const busy = ref(false);
const error = ref("");
const devices = ref<Device[]>([]);
const selected = ref("");
const report = ref<Awaited<ReturnType<typeof checkFeedCoverage>>>();
const device = computed(() =>
    devices.value.find((item) => item.id === selected.value),
);
const now = ref(Date.now());
const problem = computed(() =>
    device.value ? inventoryProblem(device.value) : "",
);
const warning = computed(() =>
    device.value ? inventoryWarning(device.value, now.value) : "",
);
const keyword = ref("");
const filter = ref("all");
const page = ref(1);
const pageSize = 20;
const rows = computed(() => report.value?.rows ?? []);
const inconsistent = computed(
    () =>
        rows.value.filter((row) => row.result === "正式目录与预览不一致")
            .length,
);
const absent = computed(() => rows.value.filter((row) => !row.offered).length);
const degraded = computed(
    () => report.value?.sources.filter((s) => s.outcome !== "LIVE") ?? [],
);
const matches = computed(() => {
    const query = keyword.value.trim().toLowerCase();
    return rows.value.filter((row) => {
        if (filter.value === "absent" && row.offered) return false;
        if (
            filter.value === "mismatch" &&
            row.result !== "正式目录与预览不一致"
        )
            return false;
        if (filter.value === "older" && row.result !== "目录较低") return false;
        if (filter.value === "newer" && row.result !== "目录较高") return false;
        return [
            row.packageId,
            row.name,
            row.version,
            row.offered,
            row.source,
            row.dependencies,
        ].some((value) => value?.toLowerCase().includes(query));
    });
});
const visible = computed(() =>
    matches.value.slice((page.value - 1) * pageSize, page.value * pageSize),
);
watch([keyword, filter], () => {
    page.value = 1;
});
watch(open, (visible, _, cleanup) => {
    if (!visible) return;
    now.value = Date.now();
    const timer = window.setInterval(() => (now.value = Date.now()), 10000);
    cleanup(() => window.clearInterval(timer));
});

function clearReport() {
    report.value = undefined;
    error.value = "";
    keyword.value = "";
    filter.value = "all";
    page.value = 1;
}

async function loadDevices() {
    if (busy.value) return;
    clearReport();
    busy.value = true;
    devices.value = [];
    try {
        const list = await listDevices();
        devices.value = list;
        if (!list.some((item) => item.id === selected.value))
            selected.value = list.length === 1 ? list[0].id : "";
    } catch (e) {
        error.value = e instanceof Error ? e.message : "无法读取设备清单。";
    } finally {
        busy.value = false;
    }
}

async function check() {
    if (busy.value || !device.value || problem.value) return;
    clearReport();
    busy.value = true;
    try {
        const result = await checkFeedCoverage(device.value);
        devices.value = devices.value.map((d) =>
            d.id === result.device.id ? result.device : d,
        );
        report.value = result;
        now.value = result.checkedAt;
    } catch (e) {
        error.value = e instanceof Error ? e.message : "无法核对正式目录。";
    } finally {
        busy.value = false;
    }
}

function show() {
    open.value = true;
    return loadDevices();
}
defineExpose({ show });
</script>

<template>
    <AdminFormDialog v-model="open" title="核对已安装套件" :busy="busy" wide>
        <p>
            此处只读取平台保存的清单，不连接
            NAS。点击「核对正式目录」后，平台按机型、芯片、固件和简体中文查询已启用的第三方源，已安装套件列表留在平台内。
        </p>
        <form class="admin-list-filters" @submit.prevent="check">
            <label v-if="devices.length" class="list-keyword"
                >设备
                <select
                    v-model="selected"
                    :disabled="busy"
                    required
                    @change="clearReport"
                >
                    <option value="" disabled>选择已登记设备</option>
                    <option
                        v-for="item in devices"
                        :key="item.id"
                        :value="item.id"
                    >
                        {{ item.name }} · {{ item.snapshot?.model || "无清单" }}
                    </option>
                </select>
            </label>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="loadDevices"
            >
                刷新设备列表
            </button>
            <button type="submit" :disabled="busy || !device || !!problem">
                核对正式目录
            </button>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="busy" role="status">
            {{
                devices.length
                    ? "正在核对本地和第三方目录…"
                    : "正在读取已保存的设备清单…"
            }}
        </p>
        <p v-else-if="!devices.length" class="empty">
            暂无已登记设备，请先在设备管理中登记并同步清单。
        </p>
        <p v-if="problem" role="status">{{ problem }}</p>
        <template v-else-if="device?.snapshot">
            <p class="device">
                {{ device.snapshot.model }} ·
                {{ device.snapshot.architecture }} · DSM
                {{ device.snapshot.dsmVersion }} ·
                {{ device.snapshot.source || "来源未知" }} 清单采样于
                {{ formatDateTime(device.lastSyncAt) }}
            </p>
            <p v-if="warning" class="notice" role="status">
                {{
                    warning
                }}，仅供历史对照。请先在设备管理中同步，再刷新设备列表。
            </p>
        </template>
        <template v-if="report">
            <div class="summary" role="status">
                <strong>已安装 {{ rows.length }} 个</strong>
                <span>目录列出 {{ rows.length - absent }} 个</span>
                <strong :class="{ attention: absent > 0 }"
                    >{{ degraded.length ? "未查到，待复核" : "未覆盖" }}
                    {{ absent }} 个</strong
                >
                <span>正式目录共 {{ report.catalogSize }} 个</span>
                <span>查询于 {{ formatDateTime(report.checkedAt) }}</span>
            </div>
            <p class="notice" role="alert" v-if="inconsistent">
                {{ inconsistent }}
                个已安装套件的正式目录与预览结果不同，来源待核实。请稍后重查，先保留原地址。
            </p>
            <ul v-if="report.sources.length">
                <li v-for="entry in report.sources" :key="entry.id">
                    {{ entry.name }} · 预览入选
                    {{ entry.offered }} 个，匹配已安装
                    {{ entry.matched }} 个，其中版本相同或更高
                    {{ entry.sameOrNewer }} 个
                </li>
            </ul>
            <p v-else>此 DSM 构建号未启用第三方聚合，仅核对平台本地正式版。</p>
            <ul v-if="degraded.length" class="notice">
                <li v-for="source in degraded" :key="source.id">
                    {{ source.name }} ·
                    {{
                        source.outcome === "FALLBACK"
                            ? "使用备用目录（" +
                              formatDateTime(source.fetchedAt) +
                              "）"
                            : "读取失败"
                    }}
                    {{ source.message }}
                </li>
            </ul>
            <p>
                已匿名查询工作台同站点的
                <code>/repository</code
                >。来源按本地候选和聚合预览核对，依赖为目录声明。群晖官方和手动安装的套件也在清单里。移除旧源前，请在
                NAS 上验证下载、依赖、安装和升级。
            </p>
            <div class="admin-list-filters">
                <label class="list-keyword"
                    >搜索套件
                    <input
                        type="search"
                        v-model="keyword"
                        placeholder="名称、ID、版本或来源"
                    />
                </label>
                <label
                    >核对结果
                    <select v-model="filter">
                        <option value="all">全部套件</option>
                        <option value="absent">
                            {{ degraded.length ? "未查到，待复核" : "未覆盖" }}
                        </option>
                        <option value="mismatch">正式目录与预览不一致</option>
                        <option value="older">目录较低</option>
                        <option value="newer">目录较高</option>
                    </select>
                </label>
            </div>
            <p v-if="!matches.length" class="empty">
                没有符合条件的已安装套件。
            </p>
            <div v-else class="config-table schedule-table">
                <table>
                    <thead>
                        <tr>
                            <th scope="col">套件 / ID</th>
                            <th scope="col">已安装</th>
                            <th scope="col">目录版本</th>
                            <th scope="col">目录来源</th>
                            <th scope="col">核对结果</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="row in visible" :key="row.packageId">
                            <th scope="row">
                                {{ row.name || row.packageId
                                }}<small
                                    v-if="
                                        row.name && row.name !== row.packageId
                                    "
                                    >{{ row.packageId }}</small
                                >
                            </th>
                            <td data-label="已安装">
                                {{ row.version || "未知" }}
                            </td>
                            <td data-label="目录版本">
                                {{ row.offered || "—"
                                }}<small v-if="row.dependencies"
                                    >依赖 {{ row.dependencies }}</small
                                >
                                <small
                                    v-if="
                                        row.offeredId &&
                                        row.offeredId !== row.packageId
                                    "
                                    >{{ row.offeredId }}</small
                                >
                            </td>
                            <td data-label="目录来源">
                                {{ row.source || "—"
                                }}<small
                                    v-if="row.outcome === 'FALLBACK'"
                                    class="attention"
                                    >备用目录</small
                                ><small v-else-if="row.outcome === 'LIVE'"
                                    >原站直连</small
                                >
                            </td>
                            <td
                                data-label="核对结果"
                                :class="{
                                    attention:
                                        !row.offered ||
                                        row.result === '目录较低' ||
                                        row.result === '正式目录与预览不一致',
                                }"
                            >
                                {{ row.result }}
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <AdminPagination
                v-model:page="page"
                label="已安装套件核对分页"
                :page-size="pageSize"
                :page-count="Math.ceil(matches.length / pageSize)"
                :total="matches.length"
            />
        </template>
    </AdminFormDialog>
</template>

<style scoped>
.summary {
    display: flex;
    flex-wrap: wrap;
    gap: 8px 20px;
    padding: 14px;
    border-radius: 8px;
    background: #eef7f6;
}
.attention,
.notice {
    color: #8a490a;
}
.notice {
    list-style-position: inside;
    padding: 10px 14px;
    border-radius: 8px;
    background: #fff5e6;
}
.device,
li,
small {
    overflow-wrap: anywhere;
}
small {
    display: block;
    font-weight: 400;
}
</style>
