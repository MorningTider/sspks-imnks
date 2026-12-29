<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatDateTime } from "../utils/dateTime";
import { snapshotStale } from "../utils/deviceInventory";
import {
    checkUpgrade,
    syncAgent,
    syncDevice,
    listDevices,
    type Device,
    type InventoryChannel,
    type PreflightReport,
} from "../api/devices";
import {
    sourceStatus,
    setDeviceSource,
    revokeDeviceSource,
    supplyPreview,
    rollbackSupply,
    type AcceptanceSource,
    type SupplyPreview,
} from "../api/deviceAcceptance";
import DevicePreflightReport from "./DevicePreflightReport.vue";
import DependencyAvailabilityDialog from "./DependencyAvailabilityDialog.vue";

const props = defineProps<{
    device: Device;
    artifactId: string;
    packageId: string;
    version: string;
    sha256: string;
    state: string;
    locked: boolean;
}>();
const emit = defineEmits<{
    sampled: [device: Device];
    pending: [working: boolean];
    rolledBack: [];
}>();
const preview = ref<SupplyPreview>();
const dependencies = ref<InstanceType<typeof DependencyAvailabilityDialog>>();
function analyze() {
    return dependencies.value?.inspect(props.device, props);
}
const source = ref<AcceptanceSource | null>();
const report = ref<PreflightReport>();
const message = ref("");
const restored = ref(false);
const error = ref("");
const busy = ref(false);
const active = computed(
    () => props.device.enabled && !props.locked && !busy.value,
);
const ssh = computed(
    () => props.device.credentialConfigured && !!props.device.fingerprint,
);
const channel = ref<InventoryChannel>(ssh.value ? "SSH" : "AGENT");
const supportsSource = computed(() =>
    ["DRAFT", "APPROVED", "PUBLISHED"].includes(props.state),
);
const now = ref(Date.now());
let timer: number;
onMounted(() => {
    timer = window.setInterval(() => (now.value = Date.now()), 10000);
});
onUnmounted(() => window.clearInterval(timer));
const recent = computed(
    () =>
        preview.value &&
        preview.value.sampledAt === props.device.lastSyncAt &&
        !snapshotStale(props.device.lastSyncAt, props.device.status, now.value),
);
async function action(label: string, work: () => Promise<void>) {
    if (busy.value || props.locked) return;
    message.value = label;
    error.value = "";
    busy.value = true;
    emit("pending", true);
    try {
        await work();
    } catch (e) {
        error.value = e instanceof Error ? e.message : "设备验收操作失败";
    } finally {
        busy.value = false;
        emit("pending", false);
        message.value = "";
    }
}
async function readState(device: Device) {
    preview.value = undefined;
    const [subscription, supply] = await Promise.allSettled([
        sourceStatus(device.id, props.packageId),
        device.enabled && device.snapshot
            ? supplyPreview(device.id, props.artifactId)
            : Promise.resolve(null),
    ]);
    if (subscription.status === "fulfilled") {
        const current = subscription.value;
        if (
            current &&
            current.expiresAt === source.value?.expiresAt &&
            current.artifactId === source.value.artifactId
        )
            current.url = source.value.url;
        source.value = current;
    } else source.value = undefined;
    if (supply.status === "fulfilled" && supply.value) {
        if (supply.value.selected.sha256 !== props.sha256)
            throw new Error("制品摘要有变动，请重新打开版本详情。");
        preview.value = supply.value;
    }
    if (subscription.status === "rejected") throw subscription.reason;
    if (supply.status === "rejected") throw supply.reason;
}
function update() {
    return action("正在刷新设备清单", async () => {
        report.value = undefined;
        preview.value = undefined;
        const device = await (
            channel.value === "AGENT" ? syncAgent : syncDevice
        )(props.device.id);
        emit("sampled", device);
        await readState(device);
    });
}
function inspect() {
    return action("正在核对候选包和设备", async () => {
        report.value = undefined;
        preview.value = undefined;
        const result = await checkUpgrade(
            props.device.id,
            props.artifactId,
            channel.value,
        );
        if (result.sha256 !== props.sha256)
            throw new Error("制品摘要不一致，请刷新版本详情。");
        report.value = result;
        const device = (await listDevices()).find(
            (d) => d.id === props.device.id,
        );
        if (!device) throw new Error("设备已移除，请刷新设备列表。");
        emit("sampled", device);
        await readState(device);
    });
}
function refresh() {
    return action("正在读取验收地址和供源状态", async () => {
        const device = (await listDevices()).find(
            (d) => d.id === props.device.id,
        );
        if (!device) throw new Error("设备已移除，请刷新设备列表。");
        emit("sampled", device);
        await readState(device);
    });
}
async function restoreSupply() {
    const plan = preview.value;
    if (
        !active.value ||
        !recent.value ||
        !plan?.canRollback ||
        !plan.current ||
        !plan.confirmation ||
        plan.selected.artifactId !== props.artifactId
    )
        return;
    const confirmation = plan.confirmation;
    const confirmed = await confirmAdmin({
        title: "按所选设备回退全局供源",
        message:
            props.packageId +
            " · " +
            plan.model +
            " · DSM " +
            plan.dsmVersion +
            "。从 " +
            plan.current.version +
            " 回退至 " +
            plan.selected.version +
            "。将全局下架 " +
            plan.affected.length +
            " 个制品，影响 " +
            plan.devices.length +
            " 台已知设备。未登记设备也可能受影响。自动发布将暂停，相关验收地址会失效。不会降级 NAS 上已安装的套件。",
        confirmLabel: "确认全局回退",
    });
    if (
        !confirmed ||
        preview.value !== plan ||
        props.device.id !== plan.deviceId ||
        props.artifactId !== plan.selected.artifactId
    )
        return;
    return action("正在回退供源", async () => {
        preview.value = undefined;
        await rollbackSupply(
            plan.deviceId,
            plan.selected.artifactId,
            confirmation,
        );
        restored.value = true;
        emit("rolledBack");
        await readState(props.device);
    });
}
async function changeSource(mode: "create" | "replace" | "revoke") {
    const target = props.device.name + " · " + props.packageId;
    const remove = mode === "revoke";
    const create = mode === "create";
    const title = remove
        ? "撤销设备验收地址"
        : create
          ? "生成设备验收地址"
          : "切换设备验收版本";
    if (
        !(await confirmAdmin({
            title,
            message:
                target +
                "。" +
                (remove
                    ? "持有该地址的客户端将无法继续下载。"
                    : (create
                          ? "旧地址会失效。"
                          : "旧地址将改为提供选定的版本。") +
                      "持有地址的人可下载 " +
                      props.version +
                      "。此操作不会在 NAS 上安装套件。"),
            confirmLabel: title,
        }))
    )
        return;
    return action(title, async () => {
        if (remove) {
            await revokeDeviceSource(props.device.id, props.packageId);
            source.value = null;
        } else {
            if (
                snapshotStale(
                    props.device.lastSyncAt,
                    props.device.status,
                    Date.now(),
                )
            )
                throw new Error("请先刷新设备快照。");
            const result = await setDeviceSource(
                props.device.id,
                props.packageId,
                props.artifactId,
                create,
            );
            if (!result) throw new Error("未获取到设备验收源信息。");
            source.value = result;
        }
    });
}
onMounted(() => void action("正在检查供源", () => readState(props.device)));
</script>
<template>
    <div class="testing">
        <div class="actions">
            <select
                v-model="channel"
                aria-label="本次采集通道"
                :disabled="!active"
            >
                <option value="SSH" :disabled="!ssh">SSH 即时采集</option>
                <option value="AGENT">Agent 最近快照</option>
            </select>
            <button
                type="button"
                class="secondary"
                :disabled="!active"
                @click="update"
            >
                同步此设备
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="
                    !active ||
                    !supportsSource ||
                    !device.snapshot ||
                    device.status !== 'ONLINE'
                "
                @click="analyze"
            >
                分析依赖
            </button>
            <button
                type="button"
                :disabled="!active || !supportsSource"
                @click="inspect"
            >
                预检此版本
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="busy || locked"
                @click="refresh"
            >
                刷新供源状态
            </button>
        </div>
        <p>
            分析依赖使用上次同步的清单，按需查询已启用的第三方目录和群晖下载中心，不会连接
            NAS 或下载安装包。
        </p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-if="busy" role="status">{{ message }}…</p>
        <p v-if="restored" role="status">
            全局供源已回退，自动发布已暂停。NAS 上已安装的版本保持原样。
        </p>
        <p v-if="device.error" class="error">{{ device.error }}</p>
        <p v-if="!device.enabled">设备已停用，可撤销现有地址。</p>
        <p v-else-if="!device.snapshot">
            请先同步设备，取得机型、DSM 版本和套件清单。
        </p>
        <template v-if="preview">
            <p>
                <strong>{{ preview.model }}</strong> ·
                {{ preview.architecture }} · DSM {{ preview.dsmVersion }} ·
                {{ formatDateTime(preview.sampledAt) }}
            </p>
            <p v-if="!recent" class="warn">
                快照已过期或发生变化，请同步后再使用。
            </p>
            <p>
                设备当前供源
                <strong>{{
                    preview.current?.version || "暂无兼容版本"
                }}</strong>
                · 本次候选 {{ version }} ·
                {{
                    preview.compatible
                        ? "兼容"
                        : preview.compatibilityReason || "不兼容"
                }}
            </p>
            <details>
                <summary>
                    回退影响预览 · {{ preview.affected.length }} 个版本 ·
                    {{ preview.devices.length }} 台已登记设备
                </summary>
                <p v-if="preview.globalRollbackAllowed">
                    执行全局回退后，本机预计可用
                    {{ preview.after?.version || "无兼容版本" }}。
                </p>
                <p>{{ preview.scope }}</p>
                <p>
                    {{
                        preview.rollbackReason ||
                        (preview.canRollback
                            ? "满足当前供源回退条件"
                            : "当前不可回退")
                    }}
                </p>
                <ul>
                    <li v-for="item in preview.affected" :key="item.artifactId">
                        预计下架 {{ item.version }} · {{ item.arch }}
                    </li>
                    <li
                        v-for="impact in preview.devices"
                        :key="impact.deviceId"
                    >
                        {{ impact.name }} · {{ impact.model }} · DSM
                        {{ impact.dsmVersion }} ·
                        {{ impact.current?.version || "无" }} →
                        {{ impact.after?.version || "无" }}
                    </li>
                </ul>
                <p>
                    未登记设备也可能受影响。回退只改变套件源，NAS
                    上的安装版本和数据保持原样。
                </p>
                <button
                    type="button"
                    class="secondary danger"
                    v-if="preview.canRollback && preview.confirmation"
                    :disabled="!active || !recent"
                    @click="restoreSupply"
                >
                    按此机型回退全局供源
                </button>
            </details>
        </template>
        <DevicePreflightReport
            v-if="report"
            :detail="report"
            :name="device.name"
        />
        <section v-if="source !== undefined && (source || supportsSource)">
            <h4>限时验收源</h4>
            <p v-if="source">
                当前提供 {{ source.version }} · {{ source.model }} · DSM
                {{ source.dsmVersion }} ·
                {{ formatDateTime(source.expiresAt) }} 到期
            </p>
            <p v-else>未启用 · 有效期 24 小时</p>
            <p>
                验收目录核对机型、架构和固件。持有链接即可下载，请勿分享。同型号设备不能仅靠链接区分身份。
            </p>
            <div class="actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        !active ||
                        !supportsSource ||
                        !recent ||
                        !preview?.compatible
                    "
                    @click="changeSource('create')"
                >
                    {{ source ? "重新生成地址" : "生成设备验收地址" }}
                </button>
                <button
                    v-if="source && source.artifactId !== artifactId"
                    type="button"
                    class="secondary"
                    :disabled="
                        !active ||
                        !supportsSource ||
                        !recent ||
                        !preview?.compatible
                    "
                    @click="changeSource('replace')"
                >
                    用原地址供给此版本
                </button>
                <button
                    v-if="source"
                    class="secondary danger"
                    type="button"
                    :disabled="busy || locked"
                    @click="changeSource('revoke')"
                >
                    撤销地址
                </button>
            </div>
            <label v-if="source?.url"
                >仅本次显示，请及时保存
                <input
                    readonly
                    :value="source.url"
                    spellcheck="false"
                    autocomplete="off"
                />
            </label>
        </section>
    </div>
    <DependencyAvailabilityDialog ref="dependencies" />
</template>
<style scoped>
.testing {
    background: #f6f9f9;
    border: 1px solid #d2e2e4;
    padding: 14px;
    border-radius: 8px;
    line-height: 1.55;
    overflow-wrap: anywhere;
}
.actions {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
}
.actions select {
    width: auto;
    max-width: 100%;
}
.testing p,
.testing h4 {
    margin: 10px 0;
}
.testing section {
    padding-top: 6px;
    margin-top: 14px;
    border-top: 1px solid #d2e2e4;
}
.testing label {
    display: grid;
    gap: 6px;
    margin-top: 8px;
}
.testing summary {
    cursor: pointer;
    font-weight: 600;
}
.warn {
    color: #8c5004;
}
.danger {
    color: #a52a38;
}
</style>
