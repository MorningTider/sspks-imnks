<script setup lang="ts">
import { computed, ref, onMounted, watch } from "vue";
import AdminFormDialog from "../components/AdminFormDialog.vue";
import {
    listAdminPackageIds,
    getAdminPackageVersions,
    type AdminArtifact,
} from "../api/adminPackages";
import { listDevices, type Device } from "../api/devices";
import {
    subscriptions,
    previewRelease,
    applyRelease,
    type ReleasePreview,
    type ReleaseSelection,
    type Channel,
    type Change,
    type GuardPolicy,
    type Subscription,
} from "../api/releaseChannels";
import { stateLabel } from "../api/artifactState";
import { formatDateTime } from "../utils/dateTime";
import {
    changeLabels,
    changeHints,
    channels,
    choices,
    offer,
    releaseScope,
    affectedDevices,
    sameTargets,
    readyToApply,
    validProtection,
    normalizeCertificate,
    protectionSummary,
} from "../utils/releaseChannels";

const ids = ref<string[]>([]);
const packageId = ref("");
const devices = ref<Device[]>([]);
const files = ref<AdminArtifact[]>([]);
const pins = ref<Subscription[]>([]);
const selectedIds = ref<string[]>([]);
const selectedGroups = ref<string[]>([]);
const query = ref("");
const action = ref<Change>("ASSIGN");
const channel = ref<Channel>("TEST");
const artifactId = ref("");
const policy = ref<GuardPolicy>("OFF");
const threshold = ref<number | "">(1);
const certificate = ref("");
const busy = ref("");
const error = ref("");
const notice = ref("");
const loaded = ref(false);
const showing = ref(false);
const plan = ref<ReleasePreview>();
const complete = ref(false);
const copyResult = ref("");
const pinById = computed(() => new Map(pins.value.map((p) => [p.deviceId, p])));
const scope = computed(() =>
    releaseScope(
        devices.value,
        pinById.value,
        action.value,
        selectedIds.value,
        selectedGroups.value,
    ),
);
const groups = computed(() =>
    [
        ...new Set(
            scope.value.eligible.map((d) => d.groupName).filter(Boolean),
        ),
    ].sort(),
);
const eligible = computed(() =>
    choices(files.value, packageId.value, channel.value),
);
const candidate = computed(() =>
    eligible.value.find((f) => f.id === artifactId.value),
);
const available = computed(() => {
    const keyword = query.value.trim().toLowerCase();
    return devices.value.filter((d) =>
        [d.name, d.groupName, d.snapshot?.model, d.id].some((s) =>
            s?.toLowerCase().includes(keyword),
        ),
    );
});
const selection = computed<ReleaseSelection>(() => ({
    packageId: packageId.value,
    action: action.value,
    ...(action.value === "ASSIGN"
        ? {
              channel: channel.value,
              artifactId: artifactId.value,
              policy: policy.value,
              failureThreshold:
                  policy.value === "OFF" ? 1 : Number(threshold.value),
          }
        : {}),
    ...((action.value === "ASSIGN" && certificate.value) ||
    action.value === "BIND"
        ? { certificateSha256: normalizeCertificate(certificate.value) }
        : {}),
    deviceIds: scope.value.deviceIds,
    groupNames: scope.value.groupNames,
}));
const targets = computed(() =>
    affectedDevices(scope.value.eligible, selection.value),
);
const production = computed(
    () => targets.value.filter((d) => d.environment === "PRODUCTION").length,
);
const targetIds = computed(() => new Set(targets.value.map((d) => d.id)));
const ready = computed(
    () =>
        loaded.value &&
        !!packageId.value &&
        !!targets.value.length &&
        validProtection(selection.value, targets.value.length) &&
        (action.value !== "ASSIGN" || !!candidate.value),
);
const secrets = computed(
    () => plan.value?.devices.filter((row) => !!row.url) ?? [],
);
const dangerous = computed(() =>
    ["ROTATE", "REVOKE", "BIND", "UNBIND"].includes(action.value),
);

function clearSelection() {
    selectedIds.value = [];
    selectedGroups.value = [];
    certificate.value = "";
    policy.value = "OFF";
    threshold.value = 1;
}
function checkDevice(id: string) {
    selectedIds.value = selectedIds.value.includes(id)
        ? selectedIds.value.filter((v) => v !== id)
        : [...selectedIds.value, id];
}
function perform(label: string, work: () => Promise<void>) {
    if (busy.value) return;
    busy.value = label;
    error.value = "";
    notice.value = "";
    return work()
        .catch((problem) => {
            error.value =
                problem instanceof Error
                    ? problem.message
                    : label + "失败，请刷新后重试。";
        })
        .finally(() => (busy.value = ""));
}
function refresh() {
    return perform("读取渠道", async () => {
        loaded.value = false;
        clearSelection();
        artifactId.value = "";
        query.value = "";
        ids.value = (await listAdminPackageIds()) ?? [];
        if (!ids.value.includes(packageId.value))
            packageId.value = ids.value[0] ?? "";
        const [servers, versions, existing] = await Promise.all([
            listDevices(),
            packageId.value ? getAdminPackageVersions(packageId.value) : [],
            packageId.value ? subscriptions(packageId.value) : [],
        ]);
        devices.value = servers;
        files.value = versions ?? [];
        pins.value = existing ?? [];
        loaded.value = true;
    });
}
function preview() {
    if (!ready.value) return;
    return perform("预览变更", async () => {
        const data = await previewRelease(selection.value);
        if (!data) throw new Error("未取得渠道预览，请刷新后重试。");
        plan.value = data;
        complete.value = false;
        showing.value = true;
    });
}
function confirmChange() {
    const preview = plan.value;
    if (
        !preview ||
        complete.value ||
        !ready.value ||
        !readyToApply(targets.value, preview)
    )
        return;
    return perform("应用变更", async () => {
        // 服务端即使已执行成功，客户端仍可能收不到回包。需要重新预览，避免重复轮换地址。
        loaded.value = false;
        const applied = await applyRelease(
            selection.value,
            preview.fingerprint,
        );
        if (!applied) throw new Error("未收到更新结果，请刷新并核对订阅状态。");
        const changed = new Set(applied.devices.map((d) => d.deviceId));
        pins.value = [
            ...pins.value.filter((pin) => !changed.has(pin.deviceId)),
            ...applied.devices.flatMap((d) => (d.after ? [d.after] : [])),
        ];
        plan.value = applied;
        complete.value = true;
        loaded.value = true;
        notice.value =
            changeLabels[action.value] +
            "已完成，涉及 " +
            applied.devices.length +
            " 台设备。";
    });
}
async function copyAddress(url: string) {
    try {
        await navigator.clipboard.writeText(url);
        copyResult.value = "已复制。请尽快添加到对应设备的套件中心。";
    } catch {
        copyResult.value = "浏览器未开放剪贴板，请选中地址手动复制。";
    }
}
function closeDialog() {
    showing.value = false;
}
watch(showing, (open) => {
    if (open) return;
    if (complete.value) clearSelection();
    plan.value = undefined;
    copyResult.value = "";
    complete.value = false;
});
watch(action, clearSelection);
watch([channel, action], () => (artifactId.value = ""));
onMounted(refresh);
</script>

<template>
    <section class="card release-editor" :aria-busy="!!busy">
        <div class="heading">
            <div>
                <h2>按设备分配版本</h2>
                <p>
                    每台设备可按套件单独订阅。公开源继续提供稳定版，订阅变更不会在
                    NAS 上执行安装。
                </p>
            </div>
            <button
                class="secondary"
                type="button"
                :disabled="!!busy"
                @click="refresh"
            >
                刷新列表
            </button>
        </div>
        <p v-if="error && !showing" class="error" role="alert">{{ error }}</p>
        <p v-if="busy && !showing" role="status">{{ busy }}…</p>
        <p v-if="notice && !showing" role="status" class="ok">{{ notice }}</p>
        <p v-if="loaded && !ids.length" class="empty">
            暂无套件。请先通过流水线构建安装包并完成审核。
        </p>
        <template v-if="ids.length">
            <div class="fields">
                <label
                    >套件 ID
                    <select
                        v-model="packageId"
                        :disabled="!!busy"
                        @change="refresh"
                    >
                        <option v-for="id in ids" :value="id" :key="id">
                            {{ id }}
                        </option>
                    </select>
                </label>
                <label
                    >订阅操作
                    <select v-model="action" :disabled="!!busy">
                        <option
                            v-for="(label, id) in changeLabels"
                            :key="id"
                            :value="id"
                        >
                            {{ label }}
                        </option>
                    </select>
                </label>
                <template v-if="action === 'ASSIGN'">
                    <label
                        >发布渠道
                        <select v-model="channel" :disabled="!!busy">
                            <option
                                v-for="(label, id) in channels"
                                :key="id"
                                :value="id"
                            >
                                {{ label }}
                            </option>
                        </select>
                    </label>
                    <label
                        >供给版本
                        <select
                            v-model="artifactId"
                            :disabled="!loaded || !!busy || !eligible.length"
                        >
                            <option value="" disabled>
                                {{
                                    eligible.length
                                        ? "选择版本和架构"
                                        : "暂无符合条件的版本"
                                }}
                            </option>
                            <option
                                v-for="f in eligible"
                                :key="f.id"
                                :value="f.id"
                            >
                                {{ f.version }} · {{ f.arch }} ·
                                {{ stateLabel(f.state) }}
                            </option>
                        </select>
                    </label>
                </template>
            </div>
            <div v-if="action === 'ASSIGN' || action === 'BIND'" class="fields">
                <template v-if="action === 'ASSIGN'">
                    <label
                        >灰度异常处理
                        <select v-model="policy" :disabled="!!busy">
                            <option value="OFF">手动处理</option>
                            <option value="PAUSE">暂停本批供源</option>
                            <option value="ROLLBACK">回退本批供源</option>
                        </select>
                    </label>
                    <label v-if="policy !== 'OFF'"
                        >触发设备数
                        <input
                            type="number"
                            min="1"
                            :max="Math.min(512, targets.length || 512)"
                            step="1"
                            v-model.number="threshold"
                            :disabled="!!busy"
                        />
                    </label>
                </template>
                <label
                    >客户端证书 SHA-256{{
                        action === "ASSIGN" ? "（单台首次分配可填）" : ""
                    }}
                    <input
                        v-model.trim="certificate"
                        maxlength="95"
                        :disabled="!!busy"
                        placeholder="十六进制证书指纹"
                        autocomplete="off"
                    />
                </label>
            </div>
            <p v-if="action === 'ASSIGN' && policy !== 'OFF'" class="guidance">
                本批设备在分配后出现验收失败、需复核，或新快照显示该版本停止运行时计入异常。达到阈值后处理整批订阅。无法安全回退时暂停供源，不会降级
                NAS 上的套件。
            </p>
            <p v-if="action === 'ASSIGN'" class="guidance">
                重新分配将覆盖所选设备的灰度策略，已绑定的证书保持不变。
            </p>
            <p
                v-if="
                    ['ASSIGN', 'PAUSE', 'REVOKE', 'ROLLBACK'].includes(action)
                "
                class="guidance"
            >
                设备退出保护批次后，异常阈值最高为剩余设备数。最近 5
                分钟内没有分配后的有效快照、安装版本不符或状态未知时，计为缺反馈。实机验收异常优先计入失败。
            </p>
            <p v-if="action === 'BIND' || certificate" class="guidance">
                使用前请确认设备已配置双向
                TLS。普通套件中心未提供客户端证书时，需使用设备侧代理。
            </p>
            <p class="guidance">
                {{ changeHints[action] }}
                <template v-if="action === 'ASSIGN'">{{
                    channel === "STABLE"
                        ? "稳定版只能选择已发布的安装包。"
                        : "开发版和测试版可选择已审核或已发布的安装包。"
                }}</template>
            </p>
            <p v-if="candidate" class="digest">
                {{ candidate.display_name }} · SHA-256
                <code>{{ candidate.sha256 }}</code>
            </p>
        </template>
    </section>
    <section v-if="packageId && loaded" class="card release-editor">
        <div class="heading">
            <div>
                <h2>
                    订阅设备 <small>{{ pins.length }} 台已分配</small>
                </h2>
                <p v-if="action === 'ASSIGN'">
                    按组勾选会包含当前全部组员。离组后按组分配的订阅失效。新成员需另行添加。
                </p>
                <p v-else>按组操作只影响该组已订阅此套件的设备。</p>
            </div>
            <label class="search">
                <input
                    v-model="query"
                    type="search"
                    aria-label="搜索设备"
                    placeholder="搜索设备、分组或机型"
                />
            </label>
        </div>
        <div v-if="groups.length" class="groups">
            <label v-for="group in groups" :key="group">
                <input
                    v-model="selectedGroups"
                    type="checkbox"
                    :value="group"
                    :disabled="!!busy"
                />
                {{ group }}
            </label>
        </div>
        <div class="table-scroll">
            <table class="config-table">
                <thead>
                    <tr>
                        <th>设备与分组</th>
                        <th>机型与 DSM</th>
                        <th>当前订阅</th>
                        <th>上个版本与保护策略</th>
                        <th>最近变更</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="d in available"
                        :key="d.id"
                        :class="{ chosen: targetIds.has(d.id) }"
                    >
                        <td>
                            <label class="check">
                                <input
                                    type="checkbox"
                                    :checked="targetIds.has(d.id)"
                                    :disabled="
                                        !!busy ||
                                        (action !== 'ASSIGN' &&
                                            !pinById.has(d.id)) ||
                                        selectedGroups.includes(d.groupName)
                                    "
                                    @change="checkDevice(d.id)"
                                />
                                <span :title="d.id"
                                    >{{ d.name
                                    }}<small
                                        >{{
                                            d.environment === "PRODUCTION"
                                                ? "生产"
                                                : "测试"
                                        }}
                                        · {{ d.groupName || "未分组"
                                        }}{{
                                            !d.enabled
                                                ? " · 已停用"
                                                : d.status !== "ONLINE"
                                                  ? " · 未同步或离线"
                                                  : ""
                                        }}</small
                                    ></span
                                >
                            </label>
                        </td>
                        <td>
                            {{ d.snapshot?.model || "未同步"
                            }}<small v-if="d.snapshot"
                                >{{ d.snapshot.architecture }} ·
                                {{ d.snapshot.dsmVersion }}</small
                            >
                        </td>
                        <td>
                            {{ offer(pinById.get(d.id))
                            }}<small
                                v-if="pinById.has(d.id)"
                                :title="pinById.get(d.id)?.sha256"
                                >SHA-256
                                {{
                                    pinById.get(d.id)?.sha256?.slice(0, 12)
                                }}</small
                            >
                        </td>
                        <td>
                            {{ pinById.get(d.id)?.previousVersion || "—" }}
                            <small
                                :title="
                                    pinById.get(d.id)?.certificateSha256 ?? ''
                                "
                                >{{
                                    protectionSummary(pinById.get(d.id))
                                }}</small
                            >
                        </td>
                        <td>
                            {{ formatDateTime(pinById.get(d.id)?.updatedAt)
                            }}<small>{{ pinById.get(d.id)?.actor }}</small>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <p v-if="!devices.length" class="empty">
            请先在「设备与验收 → 群晖服务器」登记设备并同步。
        </p>
        <p v-else-if="!available.length" class="empty">没有匹配的设备。</p>
        <p
            v-if="targets.length && !validProtection(selection, targets.length)"
            role="alert"
            class="error"
        >
            请检查异常设备数是否在已选范围内。证书操作仅支持直接勾选一台设备，绑定需填入
            64 位 SHA-256 指纹。
        </p>
        <div class="heading footer">
            <strong
                >已选 {{ targets.length }} 台<span
                    v-if="production"
                    class="warning"
                >
                    · 含 {{ production }} 台生产设备</span
                ></strong
            >
            <div class="actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="!!busy || !targets.length"
                    @click="clearSelection"
                >
                    清空选择
                </button>
                <button
                    type="button"
                    :disabled="!!busy || !ready"
                    @click="preview"
                >
                    预览变更
                </button>
            </div>
        </div>
    </section>
    <AdminFormDialog
        v-model="showing"
        wide
        :busy="!!busy"
        :title="complete ? '订阅变更结果' : '核对订阅变更'"
    >
        <section v-if="plan" class="release-editor">
            <strong
                >{{ packageId }} · {{ changeLabels[action] }} ·
                {{ plan.devices.length }} 台设备</strong
            >
            <p v-if="production" class="warning">
                本次涉及 {{ production }} 台生产设备。请核对下方设备和版本。
            </p>
            <p v-if="!complete">{{ changeHints[action] }}</p>
            <p v-else class="ok" role="status">{{ notice }}</p>
            <div class="table-scroll">
                <table class="config-table">
                    <thead>
                        <tr>
                            <th>设备</th>
                            <th>变更前</th>
                            <th>变更后</th>
                            <th>检查结果</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="row in plan.devices" :key="row.deviceId">
                            <td>
                                {{ row.deviceName
                                }}<small>{{ row.groupName || "未分组" }}</small>
                            </td>
                            <td>
                                {{ offer(row.before)
                                }}<small>{{
                                    protectionSummary(row.before)
                                }}</small>
                            </td>
                            <td>
                                {{ offer(row.after)
                                }}<small
                                    v-if="row.after"
                                    :title="row.after.sha256"
                                    >SHA-256
                                    {{ row.after.sha256?.slice(0, 12) }}</small
                                >
                                <small>{{
                                    protectionSummary(row.after)
                                }}</small>
                                <small v-if="row.after?.certificateSha256">{{
                                    row.after.certificateSha256
                                }}</small>
                            </td>
                            <td :class="row.problem ? 'error' : 'ok'">
                                {{
                                    row.problem ||
                                    (complete ? "已应用" : "通过")
                                }}
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <div v-if="complete && secrets.length" class="addresses">
                <h3>保存专属订阅地址</h3>
                <p>
                    地址仅在这里显示一次。持有地址即可访问对应安装包，请分开保管，避免分享或写入日志。丢失时可重置地址。
                </p>
                <label v-for="row in secrets" :key="row.deviceId"
                    >{{ row.deviceName }}
                    <span class="address">
                        <input
                            :value="row.url"
                            readonly
                            autocomplete="off"
                            spellcheck="false"
                        />
                        <button
                            type="button"
                            class="secondary"
                            @click="copyAddress(row.url!)"
                        >
                            复制地址
                        </button>
                    </span>
                </label>
                <p role="status">{{ copyResult }}</p>
            </div>
            <p v-if="error" class="error" role="alert">
                {{ error }} 请先刷新列表并核对结果。
            </p>
            <p
                v-else-if="!complete && !sameTargets(targets, plan)"
                role="alert"
                class="error"
            >
                分组成员发生变化，请刷新列表再预览。
            </p>
            <p
                v-else-if="!complete && !plan.canApply"
                role="alert"
                class="error"
            >
                所选设备未全部通过检查，本次不会修改任何订阅。
            </p>
            <div class="actions footer">
                <button
                    class="secondary"
                    type="button"
                    @click="closeDialog"
                    :disabled="!!busy"
                >
                    {{ complete ? "完成" : "返回" }}
                </button>
                <button
                    v-if="!complete"
                    type="button"
                    :class="{ danger: dangerous }"
                    :disabled="!!busy || !ready || !readyToApply(targets, plan)"
                    @click="confirmChange"
                >
                    {{ busy ? "正在应用…" : "确认" + changeLabels[action] }}
                </button>
            </div>
        </section>
    </AdminFormDialog>
</template>

<style scoped>
.release-editor {
    min-width: 0;
    overflow-wrap: anywhere;
}
.heading,
.actions,
.groups,
.check,
.address {
    display: flex;
    align-items: center;
    gap: 10px;
}
.heading,
.groups {
    flex-wrap: wrap;
}
.heading {
    justify-content: space-between;
    gap: 16px;
}
.heading h2 {
    margin: 0;
}
.release-editor p {
    font-size: 14px;
    margin: 7px 0;
}
.fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(220px, 100%), 1fr));
    gap: 14px;
    margin-top: 18px;
}
.fields label,
.addresses label {
    display: grid;
    gap: 8px;
    font-weight: 600;
    min-width: 0;
}
.fields input,
.fields select {
    font-weight: 400;
    min-width: 0;
    width: 100%;
    height: 40px;
}
.heading small {
    font-size: 13px;
    margin-left: 8px;
    font-weight: 500;
}
.release-editor small {
    color: #526b74;
}
.release-editor td small {
    display: block;
    margin-top: 4px;
    line-height: 1.4;
}
.release-editor .guidance {
    margin: 12px 0 0;
}
.digest {
    background: #f4f8f8;
    padding: 10px;
    border-radius: 6px;
}
.search {
    min-width: min(256px, 100%);
}
.groups {
    margin-top: 15px;
}
.groups label {
    display: flex;
    align-items: center;
    gap: 6px;
    border: 1px solid #d6e3e5;
    padding: 7px 10px;
    border-radius: 7px;
    cursor: pointer;
    font-size: 14px;
}
.groups label:has(input:checked),
.chosen td {
    background: #ecf8f5;
}
.check {
    cursor: pointer;
    font-weight: 600;
}
.release-editor input[type="checkbox"] {
    width: 16px;
    height: 16px;
    flex: none;
    margin: 0;
    accent-color: #08786d;
}
.table-scroll {
    overflow: auto;
    margin-top: 16px;
}
.release-editor table {
    width: 100%;
    min-width: 665px;
    margin: 0;
}
.release-editor th,
.release-editor td {
    padding: 12px;
    text-align: left;
    line-height: 1.55;
}
.footer {
    margin-top: 16px;
    padding-top: 16px;
    border-top: 1px solid #e0ebed;
}
.actions.footer {
    justify-content: flex-end;
}
.release-editor .warning {
    color: #905100;
}
.release-editor .ok {
    color: #08695a;
}
.release-editor .error {
    color: #b02732;
}
.release-editor button.danger:not(:disabled) {
    background: #af2c38;
}
.addresses {
    margin-top: 16px;
    padding: 15px;
    border: 1px solid #d0e5df;
    border-radius: 8px;
}
.addresses h3 {
    margin: 0;
}
.addresses label {
    margin-top: 10px;
}
</style>
