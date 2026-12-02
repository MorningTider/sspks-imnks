<script setup>
import { ref, onMounted } from "vue";
import { request } from "../api/request";
import { getAdminSetup, logoutAccount } from "../api/adminAccount";
import { listArtifactBuilds } from "../api/buildTasks";
import { getExternalImportSources } from "../api/externalSources";
import AccountAuditPanel from "../components/AccountAuditPanel.vue";
import AccountRegistrationForm from "../components/AccountRegistrationForm.vue";
import AdminPasswordForm from "../components/AdminPasswordForm.vue";
import AiProviderSettings from "../components/AiProviderSettings.vue";
import BuildTaskPanel from "../components/BuildTaskPanel.vue";
import PlatformSettingsPanel from "../components/PlatformSettingsPanel.vue";
import ExternalCatalogPanel from "../components/ExternalCatalogPanel.vue";
import UpstreamPreview from "../components/UpstreamPreview.vue";

const user = ref(null),
    username = ref(""),
    password = ref(""),
    items = ref([]),
    error = ref(""),
    busy = ref(false),
    selected = ref([]);
const fileInput = ref(null);
const uploadResults = ref([]);
const history = ref(null);
const categoryInput = ref("");
const loginNotice = ref("");
const registrationAvailable = ref(false);
const showRegistration = ref(false);
const section = ref("packages");
const sectionTitles = {
    packages: "套件管理",
    builds: "构建任务",
    ai: "AI 配置",
    account: "账号设置",
    audit: "账号审计",
    settings: "系统设置",
    sources: "第三方套件源",
};

function showBuildTasks() {
    section.value = "builds";
}

function showPackages() {
    section.value = "packages";
    run(refresh);
}

function showAiSettings() {
    section.value = "ai";
}

function showExternalSources() {
    section.value = "sources";
}

function showAccountSettings() {
    section.value = "account";
}

function showAccountAudit() {
    section.value = "audit";
}

function showPlatformSettings() {
    section.value = "settings";
}

function openRegistration() {
    showRegistration.value = true;
}

function openLogin() {
    showRegistration.value = false;
}

function onRegistered(registeredUsername) {
    registrationAvailable.value = false;
    showRegistration.value = false;
    username.value = registeredUsername;
    loginNotice.value = "账号已注册，请登录。";
}

function resetSessionView(notice) {
    user.value = null;
    password.value = "";
    section.value = "packages";
    items.value = [];
    selected.value = [];
    uploadResults.value = [];
    closeHistory();
    error.value = "";
    loginNotice.value = notice;
}

function onPasswordChanged() {
    resetSessionView("密码已修改，请使用新密码登录。");
}

function logout() {
    return run(async () => {
        await logoutAccount();
        resetSessionView("已退出登录。");
    });
}

function showHistory(item) {
    run(async () => {
        history.value = null;
        const [events, sources, downloads, compatibility, builds] =
            await Promise.all([
                request(
                    "/api/admin/packages/" +
                        encodeURIComponent(item.id) +
                        "/publication-history",
                ),
                getExternalImportSources(item.id),
                request(
                    "/api/admin/packages/" +
                        encodeURIComponent(item.id) +
                        "/download-statistics",
                ),
                request(
                    "/api/admin/packages/" +
                        encodeURIComponent(item.id) +
                        "/compatibility",
                ).catch(() => null),
                listArtifactBuilds(item.id),
            ]);
        categoryInput.value = item.category ?? "";
        history.value = {
            id: item.id,
            packageId: item.package_id,
            state: item.state,
            name: item.display_name || item.package_id,
            version: item.version,
            events: events ?? [],
            sources: sources ?? [],
            downloadCount: downloads.count,
            compatibility,
            builds: builds ?? [],
        };
    });
}

function saveCategory() {
    const record = history.value;
    const category = categoryInput.value.trim();
    return run(async () => {
        await request(
            "/api/admin/packages/" +
                encodeURIComponent(record.id) +
                "/category",
            {
                method: "PUT",
                body: new URLSearchParams({ category }),
            },
        );
        items.value = items.value.map((item) =>
            item.package_id === record.packageId ? { ...item, category } : item,
        );
        categoryInput.value = category;
    });
}

function closeHistory() {
    history.value = null;
}

async function refresh() {
    items.value = await request("/api/admin/packages");
}
async function run(fn) {
    busy.value = true;
    error.value = "";
    try {
        await fn();
    } catch (e) {
        error.value = e.message;
    } finally {
        busy.value = false;
    }
}
function login() {
    loginNotice.value = "";
    run(async () => {
        await request("/api/login", {
            method: "POST",
            body: new URLSearchParams({
                username: username.value,
                password: password.value,
            }),
        });
        password.value = "";
        user.value = await request("/api/account/me");
        if (user.value.administrator) await refresh();
    });
}
function choose(event) {
    selected.value = Array.from(event.target.files);
    uploadResults.value = [];
}

function upload() {
    return run(async () => {
        const batch = selected.value;
        if (!batch.length) return;

        uploadResults.value = [];
        const retry = [];
        for (const file of batch) {
            try {
                const form = new FormData();
                form.append("file", file);
                const artifact = await request("/api/admin/packages", {
                    method: "POST",
                    body: form,
                });
                uploadResults.value.push({
                    name: file.name,
                    outcome: stateLabel(artifact.state),
                    success: true,
                });
            } catch (failure) {
                retry.push(file);
                uploadResults.value.push({
                    name: file.name,
                    outcome:
                        failure instanceof Error ? failure.message : "上传失败",
                    success: false,
                });
            }
        }
        selected.value = retry;
        if (fileInput.value) fileInput.value.value = "";
        await refresh();
    });
}
function restoreDraft(item) {
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(item.id) + "/restore",
            { method: "POST" },
        );
        await refresh();
    });
}

function purgeArchived(item) {
    if (
        !window.confirm(
            `永久清理 ${item.display_name} ${item.version} 的安装包文件？仅超过恢复期的归档可以清理。`,
        )
    )
        return;
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(item.id) + "/purge",
            { method: "POST" },
        );
        await refresh();
    });
}

function changePublication(id, action) {
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(id) + "/" + action,
            {
                method: "POST",
            },
        );
        closeHistory();
        await refresh();
    });
}

function publish(item) {
    return changePublication(item.id, "publish");
}

function withdraw(item) {
    return changePublication(item.id, "withdraw");
}

function unlist(item) {
    return changePublication(item.id, "unlist");
}

function approveHistory() {
    return changePublication(history.value.id, "approve");
}
onMounted(() =>
    run(async () => {
        try {
            user.value = await request("/api/account/me");
            if (user.value.administrator) await refresh();
        } catch {
            user.value = null;
            registrationAvailable.value =
                (await getAdminSetup())?.registrationAvailable ?? false;
        }
    }),
);
function stateLabel(state) {
    return (
        {
            DRAFT: "草稿",
            APPROVED: "已审核",
            PUBLISHED: "已发布",
            UNLISTED: "已下架",
            WITHDRAWN: "已撤回",
            ARCHIVED: "已归档",
            PURGING: "待清理重试",
            PURGED: "文件已清理",
        }[state] || state
    );
}
</script>

<template>
    <div class="shell">
        <aside>
            <div class="brand">SPK<span>工作台</span></div>
            <p>构建 · 管理 · 分发</p>
            <button
                v-if="user"
                type="button"
                class="secondary"
                :disabled="busy"
                @click="logout"
            >
                退出登录
            </button>
            <nav v-if="user?.administrator" aria-label="管理功能">
                <button
                    type="button"
                    class="secondary"
                    :aria-current="section === 'packages' ? 'page' : undefined"
                    @click="showPackages"
                >
                    套件管理
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-current="section === 'builds' ? 'page' : undefined"
                    @click="showBuildTasks"
                >
                    构建任务
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-current="section === 'sources' ? 'page' : undefined"
                    @click="showExternalSources"
                >
                    第三方套件源
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-current="section === 'ai' ? 'page' : undefined"
                    @click="showAiSettings"
                >
                    AI 配置
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-current="section === 'account' ? 'page' : undefined"
                    @click="showAccountSettings"
                >
                    账号设置
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-current="section === 'audit' ? 'page' : undefined"
                    @click="showAccountAudit"
                >
                    账号审计
                </button>
                <button
                    type="button"
                    class="secondary"
                    :aria-current="section === 'settings' ? 'page' : undefined"
                    @click="showPlatformSettings"
                >
                    系统设置
                </button>
            </nav>
            <small>目标机型 DS920+<br />DSM 版本待配置</small>
        </aside>
        <main>
            <header>
                <div>
                    <label>PACKAGE REGISTRY</label>
                    <h1>{{ sectionTitles[section] }}</h1>
                    <p v-if="section === 'packages'">
                        将验证过的应用发布到你的私人套件源。
                    </p>
                </div>
                <a href="#">返回套件目录</a>
            </header>
            <p v-if="error" class="error">{{ error }}</p>
            <button
                v-if="!user && !registrationAvailable && !showRegistration"
                type="button"
                class="secondary"
                @click="openRegistration"
            >
                注册账号
            </button>
            <button
                v-if="!user && showRegistration && !registrationAvailable"
                type="button"
                class="secondary"
                @click="openLogin"
            >
                返回登录
            </button>
            <AccountRegistrationForm
                v-if="!user && (registrationAvailable || showRegistration)"
                :first-registration="registrationAvailable"
                @registered="onRegistered"
            />
            <form v-else-if="!user" @submit.prevent="login" class="card login">
                <h2>账号登录</h2>
                <p v-if="loginNotice" role="status">{{ loginNotice }}</p>
                <label
                    >账号<input
                        v-model="username"
                        autocomplete="username" /></label
                ><label
                    >密码<input
                        type="password"
                        v-model="password"
                        autocomplete="current-password" /></label
                ><button :disabled="busy">登录工作台</button>
            </form>
            <section v-else-if="!user.administrator" class="card">
                <h2>已登录</h2>
                <p>{{ user.username }} · 普通用户</p>
                <a href="#">浏览套件</a>
            </section>
            <AdminPasswordForm
                v-else-if="section === 'account'"
                @changed="onPasswordChanged"
            />
            <AccountAuditPanel v-else-if="section === 'audit'" />
            <PlatformSettingsPanel v-else-if="section === 'settings'" />
            <ExternalCatalogPanel v-else-if="section === 'sources'" />
            <AiProviderSettings v-else-if="section === 'ai'" />
            <BuildTaskPanel v-else-if="section === 'builds'" />
            <template v-else
                ><section class="card uploader">
                    <div>
                        <h2>上传安装包</h2>
                        <p>读取版本和架构，校验通过后保存为草稿。</p>
                    </div>
                    <input
                        ref="fileInput"
                        type="file"
                        accept=".spk"
                        multiple
                        aria-label="选择一个或多个 SPK 文件"
                        :disabled="busy"
                        @change="choose"
                    />
                    <button
                        type="button"
                        @click="upload"
                        :disabled="busy || !selected.length"
                    >
                        {{
                            busy
                                ? "处理中…"
                                : `上传并检查（${selected.length}）`
                        }}
                    </button>
                </section>
                <section
                    v-if="uploadResults.length"
                    class="card"
                    aria-labelledby="upload-results"
                >
                    <h2 id="upload-results">本批上传结果</h2>
                    <ul aria-live="polite">
                        <li
                            v-for="(result, index) in uploadResults"
                            :key="index"
                        >
                            {{ result.name }} ·
                            {{ result.success ? "通过" : "失败" }} ·
                            {{ result.outcome }}
                        </li>
                    </ul>
                    <p v-if="!busy && selected.length">
                        可重新提交失败的文件，或选择其他 SPK。
                    </p>
                </section>
                <section class="card">
                    <div class="section-head">
                        <h2>安装包</h2>
                        <span>{{ items.length }} 个版本</span>
                    </div>
                    <p v-if="!items.length" class="empty">
                        还没有安装包，上传第一个 SPK 开始管理。
                    </p>
                    <table v-else>
                        <thead>
                            <tr>
                                <th>套件 / 版本</th>
                                <th>架构</th>
                                <th>状态</th>
                                <th>操作</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="item in items" :key="item.id">
                                <td>
                                    <strong>{{
                                        item.display_name
                                    }}</strong><small
                                        >{{ item.package_id }} ·
                                        {{ item.version
                                        }}<template v-if="item.category">
                                            · {{ item.category }}</template
                                        ></small
                                    >
                                </td>
                                <td>{{ item.arch }}</td>
                                <td>{{ stateLabel(item.state) }}</td>
                                <td>
                                    <button
                                        v-if="item.state === 'ARCHIVED'"
                                        type="button"
                                        class="secondary"
                                        :disabled="busy"
                                        @click="restoreDraft(item)"
                                    >
                                        恢复草稿
                                    </button>
                                    <button
                                        v-else-if="
                                            item.state === 'APPROVED' ||
                                            item.state === 'UNLISTED'
                                        "
                                        @click="publish(item)"
                                        :disabled="busy"
                                    >
                                        发布</button
                                    ><button
                                        v-else-if="item.state === 'PUBLISHED'"
                                        @click="withdraw(item)"
                                        :disabled="busy"
                                        class="secondary"
                                    >
                                        撤回</button
                                    ><a
                                        v-if="item.state === 'PUBLISHED'"
                                        :href="'/downloads/' + item.id + '.spk'"
                                        >下载</a
                                    >
                                    <button
                                        v-if="item.state === 'PUBLISHED'"
                                        type="button"
                                        class="secondary"
                                        :disabled="busy"
                                        @click="unlist(item)"
                                    >
                                        下架
                                    </button>
                                    <button
                                        v-if="
                                            item.state === 'ARCHIVED' ||
                                            item.state === 'PURGING'
                                        "
                                        type="button"
                                        class="secondary"
                                        :disabled="busy"
                                        @click="purgeArchived(item)"
                                    >
                                        清理文件
                                    </button>
                                    <button
                                        type="button"
                                        class="secondary history-button"
                                        :disabled="busy"
                                        @click="showHistory(item)"
                                    >
                                        套件记录
                                    </button>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </section>
                <section
                    v-if="history"
                    class="card"
                    aria-labelledby="history-title"
                >
                    <div class="section-head">
                        <h2 id="history-title">
                            {{ history.name }} {{ history.version }} 的套件记录
                        </h2>
                        <button
                            type="button"
                            class="secondary"
                            @click="closeHistory"
                        >
                            关闭
                        </button>
                    </div>
                    <form @submit.prevent="saveCategory">
                        <label
                            >套件分类<input
                                v-model="categoryInput"
                                maxlength="40"
                                :disabled="busy"
                        /></label>
                        <button
                            type="submit"
                            class="secondary"
                            :disabled="busy"
                        >
                            保存分类
                        </button>
                    </form>
                    <template v-if="history.compatibility">
                        <h3>DSM 兼容声明</h3>
                        <dl>
                            <dt>最低 DSM 版本</dt>
                            <dd>
                                {{
                                    history.compatibility.minimumDsm || "未声明"
                                }}
                            </dd>
                            <dt>最高 DSM 版本</dt>
                            <dd>
                                {{
                                    history.compatibility.maximumDsm || "未声明"
                                }}
                            </dd>
                            <dt v-if="history.compatibility.models">
                                指定机型
                            </dt>
                            <dd v-if="history.compatibility.models">
                                {{ history.compatibility.models }}
                            </dd>
                            <dt v-if="history.compatibility.excludedModels">
                                排除机型
                            </dt>
                            <dd v-if="history.compatibility.excludedModels">
                                {{ history.compatibility.excludedModels }}
                            </dd>
                            <dt
                                v-if="
                                    history.compatibility.excludedArchitectures
                                "
                            >
                                排除架构
                            </dt>
                            <dd
                                v-if="
                                    history.compatibility.excludedArchitectures
                                "
                            >
                                {{
                                    history.compatibility.excludedArchitectures
                                }}
                            </dd>
                            <dt v-if="history.compatibility.maintainer">
                                维护者
                            </dt>
                            <dd v-if="history.compatibility.maintainer">
                                {{ history.compatibility.maintainer }}
                            </dd>
                            <dt v-if="history.compatibility.description">
                                套件说明
                            </dt>
                            <dd v-if="history.compatibility.description">
                                {{ history.compatibility.description }}
                            </dd>
                        </dl>
                    </template>
                    <p v-else>无法读取 DSM 兼容声明。</p>
                    <button
                        v-if="
                            history.state === 'DRAFT' ||
                            history.state === 'WITHDRAWN'
                        "
                        type="button"
                        :disabled="busy"
                        @click="approveHistory"
                    >
                        审核通过
                    </button>
                    <p>下载请求 {{ history.downloadCount }} 次</p>
                    <p v-if="!history.events.length">暂无状态变更记录。</p>
                    <table v-else>
                        <thead>
                            <tr>
                                <th>状态变更</th>
                                <th>操作人</th>
                                <th>时间（UTC）</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr
                                v-for="(event, index) in history.events"
                                :key="index"
                            >
                                <td>
                                    {{ stateLabel(event.previousState) }} →
                                    {{ stateLabel(event.newState) }}
                                </td>
                                <td>{{ event.actor }}</td>
                                <td>
                                    <time :datetime="event.occurredAt">{{
                                        event.occurredAt
                                    }}</time>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                    <template v-if="history.builds.length">
                        <h3>构建来源</h3>
                        <ul>
                            <li v-for="build in history.builds" :key="build.id">
                                <p class="source-value">
                                    {{ build.repository }} · {{ build.source }}
                                    {{ build.refName }}
                                </p>
                                <p class="source-value">
                                    提交 <code>{{ build.commitSha }}</code>
                                </p>
                                <p class="source-value">
                                    构建镜像 <code>{{ build.image }}</code>
                                </p>
                                <p class="source-value">
                                    构建任务 <code>{{ build.id }}</code>
                                </p>
                                <div v-if="build.pipelineRevisionId">
                                    流水线修订
                                    <code>{{ build.pipelineRevisionId }}</code>
                                </div>
                                <div v-if="build.packageVersion">
                                    锁定的 SPK 版本
                                    <code>{{ build.packageVersion }}</code>
                                </div>
                                <p
                                    v-if="build.recipeSha256"
                                    class="source-value"
                                >
                                    配方 SHA-256
                                    <code>{{ build.recipeSha256 }}</code>
                                </p>
                            </li>
                        </ul>
                    </template>
                    <template v-if="history.sources.length">
                        <h3>第三方来源</h3>
                        <ul>
                            <li
                                v-for="source in history.sources"
                                :key="source.sourceUrl"
                            >
                                <p class="source-value">
                                    {{ source.sourceUrl }}
                                </p>
                                <p>
                                    首次导入
                                    {{
                                        new Date(
                                            source.importedAt,
                                        ).toLocaleString("zh-CN")
                                    }}
                                </p>
                                <p class="source-value">
                                    MD5 <code>{{ source.md5 }}</code>
                                </p>
                                <p class="source-value">
                                    SHA-256 <code>{{ source.sha256 }}</code>
                                </p>
                            </li>
                        </ul>
                    </template>
                </section>
                <UpstreamPreview @imported="run(refresh)" />
            </template>
        </main>
    </div>
</template>

<style scoped>
.source-value {
    overflow-wrap: anywhere;
}
.history-button {
    margin-left: 10px;
}
</style>
