<script setup>
import { computed, nextTick, ref, onMounted } from "vue";
import { request } from "../api/request";
import { getAdminSetup, logoutAccount } from "../api/adminAccount";
import { listArtifactBuilds } from "../api/buildTasks";
import { getExternalImportSources } from "../api/externalSources";
import RuntimeChecksPanel from "../components/RuntimeChecksPanel.vue";
import AccountAuditPanel from "../components/AccountAuditPanel.vue";
import AccountRegistrationForm from "../components/AccountRegistrationForm.vue";
import AdminPasswordForm from "../components/AdminPasswordForm.vue";
import AiProviderSettings from "../components/AiProviderSettings.vue";
import GitCredentialSettings from "../components/GitCredentialSettings.vue";
import BuildTaskPanel from "../components/BuildTaskPanel.vue";
import PlatformEventsPanel from "../components/PlatformEventsPanel.vue";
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
const initialBuildTrace = ref(null);
const offeredVersion = ref(null);
const versionDetails = ref(null);
let versionTrigger = null;
const sourceLabels = {
    MANUAL: "手动上传",
    BUILD: "平台构建",
    UPSTREAM: "上游发行版",
    EXTERNAL: "第三方套件源",
};
const dateFormat = new Intl.DateTimeFormat("zh-CN", {
    dateStyle: "medium",
    timeStyle: "short",
});
const packageVersions = computed(() =>
    items.value.filter((item) => item.package_id === history.value?.packageId),
);

const categoryInput = ref("");
const loginNotice = ref("");
const registrationAvailable = ref(false);
const showRegistration = ref(false);
const section = ref("packages");
const reviewFilter = ref("");
const awaitingReview = computed(() =>
    items.value.filter(
        (item) => item.state === "DRAFT" || item.state === "WITHDRAWN",
    ),
);
const awaitingPublication = computed(() =>
    items.value.filter(
        (item) => item.state === "APPROVED" && !item.public_release_blocked,
    ),
);
const packageRows = computed(() => {
    if (section.value !== "reviews") return items.value;
    if (reviewFilter.value === "review") return awaitingReview.value;
    if (reviewFilter.value === "publish") return awaitingPublication.value;
    return [...awaitingReview.value, ...awaitingPublication.value];
});
const menuGroups = [
    {
        title: "套件发布",
        items: [
            { id: "packages", label: "安装包列表" },
            { id: "reviews", label: "发布审批" },
            { id: "upload", label: "上传安装包" },
            { id: "sources", label: "第三方套件源" },
        ],
    },
    {
        title: "构建与上游",
        items: [
            { id: "upstream", label: "上游项目" },
            { id: "schedules", label: "调度任务" },
            { id: "git-credentials", label: "Git 凭证" },
            { id: "builds", label: "提交构建" },
            { id: "build-history", label: "构建任务记录" },
        ],
    },
    {
        title: "系统管理",
        items: [
            { id: "ai", label: "AI 配置" },
            { id: "account", label: "账号设置" },
            { id: "events", label: "平台事件" },
            { id: "audit", label: "账号审计" },
            { id: "settings", label: "系统设置" },
        ],
    },
];
const activeGroup = computed(() =>
    menuGroups.find((group) =>
        group.items.some((item) => item.id === section.value),
    ),
);
const activeTitle = computed(
    () =>
        activeGroup.value?.items.find((item) => item.id === section.value)
            ?.label,
);

function showSection(id) {
    initialBuildTrace.value = null;
    section.value = id;
    error.value = "";
    if (id === "packages" || id === "reviews") run(refresh);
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
    reviewFilter.value = "";
    items.value = [];
    selected.value = [];
    uploadResults.value = [];
    initialBuildTrace.value = null;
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

async function openBuildArtifact(id) {
    initialBuildTrace.value = null;
    section.value = "packages";
    await run(refresh);
    if (error.value) return;
    const item = items.value.find((artifact) => artifact.id === id);
    if (item) {
        showHistory(item);
    } else {
        error.value = "找不到此构建关联的套件。";
    }
}

function showHistory(item, event) {
    if (event) versionTrigger = event.currentTarget;
    run(async () => {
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
        offeredVersion.value = null;
        categoryInput.value = item.category ?? "";
        history.value = {
            id: item.id,
            packageId: item.package_id,
            public_release_blocked: item.public_release_blocked,
            state: item.state,
            name: item.display_name || item.package_id,
            version: item.version,
            sha256: item.sha256,
            events: events ?? [],
            sources: sources ?? [],
            downloadCount: downloads.count,
            compatibility,
            builds: builds ?? [],
        };
        await nextTick();
        if (versionDetails.value && !versionDetails.value.open) {
            versionDetails.value.showModal();
        }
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

function closeHistory(restoreFocus = true) {
    versionDetails.value?.close();
    history.value = null;
    offeredVersion.value = null;
    const trigger = versionTrigger;
    versionTrigger = null;
    if (restoreFocus) nextTick(() => trigger?.focus());
}

function openBuildTrace(build) {
    closeHistory(false);
    initialBuildTrace.value = build;
    section.value = "build-history";
}

function checkOfferedVersion() {
    const record = history.value;
    return run(async () => {
        const version = await request(
            "/api/admin/repository/ds920-plus/" +
                encodeURIComponent(record.packageId) +
                "/offered-version",
        );
        if (history.value === record) offeredVersion.value = version;
    });
}

function rollbackHistory() {
    const record = history.value;
    const expectedVersion = offeredVersion.value?.version;
    if (
        !expectedVersion ||
        !window.confirm(
            `将 DS920+ 套件源从 ${expectedVersion} 回退到 ${record.version}？系统会下架更高的兼容版本，并暂停本套件的自动发布。`,
        )
    )
        return;
    return run(async () => {
        const route =
            "/api/admin/repository/ds920-plus/" +
            encodeURIComponent(record.packageId);
        const result = await request(route + "/rollback", {
            method: "POST",
            body: new URLSearchParams({
                artifactId: record.id,
                expectedVersion,
            }),
        });
        await refresh();
        if (history.value !== record) return;
        record.state =
            items.value.find((item) => item.id === record.id)?.state ??
            record.state;
        offeredVersion.value = result;
        const events = await request(
            "/api/admin/packages/" +
                encodeURIComponent(record.id) +
                "/publication-history",
        );
        if (history.value === record) record.events = events ?? [];
    });
}

function resumeAutomaticPublication() {
    const record = history.value;
    if (
        !window.confirm(
            "恢复已配置的自动发布规则？后续通过验证的新版可能替换当前供源版本。",
        )
    )
        return;
    return run(async () => {
        const route =
            "/api/admin/repository/ds920-plus/" +
            encodeURIComponent(record.packageId);
        const result = await request(route + "/resume-auto-publication", {
            method: "POST",
        });
        if (history.value === record) offeredVersion.value = result;
    });
}

function publishHistory() {
    return publish(history.value);
}

function unlistHistory() {
    if (!window.confirm("下架此版本？套件源将改为提供仍在发布的最高兼容版本。"))
        return;
    return unlist(history.value);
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
    <div class="shell admin-shell">
        <aside class="admin-sidebar">
            <div class="admin-brand">
                <span class="brand-mark">SPK</span><strong>套件工作台</strong>
            </div>
            <nav
                v-if="user?.administrator"
                class="admin-nav"
                aria-label="管理功能"
            >
                <details
                    v-for="group in menuGroups"
                    :key="group.title"
                    :open="true"
                >
                    <summary>{{ group.title }}</summary>
                    <div class="nav-children">
                        <button
                            v-for="item in group.items"
                            :key="item.id"
                            type="button"
                            class="nav-item"
                            :aria-current="
                                section === item.id ? 'page' : undefined
                            "
                            @click="showSection(item.id)"
                        >
                            {{ item.label }}
                        </button>
                    </div>
                </details>
            </nav>
            <div class="sidebar-footer">
                <span v-if="user">{{ user.username }}</span>
                <button
                    v-if="user"
                    type="button"
                    class="sidebar-logout"
                    :disabled="busy"
                    @click="logout"
                >
                    退出登录
                </button>
            </div>
        </aside>
        <main>
            <header class="admin-header">
                <div>
                    <p
                        v-if="user?.administrator && activeGroup"
                        class="admin-breadcrumb"
                    >
                        {{ activeGroup.title }}
                    </p>
                    <h1>
                        {{ user?.administrator ? activeTitle : "套件工作台" }}
                    </h1>
                </div>
                <a class="button-link secondary" href="#">返回套件目录</a>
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
            <PlatformEventsPanel v-else-if="section === 'events'" />
            <PlatformSettingsPanel v-else-if="section === 'settings'" />
            <ExternalCatalogPanel v-else-if="section === 'sources'" />
            <AiProviderSettings v-else-if="section === 'ai'" />
            <GitCredentialSettings v-else-if="section === 'git-credentials'" />
            <UpstreamPreview
                v-else-if="section === 'upstream'"
                @imported="run(refresh)"
            />
            <template v-else-if="section === 'schedules'">
                <UpstreamPreview key="upstream-schedules" scheduling />
                <ExternalCatalogPanel key="source-schedules" scheduling />
            </template>
            <BuildTaskPanel
                v-else-if="section === 'builds' || section === 'build-history'"
                :mode="section === 'builds' ? 'submit' : 'history'"
                :initial-trace="initialBuildTrace"
                @open-artifact="openBuildArtifact"
            />
            <template v-else-if="section === 'upload'">
                <section class="card uploader">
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
            </template>
            <template
                v-else-if="section === 'packages' || section === 'reviews'"
            >
                <section class="card">
                    <div class="section-head">
                        <h2>
                            {{
                                section === "reviews" ? "待处理版本" : "安装包"
                            }}
                        </h2>
                        <span>{{ packageRows.length }} 个版本</span>
                    </div>
                    <label
                        v-if="section === 'reviews'"
                        class="package-review-filter"
                    >
                        审批状态
                        <select v-model="reviewFilter">
                            <option value="">全部待处理</option>
                            <option value="review">
                                待审核（{{ awaitingReview.length }}）
                            </option>
                            <option value="publish">
                                待发布（{{ awaitingPublication.length }}）
                            </option>
                        </select>
                    </label>
                    <p v-if="!packageRows.length" class="empty">
                        {{
                            section === "reviews"
                                ? "没有符合条件的待处理版本。"
                                : "还没有安装包，上传第一个 SPK 开始管理。"
                        }}
                    </p>
                    <div v-else class="package-table-container">
                        <table class="package-table">
                            <thead>
                                <tr>
                                    <th scope="col">套件</th>
                                    <th scope="col">版本</th>
                                    <th scope="col">来源</th>
                                    <th scope="col">作者 / 维护者</th>
                                    <th scope="col">描述</th>
                                    <th scope="col">入库时间</th>
                                    <th scope="col">架构</th>
                                    <th scope="col">状态</th>
                                    <th scope="col">操作</th>
                                </tr>
                            </thead>
                            <tbody>
                                <tr v-for="item in packageRows" :key="item.id">
                                    <td data-label="套件">
                                        <strong>{{
                                            item.display_name
                                        }}</strong><small
                                            v-if="
                                                item.package_id !==
                                                    item.display_name ||
                                                item.category
                                            "
                                            >{{
                                                [
                                                    item.package_id !==
                                                    item.display_name
                                                        ? item.package_id
                                                        : "",
                                                    item.category,
                                                ]
                                                    .filter(Boolean)
                                                    .join(" · ")
                                            }}</small
                                        >
                                    </td>
                                    <td data-label="版本">
                                        {{ item.version }}
                                    </td>
                                    <td data-label="来源">
                                        {{
                                            item.sources
                                                ?.map(
                                                    (source) =>
                                                        sourceLabels[source],
                                                )
                                                .join("、") || "未记录"
                                        }}
                                    </td>
                                    <td data-label="作者／维护者">
                                        {{ item.maintainer || "未声明" }}
                                    </td>
                                    <td
                                        data-label="描述"
                                        class="package-description"
                                    >
                                        {{ item.description || "未提供描述" }}
                                    </td>
                                    <td data-label="入库时间">
                                        <time
                                            v-if="item.created_at"
                                            :datetime="item.created_at"
                                            >{{
                                                dateFormat.format(
                                                    new Date(item.created_at),
                                                )
                                            }}</time><span v-else>未记录</span>
                                    </td>
                                    <td data-label="架构">{{ item.arch }}</td>
                                    <td data-label="状态">
                                        <span
                                            class="package-status"
                                            :data-state="item.state"
                                            >{{ stateLabel(item.state) }}</span
                                        >
                                        <small
                                            v-if="item.public_release_blocked"
                                            >仅管理员可用</small
                                        >
                                    </td>
                                    <td data-label="操作">
                                        <div class="row-actions">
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
                                                :disabled="
                                                    busy ||
                                                    item.public_release_blocked
                                                "
                                            >
                                                发布</button
                                            ><button
                                                v-else-if="
                                                    item.state === 'PUBLISHED'
                                                "
                                                @click="withdraw(item)"
                                                :disabled="busy"
                                                class="secondary"
                                            >
                                                撤回</button
                                            ><a
                                                v-if="
                                                    item.state === 'PUBLISHED'
                                                "
                                                :href="
                                                    item.public_release_blocked
                                                        ? '/api/admin/packages/' +
                                                          item.id +
                                                          '/runtime-checks/file'
                                                        : '/downloads/' +
                                                          item.id +
                                                          '.spk'
                                                "
                                                class="button-link secondary"
                                                >下载</a
                                            >
                                            <button
                                                v-if="
                                                    item.state === 'PUBLISHED'
                                                "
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
                                                @click="
                                                    showHistory(item, $event)
                                                "
                                            >
                                                版本详情
                                            </button>
                                        </div>
                                    </td>
                                </tr>
                            </tbody>
                        </table>
                    </div>
                </section>
                <dialog
                    v-if="history"
                    ref="versionDetails"
                    class="card version-dialog"
                    aria-labelledby="history-title"
                    @cancel.prevent="closeHistory"
                >
                    <div class="section-head">
                        <h2 id="history-title">
                            {{ history.name }} {{ history.version }} 的版本详情
                        </h2>
                        <button
                            type="button"
                            class="secondary"
                            autofocus
                            @click="closeHistory"
                        >
                            关闭
                        </button>
                    </div>
                    <div class="version-dialog-body">
                        <div class="version-controls">
                            <section aria-labelledby="versions-heading">
                                <h3 id="versions-heading">历史版本</h3>
                                <ul class="version-list">
                                    <li
                                        v-for="version in packageVersions"
                                        :key="version.id"
                                    >
                                        <button
                                            type="button"
                                            class="secondary version-option"
                                            :aria-pressed="
                                                version.id === history.id
                                            "
                                            :disabled="busy"
                                            @click="showHistory(version)"
                                        >
                                            <strong>{{
                                                version.version
                                            }}</strong>
                                            <span>{{ version.arch }}</span>
                                            <span>{{
                                                stateLabel(version.state)
                                            }}</span>
                                        </button>
                                    </li>
                                </ul>
                            </section>
                            <section
                                class="version-publication"
                                aria-labelledby="publication-heading"
                            >
                                <h3 id="publication-heading">套件源版本回退</h3>
                                <p>
                                    选择已审核的旧版，查询当前供源版本后即可回退。已安装的
                                    NAS 套件需单独降级。
                                </p>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="checkOfferedVersion"
                                >
                                    查看 DS920+ 当前供源版本
                                </button>
                                <p v-if="offeredVersion" role="status">
                                    DSM 7.4-90080 ·
                                    {{
                                        offeredVersion.configured
                                            ? offeredVersion.version ||
                                              "暂无兼容发布版本"
                                            : "尚未配置公开套件源地址"
                                    }}
                                </p>
                                <template
                                    v-if="
                                        offeredVersion?.automaticPublicationPaused
                                    "
                                >
                                    <p>此套件的自动发布已暂停。</p>
                                    <button
                                        type="button"
                                        class="secondary"
                                        :disabled="busy"
                                        @click="resumeAutomaticPublication"
                                    >
                                        恢复自动发布
                                    </button>
                                </template>
                                <p v-if="history.public_release_blocked">
                                    当前部署限制此套件公开发布。
                                </p>
                                <button
                                    v-if="
                                        offeredVersion?.version &&
                                        offeredVersion.version !==
                                            history.version &&
                                        [
                                            'APPROVED',
                                            'UNLISTED',
                                            'PUBLISHED',
                                        ].includes(history.state) &&
                                        !history.public_release_blocked
                                    "
                                    type="button"
                                    :disabled="busy"
                                    @click="rollbackHistory"
                                >
                                    回退供源到此版本
                                </button>
                                <button
                                    v-if="
                                        history.state === 'APPROVED' ||
                                        history.state === 'UNLISTED'
                                    "
                                    type="button"
                                    :disabled="
                                        busy || history.public_release_blocked
                                    "
                                    @click="publishHistory"
                                >
                                    发布此版本
                                </button>
                                <button
                                    v-if="history.state === 'PUBLISHED'"
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="unlistHistory"
                                >
                                    下架此版本
                                </button>
                            </section>
                        </div>
                        <p v-if="error" class="error" role="alert">
                            {{ error }}
                        </p>
                        <form
                            class="version-category"
                            @submit.prevent="saveCategory"
                        >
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
                        <section
                            class="version-section"
                            v-if="history.compatibility"
                        >
                            <h3>DSM 兼容声明</h3>
                            <dl class="version-facts">
                                <dt>最低 DSM 版本</dt>
                                <dd>
                                    {{
                                        history.compatibility.minimumDsm ||
                                        "未声明"
                                    }}
                                </dd>
                                <dt>最高 DSM 版本</dt>
                                <dd>
                                    {{
                                        history.compatibility.maximumDsm ||
                                        "未声明"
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
                                        history.compatibility
                                            .excludedArchitectures
                                    "
                                >
                                    排除架构
                                </dt>
                                <dd
                                    v-if="
                                        history.compatibility
                                            .excludedArchitectures
                                    "
                                >
                                    {{
                                        history.compatibility
                                            .excludedArchitectures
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
                        </section>
                        <p v-else>无法读取 DSM 兼容声明。</p>
                        <RuntimeChecksPanel
                            :key="history.id"
                            :artifact-id="history.id"
                            :sha256="history.sha256"
                            :state="history.state"
                        />
                        <div class="version-activity">
                            <h3>状态变更</h3>
                            <span>下载请求 {{ history.downloadCount }} 次</span>
                        </div>
                        <p v-if="!history.events.length" class="version-empty">
                            暂无状态变更记录。
                        </p>
                        <table v-else class="version-events">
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
                        <div
                            class="version-review"
                            v-if="
                                history.state === 'DRAFT' ||
                                history.state === 'WITHDRAWN'
                            "
                        >
                            <button
                                type="button"
                                :disabled="busy"
                                @click="approveHistory"
                            >
                                审核通过
                            </button>
                        </div>
                        <section
                            v-if="history.builds.length"
                            class="version-section version-provenance"
                        >
                            <h3>构建来源</h3>
                            <ul>
                                <li
                                    v-for="build in history.builds"
                                    :key="build.id"
                                >
                                    <p class="source-value">
                                        {{ build.repository }} ·
                                        {{ build.source }}
                                        {{ build.refName }}
                                    </p>
                                    <p class="source-value">
                                        提交 <code>{{ build.commitSha }}</code>
                                    </p>
                                    <p class="source-value">
                                        配置镜像 <code>{{ build.image }}</code>
                                    </p>
                                    <p
                                        v-if="build.actualImageId"
                                        class="source-value"
                                    >
                                        实际镜像 ID
                                        <code>{{ build.actualImageId }}</code>
                                        <span v-if="build.actualImagePlatform">
                                            ·
                                            {{
                                                build.actualImagePlatform
                                            }}</span
                                        >
                                    </p>
                                    <p class="source-value">
                                        构建任务 <code>{{ build.id }}</code>
                                    </p>
                                    <button
                                        type="button"
                                        class="secondary"
                                        @click="openBuildTrace(build)"
                                    >
                                        查看构建时间线
                                    </button>
                                    <div v-if="build.pipelineRevisionId">
                                        流水线修订
                                        <code>{{
                                            build.pipelineRevisionId
                                        }}</code>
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
                        </section>
                        <section
                            v-if="history.sources.length"
                            class="version-section version-provenance"
                        >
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
                        </section>
                    </div>
                </dialog>
            </template>
        </main>
    </div>
</template>

<style scoped>
.source-value {
    overflow-wrap: anywhere;
}
</style>
