<script setup>
import { automationSections } from "../utils/automationSections";
import { computed, nextTick, ref, onMounted, defineAsyncComponent } from "vue";
import { version as platformVersion } from "../../package.json";
import { request } from "../api/request";
import { confirmAdmin } from "../utils/adminConfirmation";
import { getAdminSetup, logoutAccount } from "../api/adminAccount";
import BuildEnvironmentStatus from "../components/BuildEnvironmentStatus.vue";
import AccountAuditPanel from "../components/AccountAuditPanel.vue";
import AccountRegistrationForm from "../components/AccountRegistrationForm.vue";
import AdminPasswordForm from "../components/AdminPasswordForm.vue";
import AiMcpSettings from "../components/AiMcpSettings.vue";
import McpAccessSettings from "../components/McpAccessSettings.vue";
import GitCredentialSettings from "../components/GitCredentialSettings.vue";
import PlatformEventsPanel from "../components/PlatformEventsPanel.vue";
import AssignedWorkflowApproval from "../components/AssignedWorkflowApproval.vue";
import WorkflowApprovalInbox from "../components/WorkflowApprovalInbox.vue";
import AdminWorkflowLogsPage from "./AdminWorkflowLogsPage.vue";
import AdminWorkflowMonitorPage from "./AdminWorkflowMonitorPage.vue";
import UpstreamResourcesPage from "./UpstreamResourcesPage.vue";

import AdminPackagesPage from "./AdminPackagesPage.vue";
import AdminUploadPage from "./AdminUploadPage.vue";
import AdminSchedulesPage from "./AdminSchedulesPage.vue";

const AdminTerminalPage = defineAsyncComponent(
    () => import("./AdminTerminalPage.vue"),
);
const AdminMemberAccessPage = defineAsyncComponent(
    () => import("./AdminMemberAccessPage.vue"),
);
const ProjectSpacePage = defineAsyncComponent(
    () => import("./ProjectSpacePage.vue"),
);
const DeviceSpacePage = defineAsyncComponent(
    () => import("./DeviceSpacePage.vue"),
);
const terminalDevice = ref(null);
function openTerminal(deviceId) {
    if (!deviceId || terminalDevice.value) return;
    terminalDevice.value = {
        id: deviceId,
        scroll: window.scrollY,
        source: document.activeElement,
    };
}
async function returnToDevices() {
    const origin = terminalDevice.value;
    terminalDevice.value = null;
    await nextTick();
    if (origin?.source?.isConnected)
        origin.source.focus({ preventScroll: true });
    window.scrollTo(0, origin?.scroll ?? 0);
}
const AdminReleasesPage = defineAsyncComponent(
    () => import("./AdminReleasesPage.vue"),
);
const AdminStoragePage = defineAsyncComponent(
    () => import("./AdminStoragePage.vue"),
);
const AdminBuildEnvironmentsPage = defineAsyncComponent(
    () => import("./AdminBuildEnvironmentsPage.vue"),
);
const AdminSigningPage = defineAsyncComponent(
    () => import("./AdminSigningPage.vue"),
);
const AdminPlatformMonitorPage = defineAsyncComponent(
    () => import("./AdminPlatformMonitorPage.vue"),
);
const AdminDevicesPage = defineAsyncComponent(
    () => import("./AdminDevicesPage.vue"),
);
const AdminAutoAcceptancePage = defineAsyncComponent(
    () => import("./AdminAutoAcceptancePage.vue"),
);
const AdminAcceptancePage = defineAsyncComponent(
    () => import("./AdminAcceptancePage.vue"),
);
const AdminWorkflowPage = defineAsyncComponent(
    () => import("./AdminWorkflowPage.vue"),
);
const AdminWorkflowLibraryPage = defineAsyncComponent(
    () => import("./AdminWorkflowLibraryPage.vue"),
);
const BuildTaskPanel = defineAsyncComponent(
    () => import("../components/BuildTaskPanel.vue"),
);
const AutomationSettingsPanel = defineAsyncComponent(
    () => import("../components/AutomationSettingsPanel.vue"),
);
const ResourceFetchSettingsPanel = defineAsyncComponent(
    () => import("../components/ResourceFetchSettingsPanel.vue"),
);
const DraftRetentionPanel = defineAsyncComponent(
    () => import("../components/DraftRetentionPanel.vue"),
);
const PlatformSettingsPanel = defineAsyncComponent(
    () => import("../components/PlatformSettingsPanel.vue"),
);
const ExternalCatalogPanel = defineAsyncComponent(
    () => import("../components/ExternalCatalogPanel.vue"),
);
const AiProviderSettings = defineAsyncComponent(
    () => import("../components/AiProviderSettings.vue"),
);
const AiSkillSettings = defineAsyncComponent(
    () => import("../components/AiSkillSettings.vue"),
);
const WorkflowNotificationSettings = defineAsyncComponent(
    () => import("../components/WorkflowNotificationSettings.vue"),
);

const user = ref(null);
const menuVisible = ref(false);
function toggleMenu() {
    menuVisible.value = !menuVisible.value;
}
const username = ref("");
const password = ref("");
const error = ref("");
const busy = ref(false);
const initialBuildTrace = ref(null);
const initialArtifactId = ref("");
const entryQuery = new URLSearchParams(window.location.search);
const approvalLink =
    entryQuery.get("approval") === "1" && entryQuery.get("node");
const workflowLink = entryQuery.get("project") && entryQuery.get("run");
const initialProjectId = ref(workflowLink ? entryQuery.get("project") : "");
const initialRunId = ref(workflowLink ? entryQuery.get("run") : "");
const initialKeyword = ref("");
const initialAttemptId = ref("");
const initialNodeId = ref(entryQuery.get("node") ?? "");
const assignedSelection = ref(
    approvalLink && workflowLink
        ? {
              projectId: entryQuery.get("project"),
              runId: entryQuery.get("run"),
              nodeId: approvalLink,
          }
        : null,
);
const initialEntryId = ref("");
const initialDraftId = ref("");
const listTrace = ref(null);
const loginNotice = ref("");
const registrationAvailable = ref(false);
const showRegistration = ref(false);
const section = ref(
    approvalLink ? "assigned-approval" : workflowLink ? "workflow" : "packages",
);
const workflowEditor = ref(false);
const workflowWorkspace = computed(
    () =>
        (section.value === "workflow" || !!listTrace.value) &&
        workflowEditor.value,
);
const menuGroups = [
    {
        title: "套件发布",
        items: [
            { id: "packages", label: "安装包列表" },
            { id: "reviews", label: "发布审批" },
            { id: "releases", label: "发布渠道" },
            { id: "upload", label: "上传安装包" },
            { id: "sources", label: "第三方套件源" },
            { id: "signing", label: "套件签名" },
            { id: "publishing", label: "校验与发布保护" },
        ],
    },
    {
        title: "构建与上游",
        items: [
            { id: "upstream", label: "上游资源" },
            { id: "discovery", label: "定时检查与发现" },
            { id: "workflow", label: "流水线编排" },
            { id: "auto-acceptance", label: "自动验收" },
            { id: "workflow-library", label: "模板市场与迁移" },
            { id: "project-space", label: "项目空间" },
            { id: "run-monitor", label: "运行监控" },
            { id: "workflow-logs", label: "日志检索" },
            { id: "approval-inbox", label: "待我审批" },
            { id: "schedules", label: "调度任务" },
            { id: "git-credentials", label: "Git 凭证" },
        ],
    },
    {
        title: "构建配置",
        items: [
            { id: "build-environments", label: "构建环境" },
            { id: "resource-fetch", label: "源码与依赖获取" },
            { id: "routes", label: "依赖镜像源" },
            { id: "workers", label: "Worker 与队列" },
            { id: "build-history", label: "构建任务记录" },
        ],
    },
    {
        title: "设备管理",
        items: [
            { id: "devices", label: "群晖服务器" },
            { id: "acceptance", label: "验收任务" },
        ],
    },
    {
        title: "AI 配置",
        items: [
            { id: "ai", label: "模型服务" },
            { id: "budgets", label: "计费与预算" },
            { id: "ai-mcp", label: "MCP 服务" },
            { id: "mcp-access", label: "MCP 接入令牌" },
            { id: "ai-skills", label: "Skill" },
        ],
    },
    {
        title: "系统管理",
        items: [
            { id: "account", label: "账号设置" },
            { id: "member-access", label: "成员授权" },
            { id: "platform-monitor", label: "平台服务器监控" },
            { id: "events", label: "平台事件" },
            { id: "audit", label: "账号审计" },
            { id: "notifications", label: "通知配置" },
            { id: "storage", label: "资源与存储" },

            { id: "monitoring", label: "告警与通知重试" },
            { id: "retention", label: "保留与归档" },
            { id: "network", label: "服务连接与代理" },
            { id: "settings", label: "部署信息" },
        ],
    },
];
const settingsLinks = menuGroups
    .flatMap((group) => group.items)
    .filter(
        ({ id }) =>
            Object.hasOwn(automationSections, id) ||
            ["resource-fetch", "build-environments", "build-history"].includes(
                id,
            ),
    );
const memberMenu = [
    { id: "project-space", label: "项目空间" },
    { id: "approval-inbox", label: "待我审批" },
    { id: "device-space", label: "我的设备" },
];
const memberTitle = computed(
    () =>
        memberMenu.find((item) => item.id === section.value)?.label ??
        "套件工作台",
);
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

const bindingDirty = ref(false);
function recordBindingChanges(value) {
    bindingDirty.value = value;
}
function confirmLeaveBindings() {
    return confirmAdmin({
        title: "放弃受信绑定的未保存修改？",
        message: "离开自动验收会丢失尚未保存的参数。已提交的修订保持不变。",
        confirmLabel: "放弃修改并离开",
    });
}
async function chooseSection(id) {
    if (section.value !== id && bindingDirty.value) {
        if (!(await confirmLeaveBindings())) return;
        bindingDirty.value = false;
    }
    showSection(id);
}
async function returnToCatalog(event) {
    if (!bindingDirty.value) return;
    event.preventDefault();
    if (await confirmLeaveBindings()) window.location.hash = "";
}

function showSection(id) {
    initialDraftId.value = "";
    terminalDevice.value = null;
    menuVisible.value = false;
    initialBuildTrace.value = null;
    initialArtifactId.value = "";
    initialProjectId.value = "";
    initialRunId.value = "";
    initialNodeId.value = "";
    initialKeyword.value = "";
    initialAttemptId.value = "";
    assignedSelection.value = null;
    initialEntryId.value = "";
    listTrace.value = null;
    workflowEditor.value = false;
    section.value = id;
    error.value = "";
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
    bindingDirty.value = false;
    user.value = null;
    initialDraftId.value = "";
    terminalDevice.value = null;
    password.value = "";
    section.value = "packages";
    initialArtifactId.value = "";
    initialBuildTrace.value = null;
    initialProjectId.value = "";
    initialRunId.value = "";
    initialNodeId.value = "";
    initialKeyword.value = "";
    initialAttemptId.value = "";
    assignedSelection.value = null;
    workflowEditor.value = false;
    initialEntryId.value = "";
    listTrace.value = null;
    error.value = "";
    loginNotice.value = notice;
}

function onPasswordChanged() {
    resetSessionView("密码已修改，请使用新密码登录。");
}

async function logout() {
    if (bindingDirty.value && !(await confirmLeaveBindings())) return;
    return run(async () => {
        await logoutAccount();
        resetSessionView("已退出登录。");
    });
}

function openBuildArtifact(id) {
    showSection("packages");
    initialArtifactId.value = id;
}

function openBuildTrace(build, attemptId = "", keyword = "") {
    showSection("build-history");
    initialBuildTrace.value = build;
    initialAttemptId.value = attemptId;
    initialKeyword.value = keyword;
}

function openProjectSection(id, projectId) {
    showSection(id);
    initialProjectId.value = projectId;
}

function openScheduleTrigger(projectId, entryId) {
    openProjectSection("workflow", projectId);
    initialEntryId.value = entryId;
}
function openLibraryDraft(projectId, draftId) {
    openProjectSection("workflow", projectId);
    initialDraftId.value = draftId;
}
function openWorkflowLibrary(projectId) {
    openProjectSection("workflow-library", projectId);
}

function openMonitoredRun(projectId, runId, nodeId = "", keyword = "") {
    listTrace.value = {
        projectId,
        runId,
        nodeId,
        keyword,
        scroll: window.scrollY,
        source: document.activeElement,
        label:
            section.value === "schedules"
                ? "返回执行记录"
                : section.value === "acceptance"
                  ? "返回验收任务"
                  : section.value === "auto-acceptance"
                    ? "返回自动验收"
                    : section.value === "workflow-logs"
                      ? "返回日志检索"
                      : "返回运行监控",
    };
    window.scrollTo(0, 0);
}

async function returnToHistory() {
    const origin = listTrace.value;
    listTrace.value = null;
    workflowEditor.value = false;
    await nextTick();
    if (origin?.source?.isConnected)
        origin.source.focus({ preventScroll: true });
    window.scrollTo(0, origin?.scroll ?? 0);
}

function openAssignedApproval(item) {
    showSection("assigned-approval");
    assignedSelection.value = item;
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
async function currentUser() {
    user.value = await request("/api/account/me");
    if (
        user.value &&
        !user.value.administrator &&
        section.value !== "assigned-approval"
    )
        showSection("project-space");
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
        await currentUser();
    });
}
onMounted(() =>
    run(async () => {
        try {
            await currentUser();
        } catch {
            user.value = null;
            registrationAvailable.value =
                (await getAdminSetup())?.registrationAvailable ?? false;
        }
    }),
);
</script>

<template>
    <div
        class="shell admin-shell"
        :class="{ 'workflow-workspace': workflowWorkspace }"
    >
        <aside
            class="admin-sidebar"
            :class="{
                compact: !!user,
                expanded: menuVisible,
            }"
        >
            <div class="admin-brand">
                <span class="brand-mark">SPK</span>
                <strong
                    >套件工作台<small class="platform-version"
                        >v{{ platformVersion }}</small
                    ></strong
                >
                <button
                    type="button"
                    class="secondary mobile-menu"
                    :aria-expanded="menuVisible"
                    @click="toggleMenu"
                >
                    {{ menuVisible ? "收起菜单" : "展开菜单" }}
                </button>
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
                            @click="chooseSection(item.id)"
                        >
                            {{ item.label }}
                        </button>
                    </div>
                </details>
            </nav>
            <nav v-else-if="user" class="admin-nav" aria-label="账号功能">
                <button
                    v-for="item in memberMenu"
                    :key="item.id"
                    type="button"
                    class="nav-item"
                    :aria-current="section === item.id ? 'page' : undefined"
                    @click="showSection(item.id)"
                >
                    {{ item.label }}
                </button>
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
            <header v-if="!workflowWorkspace" class="admin-header">
                <div>
                    <p
                        v-if="user?.administrator && activeGroup"
                        class="admin-breadcrumb"
                    >
                        {{ activeGroup.title }}
                    </p>
                    <h1>
                        {{
                            user?.administrator
                                ? activeTitle || "套件工作台"
                                : memberTitle
                        }}
                    </h1>
                </div>
                <a
                    class="button-link secondary"
                    href="#"
                    @click="returnToCatalog"
                    >返回套件目录</a
                >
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
            <template
                v-else-if="section === 'assigned-approval' && assignedSelection"
            >
                <div class="row-actions">
                    <button
                        type="button"
                        class="secondary"
                        @click="showSection('approval-inbox')"
                    >
                        返回待我审批
                    </button>
                </div>
                <AssignedWorkflowApproval
                    :key="
                        assignedSelection.runId + '/' + assignedSelection.nodeId
                    "
                    :project="assignedSelection.projectId"
                    :run="assignedSelection.runId"
                    :node="assignedSelection.nodeId"
                    :actor="user.username"
                />
            </template>
            <WorkflowApprovalInbox
                v-else-if="section === 'approval-inbox'"
                @open="openAssignedApproval"
            />
            <ProjectSpacePage
                v-else-if="section === 'project-space'"
                :username="user.username"
                :administrator="user.administrator"
                @open-draft="openLibraryDraft"
            />
            <template
                v-else-if="
                    section ===
                    (user.administrator ? 'devices' : 'device-space')
                "
            >
                <AdminDevicesPage
                    v-if="user.administrator"
                    @open-terminal="openTerminal"
                />
                <DeviceSpacePage v-else @open-terminal="openTerminal" />
                <AdminTerminalPage
                    v-if="terminalDevice"
                    :key="terminalDevice.id"
                    :initial-device-id="terminalDevice.id"
                    :member="!user.administrator"
                    @back="returnToDevices"
                />
            </template>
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
            <AdminMemberAccessPage v-else-if="section === 'member-access'" />
            <PlatformEventsPanel v-else-if="section === 'events'" />
            <PlatformSettingsPanel
                v-else-if="section === 'settings'"
                :links="settingsLinks"
                @navigate="showSection"
            />
            <ResourceFetchSettingsPanel
                v-else-if="section === 'resource-fetch'"
                :initial-project-id="initialProjectId"
            />
            <template v-else-if="Object.hasOwn(automationSections, section)">
                <section class="card" v-if="section === 'workers'">
                    <BuildEnvironmentStatus management>
                        <template #queue="{ refresh }">
                            <AutomationSettingsPanel
                                section="workers"
                                @saved="refresh"
                            />
                        </template>
                    </BuildEnvironmentStatus>
                </section>
                <AutomationSettingsPanel
                    v-else
                    :key="section"
                    :section="section"
                />
                <DraftRetentionPanel v-if="section === 'retention'" />
            </template>
            <AdminBuildEnvironmentsPage
                @navigate="showSection"
                v-else-if="section === 'build-environments'"
            />
            <WorkflowNotificationSettings
                v-else-if="section === 'notifications'"
            />
            <AdminReleasesPage v-else-if="section === 'releases'" />
            <AdminPlatformMonitorPage
                v-else-if="section === 'platform-monitor'"
            />
            <AdminStoragePage v-else-if="section === 'storage'" />
            <AdminSigningPage v-else-if="section === 'signing'" />
            <ExternalCatalogPanel v-else-if="section === 'sources'" />
            <AiProviderSettings v-else-if="section === 'ai'" />
            <AiMcpSettings v-else-if="section === 'ai-mcp'" />
            <McpAccessSettings v-else-if="section === 'mcp-access'" />
            <AiSkillSettings v-else-if="section === 'ai-skills'" />
            <GitCredentialSettings v-else-if="section === 'git-credentials'" />
            <AdminWorkflowLibraryPage
                v-else-if="section === 'workflow-library'"
                :initial-project-id="initialProjectId"
                @open-draft="openLibraryDraft"
            />
            <UpstreamResourcesPage
                v-else-if="section === 'upstream'"
                :initial-project-id="initialProjectId"
                @open-project-section="openProjectSection"
            />
            <template
                v-else-if="
                    [
                        'workflow',
                        'acceptance',
                        'auto-acceptance',
                        'schedules',
                        'run-monitor',
                        'workflow-logs',
                    ].includes(section)
                "
            >
                <div v-if="section === 'auto-acceptance'" v-show="!listTrace">
                    <AdminAutoAcceptancePage
                        @binding-dirty="recordBindingChanges"
                        :initial-project-id="initialProjectId"
                        @track="openMonitoredRun"
                    />
                </div>
                <div v-if="section === 'acceptance'" v-show="!listTrace">
                    <AdminAcceptancePage
                        :active="!listTrace"
                        @track="openMonitoredRun"
                    />
                </div>
                <div v-if="section === 'run-monitor'" v-show="!listTrace">
                    <AdminWorkflowMonitorPage
                        :active="!listTrace"
                        @track="openMonitoredRun"
                    />
                </div>
                <div v-if="section === 'workflow-logs'" v-show="!listTrace">
                    <AdminWorkflowLogsPage
                        @track="openMonitoredRun"
                        @open-build="openBuildTrace"
                    />
                </div>
                <AdminSchedulesPage
                    v-if="section === 'schedules'"
                    :initial-project-id="initialProjectId"
                    :tracking="!!listTrace"
                    @open-sources="showSection('sources')"
                    @open-workflow="openScheduleTrigger"
                    @track="openMonitoredRun"
                />
                <AdminWorkflowPage
                    v-if="section === 'workflow' || listTrace"
                    :key="section"
                    :initial-project-id="
                        listTrace?.projectId ?? initialProjectId
                    "
                    :initial-entry-id="initialEntryId"
                    :initial-draft-id="initialDraftId"
                    @open-library="openWorkflowLibrary"
                    @open-acceptance="
                        openProjectSection('auto-acceptance', $event)
                    "
                    :initial-run-id="listTrace?.runId ?? initialRunId"
                    :initial-node-id="listTrace?.nodeId ?? initialNodeId"
                    :initial-keyword="listTrace?.keyword ?? initialKeyword"
                    :return-label="listTrace?.label"
                    :actor="user.username"
                    @return-to-history="returnToHistory"
                    @editor-state="workflowEditor = $event"
                    @open-project="openProjectSection('upstream', $event)"
                    @open-build="openBuildTrace"
                    @open-artifact="openBuildArtifact"
                />
            </template>
            <BuildTaskPanel
                v-else-if="section === 'build-history'"
                mode="history"
                :initial-trace="initialBuildTrace"
                :initial-attempt-id="initialAttemptId"
                :initial-keyword="initialKeyword"
                :initial-project-id="initialProjectId"
                @open-artifact="openBuildArtifact"
                @open-history="openBuildTrace"
                @open-upstream="showSection('upstream')"
            />
            <AdminUploadPage
                v-else-if="section === 'upload'"
                @open-build="openBuildTrace"
                @open-packages="chooseSection('packages')"
            />
            <AdminPackagesPage
                v-else-if="section === 'packages' || section === 'reviews'"
                :key="section"
                :section="section"
                :initial-artifact-id="initialArtifactId"
                @open-build="openBuildTrace"
            />
        </main>
    </div>
</template>
