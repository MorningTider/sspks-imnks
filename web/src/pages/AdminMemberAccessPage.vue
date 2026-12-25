<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    memberAccess,
    setMember,
    setDeviceGrant,
    type AccessOverview,
    type MemberRole,
} from "../api/memberSpace";
import { roleNames, terminalEligible } from "../utils/memberSpace";
import { confirmAdmin } from "../utils/adminConfirmation";

const data = ref<AccessOverview>();
const username = ref("");
const projectId = ref("");
const deviceId = ref("");
const role = ref<MemberRole | "">("");
const view = ref(false);
const terminal = ref(false);
const busy = ref(false);
const error = ref("");
const notice = ref("");
const project = computed(() =>
    data.value?.projects.find((p) => p.projectId === projectId.value),
);
const device = computed(() =>
    data.value?.devices.find((d) => d.deviceId === deviceId.value),
);
const members = computed(
    () =>
        data.value?.members.filter((m) => m.username === username.value) ?? [],
);
const grants = computed(
    () => data.value?.grants.filter((g) => g.username === username.value) ?? [],
);
const current = computed(() =>
    members.value.find((m) => m.projectId === projectId.value),
);
const grant = computed(() =>
    grants.value.find((g) => g.deviceId === deviceId.value),
);
const canGrant = computed(() => terminalEligible(device.value));
const changed = computed(
    () =>
        !!grant.value?.view !== view.value ||
        !!grant.value?.terminal !== terminal.value,
);

function editProject(id: string) {
    projectId.value = id;
    role.value = current.value?.role ?? "";
}
function editDevice(id: string) {
    deviceId.value = id;
    view.value = !!grant.value?.view;
    terminal.value = !!grant.value?.terminal && canGrant.value;
}
function switchUser() {
    notice.value = error.value = "";
    editProject("");
    editDevice("");
}
async function refresh() {
    data.value = undefined;
    data.value = await memberAccess();
    if (!data.value.accounts.includes(username.value)) username.value = "";
    editProject(project.value?.projectId ?? "");
    editDevice(device.value?.deviceId ?? "");
}
async function run(action: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    notice.value = error.value = "";
    try {
        await action();
    } catch (e) {
        error.value = e instanceof Error ? e.message : "无法读取授权，请刷新。";
    } finally {
        busy.value = false;
    }
}
function reload() {
    return run(refresh);
}
function changeRole(revoke = false) {
    const target = project.value,
        account = username.value,
        next = revoke ? null : role.value;
    if (
        !target ||
        !account ||
        next === "" ||
        (!next && !current.value) ||
        current.value?.role === next
    )
        return;
    const verb = next ? "设为" + roleNames[next] : "撤销项目角色";
    const managed = target.managed
        ? ""
        : "该项目会开始按成员授权，原指定审批人还须具有审核人角色。撤销最后一个成员后仍继续按成员授权。";
    return run(async () => {
        if (
            !(await confirmAdmin({
                title: "更改项目成员",
                message:
                    "在「" +
                    target.name +
                    "」中为 " +
                    account +
                    " " +
                    verb +
                    "。" +
                    managed,
                confirmLabel: verb,
            }))
        )
            return;
        await setMember(target.projectId, account, next);
        notice.value = "已更新 " + account + " 的项目角色。";
        await refresh();
    });
}
function changeDevice(revoke = false) {
    const target = device.value,
        account = username.value;
    if (!target || !account || (revoke ? !grant.value : !changed.value)) return;
    const grantView = !revoke && view.value,
        grantTerminal = !revoke && terminal.value;
    if (grantTerminal && !canGrant.value) return;
    const granted = [
        grantView ? "查看设备清单" : "",
        grantTerminal ? "使用命令行" : "",
    ]
        .filter(Boolean)
        .join("、");
    const verb = granted
        ? "授予 " + account + " " + granted + " 权限"
        : "撤销 " + account + " 的全部设备权限";
    return run(async () => {
        if (
            !(await confirmAdmin({
                title: grantTerminal ? "确认开放测试机命令行" : "更改设备权限",
                message:
                    "在「" +
                    target.name +
                    "」上" +
                    verb +
                    "。" +
                    (grantTerminal
                        ? "该账号可以使用已配置的远程身份执行命令并修改测试机。"
                        : grant.value?.terminal
                          ? "撤销命令行权限会断开此成员在该设备的会话。"
                          : ""),
                confirmLabel: grantTerminal ? "确认授权命令行" : "确认更改",
            }))
        )
            return;
        await setDeviceGrant(
            {
                deviceId: target.deviceId,
                username: account,
                view: grantView,
                terminal: grantTerminal,
            },
            grantTerminal,
        );
        notice.value = "已更新 " + account + " 的设备权限。";
        await refresh();
    });
}
onMounted(reload);
</script>
<template>
    <div class="members">
        <section class="card">
            <div class="section-head">
                <label
                    >普通账号
                    <select
                        v-model="username"
                        :disabled="busy"
                        @change="switchUser"
                    >
                        <option value="">请选择账号</option>
                        <option
                            v-for="account in data?.accounts"
                            :key="account"
                            :value="account"
                        >
                            {{ account }}
                        </option>
                    </select></label
                >
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="reload"
                >
                    刷新授权
                </button>
            </div>
            <p v-if="data && !data.accounts.length">暂无普通账号。</p>
            <p>项目和设备分别授权。管理员在管理页面操作，无需分配项目角色。</p>
            <p v-if="busy" role="status">正在处理授权…</p>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <p v-if="notice" class="success" role="status">{{ notice }}</p>
        </section>
        <template v-if="username && data">
            <section class="card">
                <h2>项目角色 · {{ members.length }}</h2>
                <p>
                    开发者可提交草稿，审核人可查看和审批草稿，只读成员可查看运行记录与草稿摘要。成员不能通过草稿审批直接发布套件。
                </p>
                <div class="row-actions" v-if="members.length">
                    <button
                        type="button"
                        v-for="m in members"
                        :key="m.projectId"
                        class="secondary"
                        :disabled="busy"
                        @click="editProject(m.projectId)"
                    >
                        {{
                            data.projects.find(
                                (p) => p.projectId === m.projectId,
                            )?.name ?? m.projectId
                        }}
                        · {{ roleNames[m.role] }}
                    </button>
                </div>
                <fieldset :disabled="busy">
                    <div class="fields">
                        <label
                            >项目<select
                                v-model="projectId"
                                @change="editProject(projectId)"
                            >
                                <option value="">选择项目</option>
                                <option
                                    v-for="p in data.projects"
                                    :value="p.projectId"
                                    :key="p.projectId"
                                >
                                    {{ p.name }} ·
                                    {{
                                        p.managed ? "已按成员授权" : "尚未纳管"
                                    }}
                                </option>
                            </select></label
                        >
                        <label
                            >角色<select v-model="role" :disabled="!project">
                                <option value="">请选择角色</option>
                                <option value="DEVELOPER">开发者</option>
                                <option value="REVIEWER">审核人</option>
                                <option value="VIEWER">只读成员</option>
                            </select></label
                        >
                    </div>
                    <p v-if="project && !project.managed" class="warn">
                        首次授权后，指定的普通账号审批人还须具有此项目的审核人角色，且仅可审批当前修订。撤销所有成员后仍保留该限制。
                    </p>
                    <div class="row-actions">
                        <button
                            type="button"
                            :disabled="
                                !project || !role || role === current?.role
                            "
                            @click="changeRole()"
                        >
                            保存项目角色
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            v-if="current"
                            @click="changeRole(true)"
                        >
                            撤销项目角色
                        </button>
                    </div>
                </fieldset>
            </section>
            <section class="card">
                <h2>设备权限 · {{ grants.length }}</h2>
                <p>
                    查看权限仅开放已同步的设备和套件清单。命令行允许成员以设备上配置的账号执行命令，仅可授权已信任的测试机。修改设备连接配置会撤销该设备全部成员授权。
                </p>
                <div class="row-actions" v-if="grants.length">
                    <button
                        v-for="g in grants"
                        type="button"
                        :key="g.deviceId"
                        class="secondary"
                        :disabled="busy"
                        @click="editDevice(g.deviceId)"
                    >
                        {{
                            data.devices.find((d) => d.deviceId === g.deviceId)
                                ?.name ?? g.deviceId
                        }}{{ g.view ? " · 清单" : ""
                        }}{{ g.terminal ? " · 命令行" : "" }}
                    </button>
                </div>
                <fieldset :disabled="busy">
                    <label
                        >设备<select
                            v-model="deviceId"
                            @change="editDevice(deviceId)"
                        >
                            <option value="">选择设备</option>
                            <option
                                v-for="d in data.devices"
                                :value="d.deviceId"
                                :key="d.deviceId"
                            >
                                {{ d.name }} ·
                                {{ d.environment === "TEST" ? "测试" : "生产" }}
                            </option>
                        </select></label
                    >
                    <div class="row-actions">
                        <label class="choice"
                            ><input
                                type="checkbox"
                                v-model="view"
                                :disabled="!device"
                            />查看设备清单</label
                        >
                        <label class="choice"
                            ><input
                                type="checkbox"
                                v-model="terminal"
                                :disabled="!canGrant"
                            />使用命令行</label
                        >
                    </div>
                    <p v-if="device && !canGrant">
                        此设备不能授权命令行。{{
                            grant?.terminal
                                ? "保存将同时清除之前的命令行授权。"
                                : ""
                        }}
                    </p>
                    <div class="row-actions">
                        <button
                            type="button"
                            :disabled="!device || !changed"
                            @click="changeDevice()"
                        >
                            保存设备权限
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            v-if="grant"
                            @click="changeDevice(true)"
                        >
                            撤销设备权限
                        </button>
                    </div>
                </fieldset>
            </section>
        </template>
    </div>
</template>
<style scoped>
.members {
    min-width: 0;
    overflow-wrap: anywhere;
}
.members fieldset {
    padding: 0;
    border: none;
    min-width: 0;
    margin: 12px 0 0;
}
.members .section-head {
    align-items: end;
}
.members .section-head label {
    width: min(20rem, 100%);
}
.members label {
    min-width: 0;
    max-width: 100%;
    display: grid;
    gap: 6px;
}
.members select {
    max-width: 100%;
    min-width: 0;
}
.fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(260px, 100%), 1fr));
    gap: 16px;
}
.members .row-actions {
    margin-top: 14px;
}
.members .choice {
    display: flex;
    gap: 7px;
    align-items: center;
}
.members .warn {
    padding: 12px;
    border-left: 4px solid #ae6a0e;
    background: #fff5e2;
    color: #784312;
}
</style>
