<script setup lang="ts">
import { computed, ref, onMounted } from "vue";
import type {
    NetworkKind,
    NetworkCheck,
    ServiceInfo,
    ServicePolicy,
} from "../api/automation";
import { request } from "../api/request";
import { readNetworkCatalog, type NetworkCatalog } from "../api/networkCatalog";
import NetworkCatalogDialog from "./NetworkCatalogDialog.vue";
import {
    GITHUB_API_ORIGIN,
    listGitCredentials,
    type GitCredential,
} from "../api/gitCredentials";
const props = defineProps<{
    section: "discovery" | "network" | "budgets" | "monitoring";
}>();
const model = defineModel<ServicePolicy>({ required: true });
const emit = defineEmits<{ changed: [] }>();
const info = ref<ServiceInfo>();
const catalog = ref<NetworkCatalog>();
const editor = ref<InstanceType<typeof NetworkCatalogDialog>>();
const catalogMessage = ref("");
const failure = ref("");
const githubCredentials = ref<GitCredential[]>([]);
const status = ref("");
const busy = ref(false);
const notificationTimers = [
    ["smtpConnect", "邮件连接", 30],
    ["smtpIo", "邮件读写", 30],
    ["webhookSeconds", "通知请求", 60],
    ["firstDelay", "首次退避", 3600],
    ["laterDelay", "后续退避", 86400],
] as const;
const networkTimers = [
    ["httpSeconds", "流水线 HTTP", 120],
    ["mcpSeconds", "MCP 请求", 60],
    ["catalogSeconds", "外部套件目录", 120],
    ["packageSeconds", "套件下载", 900],
] as const;
const routes = [
    ["git", "gitProxy", "Git 源码"],
    ["github", "githubProxy", "GitHub API 与发行附件"],
    ["toolchain", "toolchainProxy", "工具版本目录"],
    ["docker", "imageMirror", "Docker 镜像拉取"],
    ["dependency", "dependencyProxy", "编译依赖下载"],
    ["external", "externalProxy", "外部套件源（含群晖官方）"],
] as const;
const testing = ref<NetworkKind>();
function routeName(kind: NetworkKind, id: string) {
    const data = catalog.value;
    if (!data) return id;
    const host =
        kind === "docker"
            ? data.mirrors.find((m) => m.id === id)?.host
            : data.managed &&
              data.proxies
                  .find((p) => p.id === id)
                  ?.url?.replace(/^http:\/\//, "");
    return host ? id + " · " + host : id;
}
function catalogSaved(value: NetworkCatalog) {
    catalogMessage.value =
        "已保存仓库与代理，修订 " +
        value.revision +
        "。请核对各出口选择，再保存策略。";
    void refresh(value);
}
function routeOptions(kind: NetworkKind) {
    return (
        (kind === "docker" ? info.value?.imageMirrors : info.value?.proxies) ??
        []
    );
}
function unavailable(kind: NetworkKind, selection: string | null) {
    return (
        !!info.value &&
        !!selection &&
        !(kind !== "docker" && selection === "@direct") &&
        !routeOptions(kind).includes(selection)
    );
}
const githubFallbacks = computed(() => model.value.githubFallbackProxies ?? []);
const githubFallbackLimit = 5;
function proxyAddress(id: string) {
    return catalog.value?.proxies.find((p) => p.id === id)?.url || id;
}
function duplicateGithubProxy(id: string, index: number) {
    const address = proxyAddress(id);
    const primary = model.value.githubProxy;
    return (
        (primary && proxyAddress(primary) === address) ||
        githubFallbacks.value.some(
            (value, i) => i !== index && proxyAddress(value) === address,
        )
    );
}
const githubProblem = computed(() => {
    if (props.section !== "network") return "";
    const seconds = model.value.githubTimeoutSeconds;
    if (!Number.isInteger(seconds) || seconds < 5 || seconds > 180)
        return "GitHub API 读取超时须为 5 至 180 秒的整数。";
    if (githubFallbacks.value.length > githubFallbackLimit)
        return "GitHub API 最多可设置 5 个备用代理。";
    if (unavailable("github", model.value.githubProxy))
        return "GitHub 主出口不可用，请重新选择。";
    for (const [i, id] of githubFallbacks.value.entries()) {
        const label = "备用代理 " + (i + 1);
        if (!id) return "请选择 GitHub " + label + " 或移除此行。";
        if (busy.value) return "正在核对 GitHub 备用代理…";
        if (!routeOptions("github").includes(id))
            return label + " 不可用，请核对代理目录后重新选择或移除。";
        if (duplicateGithubProxy(id, i))
            return label + " 与其他 GitHub 出口重复，请选择不同地址。";
    }
    return "";
});
defineExpose({ githubProblem });
const canAddGithubFallback = computed(
    () =>
        githubFallbacks.value.length < githubFallbackLimit &&
        !githubFallbacks.value.includes("") &&
        routeOptions("github").some((id) => !duplicateGithubProxy(id, -1)),
);
function addGithubFallback() {
    if (!canAddGithubFallback.value) return;
    model.value.githubFallbackProxies = [...githubFallbacks.value, ""];
    emit("changed");
}
function moveGithubFallback(index: number, by: number) {
    const rows = githubFallbacks.value;
    const next = index + by;
    if (next < 0 || next >= rows.length) return;
    rows.splice(next, 0, ...rows.splice(index, 1));
    emit("changed");
}
function removeGithubFallback(index: number) {
    githubFallbacks.value.splice(index, 1);
    emit("changed");
}
function outcome(kind: NetworkKind, selection: string | null) {
    if (unavailable(kind, selection)) return "部署授权已撤销，请重新选择";
    if (testing.value === kind) return "正在检测…";
    const check = info.value?.networkChecks?.find(
        (c) => c.kind === kind && (c.selection ?? null) === (selection ?? null),
    );
    if (!check) return "尚未检测当前出口";
    const parts = [check.result, check.target];
    if (check.status) parts.push("HTTP " + check.status);
    if (check.attempts)
        parts.push(check.attempts + " 次尝试", check.elapsedMillis + " ms");
    return [...parts, time(check.at)].filter(Boolean).join(" · ");
}
async function testRoute(kind: NetworkKind, selection: string | null) {
    testing.value = kind;
    failure.value = "";
    try {
        const result = await request<NetworkCheck>(
            "/api/admin/platform/settings/network/probe",
            {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ kind, selection }),
            },
        );
        if (result && info.value)
            info.value.networkChecks = [
                ...(info.value.networkChecks ?? []).filter(
                    (c) => c.kind !== kind,
                ),
                result,
            ];
    } catch (e) {
        failure.value = e instanceof Error ? e.message : "连接测试失败";
    } finally {
        testing.value = undefined;
    }
}
async function refresh(updated?: NetworkCatalog) {
    busy.value = true;
    failure.value = "";
    if (updated) {
        info.value = undefined;
        catalog.value = updated;
    }
    try {
        info.value =
            (await request<ServiceInfo>(
                "/api/admin/platform/settings/services",
            )) ?? undefined;
        if (props.section === "network") {
            catalog.value =
                updated ?? (await readNetworkCatalog()) ?? undefined;
        }
        if (props.section === "discovery")
            githubCredentials.value = (await listGitCredentials()).filter(
                (c) => c.origin === GITHUB_API_ORIGIN && c.enabled,
            );
    } catch (e) {
        failure.value = e instanceof Error ? e.message : "无法加载服务配置";
    } finally {
        busy.value = false;
    }
}
async function probe(id: string) {
    busy.value = true;
    status.value = "";
    failure.value = "";
    try {
        const code = await request<number>(
            "/api/admin/platform/settings/http/" +
                encodeURIComponent(id) +
                "/probe",
            { method: "POST" },
        );
        status.value = id + " · HEAD 返回 HTTP " + code;
    } catch (e) {
        failure.value = e instanceof Error ? e.message : "连接测试失败";
    } finally {
        busy.value = false;
    }
}
function togglePrices() {
    model.value.rates =
        model.value.rates === null
            ? (info.value?.rates.map((r) => ({ ...r })) ?? [])
            : null;
}
function toggleBudgets() {
    model.value.budgets =
        model.value.budgets === null
            ? (info.value?.budgets.map((r) => ({ ...r })) ?? [])
            : null;
}
function addRate() {
    model.value.rates?.push({
        provider: "",
        model: "",
        currency: "CNY",
        inputPerMillion: 0,
        outputPerMillion: 0,
    });
}
function addBudget() {
    model.value.budgets?.push({ projectId: "", currency: "CNY", amount: 1 });
}
function time(value: string | null) {
    return value
        ? new Date(value).toLocaleString("zh-CN", { timeZone: "Asia/Shanghai" })
        : "—";
}
if (props.section !== "monitoring") onMounted(refresh);
</script>
<template>
    <p v-if="failure" role="alert" class="error">
        {{ failure }} <button type="button" @click="refresh()">重新读取</button>
    </p>
    <p v-if="busy">正在读取连接状态…</p>
    <details v-if="section === 'discovery'" open>
        <summary>定时检查与发现</summary>
        <label class="credential"
            >GitHub API 凭证
            <select v-model="model.githubCredentialId" :disabled="busy">
                <option :value="null">匿名查询</option>
                <option
                    v-if="
                        model.githubCredentialId &&
                        !githubCredentials.some(
                            (c) => c.id === model.githubCredentialId,
                        )
                    "
                    :value="model.githubCredentialId"
                    disabled
                >
                    当前凭证不可用，请检查凭证状态
                </option>
                <option
                    v-for="c in githubCredentials"
                    :key="c.id"
                    :value="c.id"
                >
                    {{ c.name }}
                </option>
            </select>
        </label>
        <p class="muted">
            用于平台的 GitHub API 查询。可在「Git 凭证」添加主机为
            https://api.github.com
            的公开仓库只读令牌，刷新计划后选择并保存策略。令牌不会下发给
            Worker。
        </p>
        <p class="muted">
            空白沿用部署值，填写 - 停用。使用包含秒的六段
            Cron。保存后自动更新，项目自身的触发计划单独生效。
        </p>
        <div class="grid">
            <label
                >上游检查<input
                    v-model="model.upstreamCron"
                    placeholder="0 */30 * * * *" /></label
            ><label
                >第三方源发现<input
                    v-model="model.catalogCron"
                    placeholder="0 0 * * * *" /></label
            ><label
                >触发时区<input
                    v-model="model.zone"
                    placeholder="Asia/Shanghai"
            /></label>
        </div>
        <p v-for="item in info?.schedules" :key="item.name">
            {{ item.name }} · {{ item.inherited ? "部署" : "平台" }} ·
            {{ item.cron === "-" ? "停用" : item.cron }} · {{ item.zone
            }}<br />本次启动后最近触发 {{ time(item.last) }} · 下次
            {{ time(item.next) }}（上海时间）
        </p>
        <button type="button" :disabled="busy" @click="refresh()">
            刷新计划
        </button>
    </details>
    <details v-if="section === 'monitoring' || section === 'network'" open>
        <summary>
            {{ section === "monitoring" ? "通知与重试" : "连接时限与代理" }}
        </summary>
        <div class="grid">
            <label v-if="section === 'monitoring'"
                >通知总尝试次数<input
                    type="number"
                    required
                    min="1"
                    max="5"
                    v-model.number="model.maxDeliveries"
            /></label>
            <label
                v-for="[key, name, max] in section === 'network'
                    ? networkTimers
                    : notificationTimers"
                :key="key"
                >{{ name }}（秒）<input
                    type="number"
                    required
                    min="1"
                    :max="max"
                    v-model.number="model[key]"
            /></label>
        </div>
        <template v-if="section === 'network'">
            <div class="row">
                <h3>网络出口</h3>
                <button
                    type="button"
                    class="primary"
                    :disabled="busy || !!testing"
                    @click="editor?.open()"
                >
                    管理仓库与代理
                </button>
            </div>
            <Teleport to=".admin-shell" defer>
                <NetworkCatalogDialog ref="editor" @saved="catalogSaved" />
            </Teleport>
            <p v-if="catalogMessage" role="status">{{ catalogMessage }}</p>
            <p class="muted">
                <strong>HTTP 代理</strong
                >　在「管理仓库与代理」添加代理地址，再为
                Git、GitHub、工具版本目录、编译依赖和外部套件源分别选择代理。保存策略后对新请求和新任务生效。
                群晖官方依赖检查共用外部套件目录时限，最长 15 秒。
            </p>
            <p class="muted">
                <strong>工具版本目录</strong
                >　这里选择平台的查询出口，可直连或使用已授权代理。要指定提供版本和摘要的站点，请到「构建资源
                → 工具目录 → 配置版本目录」。平台新增的站点仅支持直连。
                <br />
                <strong>Docker 镜像拉取</strong>　这里选择 Worker 下载 Docker
                Hub 官方镜像的来源。可沿用 Docker
                引擎，或选已授权的镜像站。如需为 Docker 引擎设置 HTTP
                代理，请在宿主机配置。保存后到「构建资源 → 镜像缓存 →
                手动预热镜像」验证实际下载。
            </p>
            <template v-for="[kind, key, name] in routes" :key="kind">
                <div class="network-row">
                    <label
                        >{{ name }}
                        <select
                            v-model="model[key]"
                            :disabled="busy || !!testing"
                        >
                            <option :value="null">
                                {{
                                    kind === "docker"
                                        ? "沿用 Docker 引擎"
                                        : "沿用部署出口"
                                }}
                            </option>
                            <option v-if="kind !== 'docker'" value="@direct">
                                直连
                            </option>
                            <option
                                v-if="unavailable(kind, model[key])"
                                disabled
                                :value="model[key]"
                            >
                                当前出口不可用
                            </option>
                            <option
                                v-for="id in routeOptions(kind)"
                                :key="id"
                                :value="id"
                            >
                                {{ routeName(kind, id) }}
                            </option>
                        </select>
                    </label>
                    <button
                        type="button"
                        :aria-label="'测试连接 · ' + name"
                        :disabled="
                            busy ||
                            !!testing ||
                            !info ||
                            unavailable(kind, model[key])
                        "
                        @click="testRoute(kind, model[key])"
                    >
                        测试连接
                    </button>
                    <small class="muted" role="status">{{
                        outcome(kind, model[key])
                    }}</small>
                </div>
                <section
                    v-if="kind === 'github'"
                    class="github-query"
                    aria-label="GitHub API 上游查询"
                >
                    <div class="row">
                        <label
                            >GitHub API 读取超时（秒）
                            <input
                                type="number"
                                required
                                min="5"
                                max="180"
                                step="1"
                                v-model.number="model.githubTimeoutSeconds"
                            />
                        </label>
                        <small class="muted"
                            >单次 API 请求可设 5 至 180 秒，默认 45 秒。</small
                        >
                    </div>
                    <div class="row">
                        <strong
                            >GitHub API 备用代理 ·
                            {{ githubFallbacks.length }}/{{
                                githubFallbackLimit
                            }}</strong
                        >
                        <button
                            type="button"
                            :disabled="
                                busy || !!testing || !canAddGithubFallback
                            "
                            @click="addGithubFallback"
                        >
                            添加备用代理
                        </button>
                    </div>
                    <p v-if="!busy && !githubFallbacks.length" class="muted">
                        当前只使用上方主出口。{{
                            canAddGithubFallback
                                ? "可添加已登记的 HTTP 代理作为备用。"
                                : "请在「管理仓库与代理」登记与主出口不同的 HTTP 代理。"
                        }}
                    </p>
                    <div
                        v-for="(id, i) in githubFallbacks"
                        :key="i"
                        class="fallback-row"
                    >
                        <label
                            >备用代理 {{ i + 1 }}
                            <select
                                v-model="githubFallbacks[i]"
                                required
                                :disabled="busy || !!testing"
                            >
                                <option value="" disabled>
                                    请选择已登记的代理
                                </option>
                                <option
                                    v-if="
                                        id &&
                                        !routeOptions('github').includes(id)
                                    "
                                    :value="id"
                                    disabled
                                >
                                    {{ id }} · 不可用
                                </option>
                                <option
                                    v-for="candidate in routeOptions('github')"
                                    :key="candidate"
                                    :value="candidate"
                                    :disabled="
                                        !!duplicateGithubProxy(candidate, i)
                                    "
                                >
                                    {{ routeName("github", candidate) }}
                                </option>
                            </select>
                        </label>
                        <div class="row">
                            <button
                                type="button"
                                :aria-label="'上移备用代理 ' + (i + 1)"
                                :disabled="busy || !i"
                                @click="moveGithubFallback(i, -1)"
                            >
                                上移
                            </button>
                            <button
                                type="button"
                                :aria-label="'下移备用代理 ' + (i + 1)"
                                :disabled="
                                    busy || i === githubFallbacks.length - 1
                                "
                                @click="moveGithubFallback(i, 1)"
                            >
                                下移
                            </button>
                            <button
                                type="button"
                                :aria-label="'移除备用代理 ' + (i + 1)"
                                :disabled="busy"
                                @click="removeGithubFallback(i)"
                            >
                                移除
                            </button>
                        </div>
                    </div>
                    <p v-if="githubProblem && !busy" role="alert" class="error">
                        {{ githubProblem }}
                    </p>
                    <small class="muted">
                        查询上游版本时先用主出口，遇到超时、网络中断或服务暂时不可用时按顺序尝试备用代理。不会额外尝试直连。认证、证书或响应内容错误时停止，遇到限流按上游要求等待。
                        定时检查仍遇到临时故障时，按「Worker
                        与队列」中的补试设置自动补查。备用代理和读取超时仅用于
                        GitHub API 查询，不改变 Git 拉取和 Worker 下载。
                    </small>
                </section>
            </template>
            <p class="muted">
                按当前选择测试平台到代表站点的 HTTPS
                连接。瞬时失败重试一次，保留本次启动以来最近结果。实际拉取还取决于
                Worker 和 Docker 引擎网络。
            </p>
            <hr />
            <h3>流水线 HTTP 连接</h3>
            <p class="muted">
                页面登记的公共镜像需直连。停用 HTTP
                连接后，引用它的节点将停止发送请求。
            </p>
            <div v-for="item in info?.connections" :key="item.id" class="row">
                <label
                    ><input
                        type="checkbox"
                        v-model="model.disabledHttp"
                        :value="item.id"
                    />停用 {{ item.id }} ·
                    {{ item.allowPath ? "允许相对路径" : "固定地址" }}</label
                ><button
                    type="button"
                    :disabled="busy || model.disabledHttp.includes(item.id)"
                    @click="probe(item.id)"
                >
                    测试已保存连接
                </button>
            </div>
            <p v-if="!info?.connections.length" class="muted">
                暂无部署授权的流水线 HTTP 连接
            </p>
            <p role="status">{{ status }}</p></template
        >
    </details>
    <details v-if="section === 'budgets'" open>
        <summary>AI 计费与每日预算</summary>
        <p class="muted">
            按每百万令牌计价，项目按 UTC
            自然日累计。切换到平台配置会复制部署值。清空列表并保存将停用相应规则。
        </p>
        <button type="button" :disabled="!info" @click="togglePrices">
            {{ model.rates === null ? "自定义费率" : "恢复部署费率" }}
        </button>
        <div
            v-for="(price, i) in model.rates ?? info?.rates"
            :key="i"
            class="grid"
        >
            <label
                >服务标识<input
                    v-model.trim="price.provider"
                    :disabled="!model.rates"
                    required
            /></label>
            <label
                >模型<input
                    v-model.trim="price.model"
                    :disabled="!model.rates"
                    required
            /></label>
            <label
                >币种<input
                    v-model.trim="price.currency"
                    :disabled="!model.rates"
                    required
                    pattern="[A-Z]{3}"
            /></label>
            <label
                >输入单价<input
                    v-model.number="price.inputPerMillion"
                    :disabled="!model.rates"
                    type="number"
                    required
                    min="0"
                    step="any"
            /></label>
            <label
                >输出单价<input
                    v-model.number="price.outputPerMillion"
                    :disabled="!model.rates"
                    type="number"
                    required
                    min="0"
                    step="any"
            /></label>
            <button
                type="button"
                v-if="model.rates"
                @click="model.rates.splice(i, 1)"
            >
                移除费率
            </button>
        </div>
        <button type="button" v-if="model.rates" @click="addRate">
            新增费率
        </button>
        <hr />
        <button type="button" :disabled="!info" @click="toggleBudgets">
            {{ model.budgets === null ? "自定义预算" : "恢复部署预算" }}
        </button>
        <div
            v-for="(budget, i) in model.budgets ?? info?.budgets"
            :key="i"
            class="grid"
        >
            <label
                >项目 ID<input
                    v-model.trim="budget.projectId"
                    required
                    :disabled="!model.budgets"
            /></label>
            <label
                >币种<input
                    v-model.trim="budget.currency"
                    required
                    pattern="[A-Z]{3}"
                    :disabled="!model.budgets"
            /></label>
            <label
                >每日预算<input
                    type="number"
                    step="any"
                    min="0.000000000001"
                    v-model.number="budget.amount"
                    required
                    :disabled="!model.budgets"
            /></label>
            <button
                type="button"
                v-if="model.budgets"
                @click="model.budgets.splice(i, 1)"
            >
                移除预算
            </button>
        </div>
        <button type="button" v-if="model.budgets" @click="addBudget">
            新增预算
        </button>
    </details>
</template>
<style scoped>
.grid {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 190px), 1fr));
    gap: 12px;
    align-items: end;
    margin: 12px 0;
}
.credential {
    max-width: 26rem;
    margin-top: 16px;
}
.network-row {
    display: grid;
    grid-template-columns: minmax(12rem, 1fr) auto minmax(12rem, 1.4fr);
    gap: 12px;
    align-items: end;
    margin: 14px 0;
    overflow-wrap: anywhere;
}
.network-row small {
    line-height: 1.6;
}
.github-query {
    border-left: 3px solid #b9d7d3;
    padding: 0 0 0 14px;
    margin-bottom: 24px;
}
.github-query .row {
    align-items: end;
    margin-bottom: 10px;
}
.github-query small {
    display: block;
    line-height: 1.65;
}
.github-query label {
    display: grid;
    gap: 5px;
    min-width: 0;
}
.github-query input,
.github-query select {
    width: 100%;
    min-width: 0;
}
.fallback-row {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 10px;
    align-items: end;
    margin: 10px 0;
}
.fallback-row .row {
    margin: 0;
}
@media (max-width: 760px) {
    .fallback-row {
        grid-template-columns: minmax(0, 1fr);
    }
    .network-row {
        grid-template-columns: minmax(0, 1fr) auto;
    }
    .network-row small {
        grid-column: 1/-1;
    }
}
.credential,
.network-row label,
.grid label {
    display: grid;
    min-width: 0;
    gap: 5px;
}
.grid input,
.grid select {
    min-width: 0;
    width: 100%;
}
.row {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    align-items: center;
}
p {
    overflow-wrap: anywhere;
}
hr {
    border: 0;
    border-top: 1px solid #dbe6e8;
    margin: 18px 0;
}
</style>
