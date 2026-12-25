<script setup lang="ts">
import { computed, ref } from "vue";
import {
    analyzeDependencies,
    prepareTestPlan,
    type TestPlan,
    type DependencyAvailability,
} from "../api/dependencyAvailability";
import type { Device } from "../api/devices";
import {
    type CandidateIdentity,
    choiceLabel,
    dependencyConclusion,
    matchesCandidate,
    needsAttention,
} from "../utils/dependencyAvailability";
import { snapshotStale } from "../utils/deviceInventory";
import { channels } from "../utils/releaseChannels";
import AdminFormDialog from "./AdminFormDialog.vue";
import PlatformDateTime from "./PlatformDateTime.vue";

const open = ref(false);
const testDevice = ref(false);
const plan = ref<TestPlan>();
const planError = ref("");
const digest = ref("");
const busy = ref(false);
const error = ref("");
const onlyIssues = ref(false);
const target = ref<{
    deviceId: string;
    name: string;
    candidate: CandidateIdentity;
}>();
const report = ref<DependencyAvailability>();
const issues = computed(() => report.value?.items.filter(needsAttention) ?? []);
const rows = computed(() =>
    onlyIssues.value ? issues.value : (report.value?.items ?? []),
);
const kinds = { REQUIRED: "必需", RECOMMENDED: "推荐", CONFLICT: "冲突" };
const sources = {
    INSTALLED: "已安装",
    STABLE: "正式源",
    CHANNEL: "订阅渠道",
    EXTERNAL: "第三方源",
    SYNOLOGY: "群晖官方",
};

function inspect(device: Device, candidate: CandidateIdentity) {
    if (busy.value) return;
    const { artifactId, packageId, version, sha256 } = candidate;
    testDevice.value = device.environment === "TEST";
    target.value = {
        deviceId: device.id,
        name: device.name,
        candidate: { artifactId, packageId, version, sha256 },
    };
    open.value = true;
    return refresh();
}

async function refresh() {
    if (!target.value || busy.value) return;
    const { deviceId, candidate } = target.value;
    busy.value = true;
    error.value = "";
    plan.value = undefined;
    planError.value = "";
    report.value = undefined;
    onlyIssues.value = false;
    try {
        const result = await analyzeDependencies(
            deviceId,
            candidate.artifactId,
        );
        if (!result || !matchesCandidate(result, deviceId, candidate))
            throw new Error("无法核对设备与候选包，请刷新列表后重试。");
        report.value = result;
    } catch (cause) {
        error.value = cause instanceof Error ? cause.message : "依赖分析失败";
    } finally {
        busy.value = false;
    }
}
async function preparePlan() {
    if (!target.value || !testDevice.value || busy.value) return;
    busy.value = true;
    plan.value = undefined;
    planError.value = "";
    digest.value = "";
    const { deviceId, candidate } = target.value;
    try {
        const result = await prepareTestPlan(deviceId, candidate.artifactId);
        const app = result?.steps.at(-1);
        if (
            !result ||
            result.deviceId !== deviceId ||
            result.environment !== "TEST" ||
            !app ||
            app.target.sha256 !== candidate.sha256 ||
            app.target.artifactId !== candidate.artifactId
        )
            throw new Error("测试计划与当前候选不符，请重新分析。");
        if (crypto.subtle) {
            const hash = await crypto.subtle.digest(
                "SHA-256",
                new TextEncoder().encode(JSON.stringify(result)),
            );
            digest.value = Array.from(new Uint8Array(hash), (x) =>
                x.toString(16).padStart(2, "0"),
            ).join("");
        }
        plan.value = result;
    } catch (cause) {
        planError.value =
            cause instanceof Error ? cause.message : "生成测试计划失败";
    } finally {
        busy.value = false;
    }
}

function savePlan() {
    if (!plan.value) return;
    const link = document.createElement("a");
    link.download = "plan.json";
    link.href = URL.createObjectURL(
        new Blob([JSON.stringify(plan.value)], { type: "application/json" }),
    );
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

function toggleIssues() {
    onlyIssues.value = !onlyIssues.value;
}
defineExpose({ inspect });
</script>

<template>
    <AdminFormDialog v-model="open" :busy="busy" title="依赖可用性" wide>
        <section v-if="target" class="analysis">
            <div class="section-head">
                <strong
                    >{{ target.name }} · {{ target.candidate.packageId }}
                    {{ target.candidate.version }}</strong
                >
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="refresh"
                >
                    重新分析
                </button>
            </div>
            <p class="hint">
                分析只使用这台设备的同步清单和可见套件源，公开发布另行校验。安装或升级预检要求必需依赖已经安装。
            </p>
            <p v-if="busy" role="status">正在比对依赖和可用版本…</p>
            <p v-else-if="error" role="alert" class="blocked">{{ error }}</p>
            <template v-else-if="report">
                <div class="summary">
                    <strong
                        role="status"
                        :class="
                            !report.canPublish
                                ? 'blocked'
                                : issues.length
                                  ? 'warn'
                                  : 'pass'
                        "
                        >{{ dependencyConclusion(report) }}</strong
                    >
                    <p class="hint">
                        清单采样
                        <PlatformDateTime :value="report.sampledAt" /> · 分析
                        <PlatformDateTime :value="report.checkedAt" /> ·
                        {{
                            report.externalChecked
                                ? "已查询第三方目录"
                                : "未查询第三方目录"
                        }}
                    </p>
                    <p
                        v-if="
                            snapshotStale(
                                report.sampledAt,
                                'ONLINE',
                                report.checkedAt,
                            )
                        "
                        class="warn"
                    >
                        清单已过期，已装版本和渠道订阅不能单独证明必需依赖可用。请同步后再分析。
                    </p>
                    <ul v-if="report.warnings.length" class="warn">
                        <li
                            v-for="(warning, index) in report.warnings"
                            :key="index"
                        >
                            {{ warning }}
                        </li>
                    </ul>
                    <template
                        v-if="
                            report.canPublish && report.installationOrder.length
                        "
                    >
                        <h3>建议安装顺序</h3>
                        <ol>
                            <li
                                v-for="item in report.installationOrder"
                                :key="item"
                            >
                                {{ item }}
                            </li>
                        </ol>
                        <p>请按顺序安装以上依赖，同步设备后再执行预检。</p>
                    </template>
                    <p v-else-if="!report.canPublish">
                        请先解决阻断项，再重新分析安装顺序。
                    </p>
                </div>
                <section v-if="testDevice && report.canPublish" class="summary">
                    <h3>隔离测试机安装计划</h3>
                    <p>
                        按依赖顺序固定已审批的流水线包和回退包。导出后需在测试机核对摘要并单独授权。
                    </p>
                    <button
                        type="button"
                        class="secondary"
                        @click="preparePlan"
                    >
                        生成测试计划
                    </button>
                    <p v-if="planError" role="alert" class="blocked">
                        {{ planError }}
                    </p>
                    <template v-if="plan">
                        <p>
                            有效期至
                            <PlatformDateTime :value="plan.expiresAt" />
                        </p>
                        <ol>
                            <li
                                v-for="step in plan.steps"
                                :key="step.packageId"
                            >
                                {{ step.packageId }}
                                <a
                                    :href="
                                        '/api/admin/packages/' +
                                        encodeURIComponent(
                                            step.target.artifactId,
                                        ) +
                                        '/runtime-checks/file'
                                    "
                                    >目标包 {{ step.target.version }}</a
                                >
                                <a
                                    v-if="step.baseline"
                                    :href="
                                        '/api/admin/packages/' +
                                        encodeURIComponent(
                                            step.baseline.artifactId,
                                        ) +
                                        '/runtime-checks/file'
                                    "
                                    >回退包 {{ step.baseline.version }}</a
                                >
                                <span v-else>首装</span>
                            </li>
                        </ol>
                        <p
                            v-if="digest"
                            class="hint"
                            style="overflow-wrap: anywhere"
                        >
                            计划 SHA-256　{{ digest }}
                        </p>
                        <button type="button" @click="savePlan">
                            下载计划文件
                        </button>
                    </template>
                </section>
                <template v-if="report.items.length">
                    <div class="section-head">
                        <h3>依赖明细 · {{ report.items.length }} 条</h3>
                        <button
                            type="button"
                            class="secondary"
                            :aria-pressed="onlyIssues"
                            :disabled="!issues.length"
                            @click="toggleIssues"
                        >
                            {{
                                onlyIssues
                                    ? "查看全部"
                                    : "仅看待处理（" + issues.length + "）"
                            }}
                        </button>
                    </div>
                    <div class="versions">
                        <table aria-label="按来源比较依赖版本">
                            <thead>
                                <tr>
                                    <th scope="col">套件 / 约束</th>
                                    <th scope="col">已安装</th>
                                    <th scope="col">正式源</th>
                                    <th scope="col">订阅渠道</th>
                                    <th scope="col">外部目录</th>
                                    <th scope="col">采用版本</th>
                                    <th scope="col">结论与原因</th>
                                </tr>
                            </thead>
                            <tbody>
                                <tr v-for="(row, index) in rows" :key="index">
                                    <td>
                                        <strong>{{
                                            row.packageId
                                        }}</strong><small
                                            >{{ kinds[row.kind] }}
                                            {{ row.requirement }}</small
                                        ><small
                                            v-if="
                                                row.path &&
                                                row.path !== row.packageId
                                            "
                                            >{{ row.path }}</small
                                        >
                                    </td>
                                    <td>{{ row.installedVersion || "—" }}</td>
                                    <td>{{ row.stableVersion || "—" }}</td>
                                    <td>
                                        {{ row.channelVersion || "—"
                                        }}<small v-if="row.channel">{{
                                            channels[row.channel] || row.channel
                                        }}</small>
                                    </td>
                                    <td>
                                        {{ row.externalVersion || "—"
                                        }}<small v-if="row.externalName">{{
                                            row.externalName
                                        }}</small>
                                    </td>
                                    <td>
                                        {{ row.selectedVersion || "—"
                                        }}<small v-if="row.selectedSource">{{
                                            sources[row.selectedSource]
                                        }}</small>
                                    </td>
                                    <td>
                                        <strong
                                            :class="
                                                row.verdict === 'BLOCKED'
                                                    ? 'blocked'
                                                    : needsAttention(row)
                                                      ? 'warn'
                                                      : 'pass'
                                            "
                                            >{{
                                                choiceLabel(row)
                                            }}</strong><small>{{
                                            row.reason
                                        }}</small>
                                    </td>
                                </tr>
                            </tbody>
                        </table>
                    </div>
                    <p class="hint">
                        推荐依赖缺失只提醒。第三方和群晖官方版本来自公开目录，平台未下载或安装这些套件。
                    </p>
                </template>
            </template>
        </section>
    </AdminFormDialog>
</template>

<style scoped>
.analysis {
    min-width: 0;
    overflow-wrap: anywhere;
    line-height: 1.6;
}
.section-head {
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
}
.summary {
    padding: 14px 16px;
    background: #f3f8f8;
    border-radius: 8px;
    margin-bottom: 16px;
}
h3,
p,
ul,
ol {
    margin: 6px 0;
}
h3 {
    font-size: 15px;
}
ol,
ul {
    padding-left: 20px;
}
.hint,
small {
    color: #526977;
    font-weight: 400;
    font-size: 13px;
}
small {
    display: block;
}
.versions {
    overflow-x: auto;
}
.versions table {
    min-width: 880px;
    table-layout: fixed;
}
.versions th,
.versions td {
    white-space: normal;
    text-align: left;
    vertical-align: top;
}
.versions tr > :first-child,
.versions tr > :last-child {
    width: 20%;
}
.blocked {
    color: #aa2936;
}
.warn {
    color: #925309;
}
.pass {
    color: #006449;
}
</style>
