<script setup lang="ts">
import WorkerSchedulingFields from "./WorkerSchedulingFields.vue";
import StageLimitsEditor from "./StageLimitsEditor.vue";
import LineListField from "./LineListField.vue";
import OperationsPolicyFields from "./OperationsPolicyFields.vue";
import ServicePolicyFields from "./ServicePolicyFields.vue";
import MirrorRegistry from "./MirrorRegistry.vue";
import { computed, ref, onMounted } from "vue";
import {
    readAutomation,
    automationUrl,
    type Automation,
    type Limits,
} from "../api/automation";
import { request } from "../api/request";
import { confirmAdmin } from "../utils/adminConfirmation";
import { fixedImage, parseToolVersions } from "../utils/toolVersions";

import {
    automationSections,
    mergeSection,
    type AutomationSection,
} from "../utils/automationSections";

const props = defineProps<{
    presetsOnly?: boolean;
    section?: AutomationSection;
}>();
const scope = computed(() =>
    props.presetsOnly ? "presets" : (props.section ?? "workers"),
);
const hasOperations = computed(() =>
    ["monitoring", "publishing", "catalogPolicy"].includes(scope.value),
);
const needsLimits = computed(
    () =>
        scope.value === "routes" ||
        scope.value === "workers" ||
        hasOperations.value,
);
const environmentPanel = ref<HTMLDetailsElement>();
const serviceFields = ref<InstanceType<typeof ServicePolicyFields>>();
const environmentError = ref("");
const toolLists = ref<string[]>([]);
const policy = ref<Automation | null>(null);
const limits = ref<Limits | null>(null);
const locked = ref<string[]>([]);
const ids = ref("");
const busy = ref(false);
const error = ref("");
const message = ref("");
function clearMessage() {
    message.value = "";
}
interface Revision {
    revision: number;
    operator: string | null;
    savedAt: string;
}
const revisions = ref<Revision[]>([]);
const prior = ref(1);
const emit = defineEmits<{ saved: [] }>();
const destinations = computed(() => [
    ...(limits.value?.mirrors ?? []),
    ...(limits.value?.allowManaged ? limits.value.managed : []),
]);
const sources = computed(() =>
    Array.from(
        new Set([
            ...(limits.value?.registries ?? []),
            ...(limits.value?.mirrors.map((m) => m.origin) ?? []),
        ]),
    ),
);
const queue = [
    ["queueMinutes", "排队上限（分）", 1, 10080],
    ["scheduleRetries", "调度补试次数", 0, 5],
    ["retryMinutes", "补试间隔（分）", 0, 1440],
    ["transferAttempts", "传输总尝试次数", 1, 5],
    ["transferDelaySeconds", "传输间隔（秒）", 1, 900],
] as const;
const resources = [
    ["buildSeconds", "构建时限（秒）", 60, 3600],
    ["clientGiB", "BuildKit 客户端（GiB）", 1, 16],
    ["builderGiB", "BuildKit 后端（GiB）", 1, 64],
    ["builderCpus", "BuildKit 后端 CPU", 1, 2],
    ["builderPids", "BuildKit 后端进程数", 16, 512],
    ["containerPids", "步骤容器进程数", 16, 128],
    ["logDays", "日志保留（天）", 1, 3650],
    ["recoveryDays", "归档可恢复（天）", 1, 3650],
] as const;
const visibleResources = computed(() =>
    resources.filter(
        ([key]) =>
            (key === "logDays" || key === "recoveryDays") ===
            (scope.value === "retention"),
    ),
);
const timers = [
    ["connectSeconds", "连接", 60],
    ["readSeconds", "读取", 300],
    ["fileSeconds", "单文件", 900],
    ["batchSeconds", "整批", 3600],
] as const;
const executors = [
    "shell",
    "buildkit-shell",
    "python-script",
    "maven",
    "npm",
    "pnpm",
    "python",
    "test-shell",
    "compose",
];
const baseline = ref("");
const savedOperations = computed(() =>
    baseline.value
        ? (JSON.parse(baseline.value) as Automation).operations
        : undefined,
);
function restoredOperations() {
    message.value = "已载入本组部署默认值，请保存策略后生效。";
}
function apply(value: Automation) {
    environmentError.value = "";
    if (scope.value === "network") {
        value.services.githubTimeoutSeconds ??= 45;
        value.services.githubFallbackProxies ??= [];
    }
    if (scope.value === "workers") {
        value.resourceScheduling ??= false;
        value.maxBuildsPerHost ??= 2;
        value.cpuPressurePercent ??= 85;
        value.memoryHeadroomMiB ??= 2048;
        value.dockerHeadroomMiB ??= 1024;
    }
    if (props.presetsOnly)
        for (const env of value.environments) env.platform ??= "";
    policy.value = value;
    ids.value = value.protectedIds.join("\n");
    toolLists.value = value.environments.map((env) =>
        Object.entries(env.tools ?? {})
            .map(([name, version]) => name + "=" + version)
            .join("\n"),
    );
}
function addEnvironment() {
    if (!policy.value || policy.value.environments.length >= 50) return;
    policy.value.environments.push({
        name: "",
        image: "",
        executor: "shell",
        dependency: "",
        platform: "",
        tools: null,
    });
    toolLists.value.push("");
}
function removeEnvironment(index: number) {
    policy.value?.environments.splice(index, 1);
    toolLists.value.splice(index, 1);
}
function validateEnvironment(index: number) {
    const env = policy.value!.environments[index];
    if (
        !env.name ||
        policy.value!.environments.some(
            (other, i) => i !== index && other.name === env.name,
        )
    ) {
        throw new Error("请填写唯一的环境名称。");
    }
    if (!fixedImage.test(env.image))
        throw new Error("请填写固定镜像及完整的 SHA-256 摘要。");
    if (env.platform && !["linux/amd64", "linux/arm64"].includes(env.platform))
        throw new Error("请选择支持的目标架构。");
    const tools = parseToolVersions(toolLists.value[index]);
    if (tools && !env.platform)
        throw new Error("填写工具版本后，请指定镜像的目标架构。");
    return tools;
}
async function load() {
    busy.value = true;
    message.value = error.value = "";
    try {
        const [value, readOnly, changes, caps] = await Promise.all([
            readAutomation(),
            scope.value !== "publishing"
                ? null
                : request<string[]>(
                      "/api/admin/platform/settings/locked-packages",
                  ),
            props.presetsOnly
                ? null
                : request<Revision[]>(automationUrl + "/revisions"),
            !needsLimits.value
                ? null
                : request<Limits>("/api/admin/platform/settings/limits"),
        ]);
        if (!value || (needsLimits.value && !caps))
            throw new Error("平台没有返回运行策略");
        apply(value);
        baseline.value = JSON.stringify(value);
        locked.value = readOnly ?? [];
        revisions.value = changes ?? [];
        limits.value = caps;
        prior.value = Math.max(1, value.revision - 1);
    } catch (e) {
        error.value = e instanceof Error ? e.message : "读取策略失败";
    } finally {
        busy.value = false;
    }
}
function selectRevision(id: number) {
    prior.value = id;
    void restore();
}
async function restore() {
    if (!policy.value || busy.value) return;
    busy.value = true;
    error.value = message.value = "";
    try {
        const value = await readAutomation(prior.value);
        if (value) {
            apply(mergeSection(JSON.parse(baseline.value), value, scope.value));
            message.value =
                "仅载入本页在修订 " +
                prior.value +
                " 中的配置，检查后保存为新修订。";
        }
    } catch (e) {
        error.value = e instanceof Error ? e.message : "读取修订失败";
    } finally {
        busy.value = false;
    }
}
function addRoute() {
    if (!policy.value) return;
    const source = sources.value.find(
        (s) => !policy.value?.runtime.routes.some((r) => r.source === s),
    );
    if (source)
        policy.value.runtime.routes.push({
            name: new URL(source).hostname,
            source,
            destination: source,
            enabled: true,
        });
}
async function save() {
    if (!policy.value || busy.value) return;
    if (serviceFields.value?.githubProblem) return;
    const old = JSON.parse(baseline.value) as Automation;
    const data = mergeSection(old, policy.value, scope.value);
    environmentError.value = error.value = message.value = "";
    if (props.presetsOnly)
        for (let index = 0; index < data.environments.length; index++) {
            try {
                data.environments[index].tools = validateEnvironment(index);
            } catch (failure) {
                environmentError.value =
                    "构建环境 " +
                    (index + 1) +
                    " · " +
                    (failure instanceof Error
                        ? failure.message
                        : "请核对工具版本。");
                if (environmentPanel.value) {
                    environmentPanel.value.open = true;
                    environmentPanel.value.scrollIntoView({ block: "start" });
                }
                return;
            }
        }
    if (scope.value === "publishing") {
        data.protectedIds = Array.from(
            new Set(ids.value.split(/[\s,，]+/).filter(Boolean)),
        );
        data.runtime.acceptanceFirmware =
            data.runtime.acceptanceFirmware?.trim() || null;
        data.runtime.publisher = data.runtime.publisher?.trim() || null;
    }
    if (scope.value === "workers" || scope.value === "retention")
        for (const [key] of visibleResources.value)
            if (!data.runtime[key]) data.runtime[key] = null;
    if (scope.value === "discovery")
        for (const key of ["upstreamCron", "catalogCron", "zone"] as const)
            data.services[key] = data.services[key]?.trim() || null;

    const warning =
        data.runtime.logDays !== old.runtime.logDays ||
        data.runtime.recoveryDays !== old.runtime.recoveryDays
            ? "保留期限会影响已有日志和归档。"
            : old.protectedIds.some((id) => !data.protectedIds.includes(id))
              ? "移除平台保护后，后续审批将使用新的保护清单。"
              : "";
    if (
        warning &&
        !(await confirmAdmin({
            title: "确认策略变更",
            message: warning,
            confirmLabel: "保存新修订",
        }))
    )
        return;
    busy.value = true;
    try {
        await request(automationUrl, {
            method: "PUT",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify(data),
        });
        await load();
        if (!error.value) {
            message.value = props.presetsOnly
                ? "预设已保存，已有配方保持不变。"
                : "已保存本页配置。";
            emit("saved");
        }
    } catch (e) {
        error.value = e instanceof Error ? e.message : "保存策略失败";
    } finally {
        busy.value = false;
    }
}
onMounted(load);
</script>

<template>
    <section class="card policy">
        <p v-if="!policy && busy" role="status">正在读取策略…</p>
        <header>
            <h2>{{ automationSections[scope] }}</h2>
            <span v-if="policy">修订 {{ policy.revision }}</span>
            <button
                class="secondary"
                type="button"
                :disabled="busy"
                @click="load"
            >
                重新载入
            </button>
        </header>
        <form v-if="policy" @submit.prevent="save" @input="clearMessage">
            <fieldset :disabled="busy">
                <OperationsPolicyFields
                    v-if="
                        hasOperations && policy.operations && limits?.operations
                    "
                    v-model="policy.operations"
                    :limits="limits.operations"
                    :section="scope"
                    :saved="savedOperations"
                    @restore="restoredOperations"
                />
                <WorkerSchedulingFields
                    v-if="scope === 'workers'"
                    v-model="policy"
                />
                <details v-if="scope === 'workers'" open>
                    <summary>队列与重试</summary>
                    <div class="fields">
                        <label
                            v-for="[key, label, min, max] in queue"
                            :key="key"
                            >{{ label
                            }}<input
                                type="number"
                                v-model.number="policy[key]"
                                :min="min"
                                :max="max"
                                required
                        /></label>
                    </div>
                    <p>
                        GitHub 限流或网络中断后按补试间隔自动补查，至少等待 1
                        分钟，后续间隔逐次翻倍，并遵守上游恢复时间。次数为 0
                        时关闭补试。
                    </p>
                    <p>
                        同一版本只有一个节点失败时，领取前排队超时、新版 Worker
                        在放行前失联或出现内存、磁盘不足，以及执行项目命令前的源码、Docker、依赖传输临时故障，均可在达到间隔后的定时检查中补试原节点。
                    </p>
                    <p>
                        资源调度开启时，资源不足的任务重新排队后，前 30
                        秒优先由其他宿主领取。已执行的命令、授权、证书、摘要校验、验收或发布失败需人工处理。手动重试不占调度额度。
                    </p>
                </details>
                <details v-if="scope === 'routes' && limits" open>
                    <summary>下载时限与来源映射</summary>
                    <p>
                        这里管理锁文件中的固定下载地址。要为自动构建按语言配置首选源和备用源，请打开「网络与下载
                        →
                        依赖源」。映射只替换来源，保留路径和摘要。停用后停止访问该源。代理{{
                            limits.proxy ? "已启用" : "未配置"
                        }}。
                    </p>
                    <div class="fields">
                        <label v-for="[key, label, max] in timers" :key="key"
                            >{{ label }}（秒）<input
                                v-model.number="policy.runtime[key]"
                                type="number"
                                min="1"
                                :max="max"
                                required
                        /></label>
                    </div>
                    <MirrorRegistry
                        :limits="limits"
                        @updated="limits = $event"
                    />
                    <div
                        class="fields row"
                        v-for="(route, i) in policy.runtime.routes"
                        :key="i"
                    >
                        <label
                            >名称<input
                                v-model.trim="route.name"
                                maxlength="64"
                                required
                        /></label>
                        <label
                            >原始来源<select
                                v-model="route.source"
                                @change="route.destination = route.source"
                            >
                                <option v-for="s in sources" :key="s">
                                    {{ s }}
                                </option>
                            </select></label
                        >
                        <label
                            >下载目标<select v-model="route.destination">
                                <option :value="route.source">原站</option>
                                <option
                                    v-for="m in destinations.filter(
                                        (m) => m.origin !== route.source,
                                    )"
                                    :key="m.origin"
                                    :value="m.origin"
                                >
                                    {{ m.origin }} ·
                                    {{
                                        m.authenticated ? "已绑定令牌" : "匿名"
                                    }}
                                </option>
                            </select></label
                        >
                        <label
                            ><input
                                type="checkbox"
                                v-model="route.enabled"
                            />启用</label
                        ><button
                            type="button"
                            @click="policy.runtime.routes.splice(i, 1)"
                        >
                            移除规则
                        </button>
                    </div>
                    <button
                        type="button"
                        @click="addRoute"
                        :disabled="
                            policy.runtime.routes.length >= sources.length
                        "
                    >
                        添加来源规则
                    </button>
                </details>
                <details v-if="scope === 'monitoring'" open>
                    <summary>运行监控告警</summary>
                    <p>
                        达到阈值后在运行监控中按项目合并提示，恢复后自动解除。触发和解除会写入平台事件，可在
                        Webhook 通道订阅运行告警。
                    </p>
                    <div class="fields">
                        <label
                            >排队或调度延迟（分）<input
                                required
                                type="number"
                                min="1"
                                max="1440"
                                v-model.number="
                                    policy.runtime.warnings.overdueMinutes
                                "
                        /></label>
                        <label
                            >连续构建失败（次）<input
                                required
                                type="number"
                                min="2"
                                max="50"
                                v-model.number="
                                    policy.runtime.warnings.consecutiveFailures
                                "
                        /></label>
                        <label
                            >缓存可用空间低于（GiB）<input
                                required
                                type="number"
                                min="2"
                                max="1024"
                                v-model.number="
                                    policy.runtime.warnings.cacheFreeGiB
                                "
                        /></label>
                    </div>
                </details>
                <details v-if="scope === 'publishing'" open>
                    <summary>静态校验与供源预览</summary>
                    <div class="fields">
                        <label
                            >未指定设备时的默认 DSM 版本<input
                                v-model.trim="policy.runtime.acceptanceFirmware"
                                placeholder="留空继承部署目标"
                                maxlength="18"
                        /></label>
                    </div>
                    <p>
                        用于没有设备目标的校验和旧版供源入口。已登记设备按其清单中的机型、架构和
                        DSM 版本校验。保存后会保留已有节点和自动发布规则的版本。
                    </p>
                </details>
                <details
                    v-if="scope === 'workers' || scope === 'retention'"
                    open
                >
                    <summary>
                        {{ scope === "workers" ? "执行额度" : "保留期限" }}
                    </summary>
                    <p v-if="scope === 'workers' && limits">
                        空白沿用部署值。当前构建时限上限
                        {{ limits.buildSeconds }} 秒。运行镜像和 Worker
                        的目标架构必须一致，支持 Linux amd64 和
                        arm64。超出节点能力的任务无法领取。
                    </p>
                    <p v-else>空白沿用部署值。调整期限会影响已有日志和归档。</p>
                    <div
                        class="fields"
                        :class="{ 'execution-limits': scope === 'workers' }"
                    >
                        <label
                            v-for="[key, label, min, max] in visibleResources"
                            :key="key"
                            >{{ label
                            }}<input
                                type="number"
                                v-model.number="policy.runtime[key]"
                                :min="min"
                                :max="
                                    key === 'buildSeconds' && limits
                                        ? limits.buildSeconds
                                        : max
                                "
                                placeholder="沿用部署值"
                        /></label>
                    </div>
                </details>
                <details
                    v-if="presetsOnly"
                    ref="environmentPanel"
                    :open="presetsOnly"
                >
                    <summary>
                        构建环境 · {{ policy.environments.length }}
                    </summary>
                    <p>
                        填写目标架构和镜像内的实际工具版本后，自动接入会优先匹配兼容预设。要新增独立编译工具，请选
                        shell
                        执行器，留空离线依赖，保存后到「语言与工具规则」登记工具和标记文件。已有配方保持不变。
                    </p>
                    <p v-if="environmentError" class="error" role="alert">
                        {{ environmentError }}
                    </p>
                    <div
                        v-for="(env, i) in policy.environments"
                        :key="i"
                        class="fields row"
                    >
                        <label
                            >名称<input
                                v-model.trim="env.name"
                                maxlength="48"
                                required
                        /></label>
                        <label
                            >执行器<select v-model="env.executor">
                                <option v-for="e in executors" :key="e">
                                    {{ e }}
                                </option>
                            </select></label
                        >
                        <label
                            >目标架构
                            <select v-model="env.platform">
                                <option value="">不参与自动匹配</option>
                                <option value="linux/amd64">
                                    x86_64 · linux/amd64
                                </option>
                                <option value="linux/arm64">
                                    ARM64 · linux/arm64
                                </option>
                            </select>
                        </label>
                        <label
                            >固定镜像<input
                                v-model.trim="env.image"
                                placeholder="镜像地址@sha256:…"
                                required
                        /></label>
                        <label
                            >离线依赖 SHA-256<input
                                v-model.trim="env.dependency"
                                pattern="[a-f0-9]{64}"
                                placeholder="可选"
                        /></label>
                        <LineListField
                            v-model="toolLists[i]"
                            class="tool-list"
                            label="工具版本"
                            :max-rows="20"
                            placeholder="工具名=准确版本号，例如 node=22.2.0"
                            :disabled="busy"
                            @update:model-value="clearMessage"
                        />
                        <StageLimitsEditor :value="env" />
                        <button type="button" @click="removeEnvironment(i)">
                            移除环境
                        </button>
                    </div>
                    <button
                        type="button"
                        :disabled="policy.environments.length >= 50"
                        @click="addEnvironment"
                    >
                        添加环境
                    </button>
                </details>
                <details v-if="scope === 'publishing'" open>
                    <summary>署名与发布保护</summary>
                    <p>部署锁定项（只读）　{{ locked.join("、") || "无" }}</p>
                    <div class="fields publishing">
                        <label
                            >新增配方默认发布者<input
                                v-model.trim="policy.runtime.publisher"
                                placeholder="沿用部署值"
                                maxlength="80"
                        /></label>
                        <LineListField
                            v-model="ids"
                            label="额外保护的套件 ID"
                            placeholder="输入套件 ID"
                            :max-rows="100"
                            :disabled="busy"
                            @update:model-value="clearMessage"
                        />
                    </div>
                </details>
                <ServicePolicyFields
                    v-if="
                        scope === 'discovery' ||
                        scope === 'network' ||
                        scope === 'monitoring' ||
                        scope === 'budgets'
                    "
                    :section="scope"
                    :key="policy.revision"
                    ref="serviceFields"
                    v-model="policy.services"
                    @changed="clearMessage"
                />
                <details v-if="!presetsOnly && revisions.length">
                    <summary>策略变更记录</summary>
                    <p>各配置页共用修订号。载入和保存均只影响本页配置。</p>
                    <p v-for="entry in revisions" :key="entry.revision">
                        修订 {{ entry.revision }} ·
                        {{ entry.operator ?? "未记录操作人" }} ·
                        {{ entry.savedAt }} UTC
                        <button
                            type="button"
                            v-if="entry.revision < policy.revision"
                            @click="selectRevision(entry.revision)"
                        >
                            载入此修订
                        </button>
                    </p>
                </details>
                <footer>
                    <button
                        class="primary"
                        type="submit"
                        :disabled="!!serviceFields?.githubProblem"
                    >
                        {{ presetsOnly ? "保存预设" : "保存策略" }}
                    </button>
                    <div v-if="policy.revision > 1" class="revision-picker">
                        <label>
                            {{ presetsOnly ? "预设修订" : "历史修订" }}
                            <input
                                type="number"
                                v-model.number="prior"
                                min="1"
                                :max="policy.revision - 1"
                            />
                        </label>
                        <button
                            class="secondary"
                            type="button"
                            :disabled="!prior || prior >= policy.revision"
                            @click="restore"
                        >
                            载入修订
                        </button>
                    </div>
                </footer>
            </fieldset>
        </form>
        <p role="status" v-if="message">{{ message }}</p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
    </section>
</template>

<style scoped>
.policy {
    min-width: 0;
    overflow-wrap: anywhere;
}
fieldset {
    padding: 0;
    border: 0;
    min-width: 0;
    margin: 0;
}
header,
footer {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
}
header {
    margin-bottom: 0;
}
header h2 {
    margin: 0 auto 0 0;
}
details {
    border-bottom: 1px solid #dce9e9;
    padding: 16px 0;
}
summary {
    cursor: pointer;
    font-weight: 650;
    color: #155e5a;
}
.fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 12rem), 1fr));
    align-items: end;
    gap: 14px;
    margin: 16px 0;
    font-size: 14px;
}
.fields > label:only-child {
    max-width: 26rem;
}
.fields.publishing {
    align-items: start;
}
.execution-limits {
    grid-template-columns: repeat(
        auto-fit,
        minmax(min(100%, max(30%, 195px)), 1fr)
    );
    font-size: 14px;
}
.row {
    background: #f4f9f9;
    border-radius: 8px;
    padding: 14px;
}
.fields label {
    min-width: 0;
    display: grid;
    gap: 6px;
}
.tool-list {
    grid-column: 1/-1;
}
.tool-list :deep(input) {
    font-family: monospace;
}
.fields label:has(input[type="checkbox"]) {
    display: flex;
    align-items: center;
}
.fields input:not([type="checkbox"]),
.fields select {
    width: 100%;
    min-width: 0;
}
footer {
    padding-top: 18px;
    gap: 14px 24px;
}
.revision-picker {
    display: flex;
    align-items: center;
    gap: 10px;
    max-width: 100%;
    flex-wrap: wrap;
    font-size: 14px;
}
.revision-picker label {
    display: grid;
    grid-template-columns: auto minmax(4.5rem, 6rem);
    align-items: center;
    gap: 8px;
    color: #435e67;
}
@media (max-width: 520px) {
    .revision-picker {
        width: 100%;
        border-top: 1px solid var(--admin-border);
        padding-top: 14px;
    }
    .revision-picker label {
        flex: 1 1 8.5rem;
    }
}
p {
    font-size: 14px;
    line-height: 1.6;
}
</style>
