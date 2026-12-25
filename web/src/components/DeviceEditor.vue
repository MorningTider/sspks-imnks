<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { saveDevice, type Device, type DeviceSettings } from "../api/devices";
import AdminFormDialog from "./AdminFormDialog.vue";
const props = defineProps<{ device?: Device }>();
const open = defineModel<boolean>({ required: true });
const emit = defineEmits<{ saved: [device: Device] }>();
const saving = ref(false);
const error = ref("");
const mode = ref<"keep" | "change" | "clear">("change");
const configureSsh = ref(true);
const secret = ref("");
function settings(d?: Device): DeviceSettings {
    return {
        name: d?.name ?? "",
        host: d?.host ?? "",
        fallbackHost: d?.fallbackHost ?? "",
        username: d?.username ?? "",
        port: d?.port ?? 22,
        groupName: d?.groupName ?? "",
        environment: d?.environment ?? "PRODUCTION",
        authType: d?.authType ?? "PASSWORD",
        timeoutSeconds: d?.timeoutSeconds ?? 15,
        syncMinutes: d?.syncMinutes ?? 0,
        enabled: d?.enabled ?? true,
    };
}
const form = ref(settings());
watch(open, (visible) => {
    secret.value = "";
    error.value = "";
    if (!visible) return;
    form.value = settings(props.device);
    configureSsh.value =
        !props.device ||
        props.device.credentialConfigured ||
        !!props.device.username;
    mode.value = props.device?.credentialConfigured ? "keep" : "change";
});
const invalidatesLinks = computed(() => {
    const d = props.device;
    return (
        d &&
        ((d.enabled && !form.value.enabled) ||
            form.value.host !== d.host ||
            form.value.fallbackHost !== d.fallbackHost ||
            form.value.port !== d.port ||
            (configureSsh.value && mode.value !== "keep"))
    );
});
function resetCredential() {
    secret.value = "";
    mode.value = "change";
}
async function submit() {
    if (saving.value) return;
    saving.value = true;
    error.value = "";
    try {
        const saved = await saveDevice(
            props.device?.id ?? "",
            configureSsh.value
                ? form.value
                : { ...form.value, username: "", syncMinutes: 0 },
            !configureSsh.value || mode.value === "keep"
                ? undefined
                : mode.value === "clear"
                  ? ""
                  : secret.value,
        );
        open.value = false;
        emit("saved", saved);
    } catch (e) {
        error.value = e instanceof Error ? e.message : "无法保存设备";
    } finally {
        saving.value = false;
    }
}
</script>
<template>
    <AdminFormDialog
        v-model="open"
        :title="device ? '编辑群晖服务器' : '添加群晖服务器'"
        :busy="saving"
    >
        <form class="device-fields" @submit.prevent="submit">
            <p class="span">
                保存后可核对 SSH 指纹或配对 NAS
                Agent。两种方式均只采集设备清单。
            </p>
            <label
                >设备名称<input
                    required
                    v-model.trim="form.name"
                    maxlength="100"
            /></label>
            <label
                >环境<select v-model="form.environment">
                    <option value="PRODUCTION">生产 · 只读</option>
                    <option value="TEST">测试 · 只读</option>
                </select></label
            >
            <label
                >主机地址<input
                    required
                    v-model.trim="form.host"
                    placeholder="IP 或域名，不含端口"
            /></label>
            <label
                >备用地址（可选）<input
                    v-model.trim="form.fallbackHost"
                    placeholder="同一台设备的另一地址"
            /></label>
            <label>设备组（可选）<input v-model.trim="form.groupName" /></label>
            <label class="enabled span" v-if="!device?.credentialConfigured">
                <input
                    type="checkbox"
                    v-model="configureSsh"
                    @change="resetCredential"
                />配置 SSH 连接
            </label>
            <p class="span" v-if="!configureSsh">
                只使用 Agent 上报，无需 SSH 登录信息。同步前请在设备详情中配对。
            </p>
            <template v-else>
                <label
                    >SSH 端口<input
                        required
                        v-model.number="form.port"
                        type="number"
                        min="1"
                        max="65535"
                /></label>
                <label
                    >SSH 账号<input
                        required
                        v-model.trim="form.username"
                        autocomplete="off"
                        @change="resetCredential"
                /></label>
                <label
                    >认证方式<select
                        v-model="form.authType"
                        @change="resetCredential"
                    >
                        <option value="PASSWORD">密码</option>
                        <option value="PRIVATE_KEY">SSH 私钥</option>
                    </select></label
                >
                <label v-if="device?.credentialConfigured" class="span"
                    >已保存凭证
                    <select v-model="mode" @change="secret = ''">
                        <option
                            value="keep"
                            :disabled="
                                device.authType !== form.authType ||
                                device.username !== form.username
                            "
                        >
                            保留原凭证
                        </option>
                        <option value="change">替换凭证</option>
                        <option value="clear">清除凭证、主机信任与快照</option>
                    </select>
                </label>
                <template v-if="mode === 'change'">
                    <label v-if="form.authType === 'PASSWORD'" class="span"
                        >SSH 密码<input
                            required
                            v-model="secret"
                            type="password"
                            autocomplete="new-password"
                    /></label>
                    <label v-else class="span"
                        >SSH 私钥（无口令）<textarea
                            required
                            rows="4"
                            v-model="secret"
                            autocomplete="off"
                            spellcheck="false"
                        ></textarea>
                    </label>
                </template>
                <label
                    >连接超时（秒）<input
                        required
                        type="number"
                        v-model.number="form.timeoutSeconds"
                        min="1"
                        max="120"
                /></label>
                <label
                    >同步间隔（分钟，0 表示手动）<input
                        required
                        type="number"
                        v-model.number="form.syncMinutes"
                        min="0"
                        max="10080"
                /></label>
            </template>
            <label class="enabled"
                ><input type="checkbox" v-model="form.enabled" />启用设备</label
            >
            <p class="span" role="status" v-if="invalidatesLinks">
                保存这项连接变更后，现有设备验收地址和渠道订阅会被撤销。请在重新同步后为设备分配新地址。
            </p>
            <p
                class="span"
                role="status"
                v-else-if="
                    device &&
                    device.groupName &&
                    device.groupName !== form.groupName
                "
            >
                离开原设备组后，按原组分配的渠道订阅会失效。
            </p>
            <p class="span" role="status" v-if="device">
                重新保存此设备将撤销成员的清单与命令行权限。如需继续使用，请在「系统管理
                → 成员授权」重新授权。
            </p>
            <button :disabled="saving">
                {{ saving ? "保存中…" : "保存设备" }}
            </button>
            <p role="alert" class="error span" v-if="error">{{ error }}</p>
        </form>
    </AdminFormDialog>
</template>
<style scoped>
.device-fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 230px), 1fr));
    gap: 16px;
    align-items: end;
}
.device-fields label {
    min-width: 0;
}
.span {
    grid-column: 1/-1;
    margin: 0;
    line-height: 1.6;
}
.enabled {
    display: flex;
    align-items: center;
    align-self: center;
    gap: 8px;
}
.enabled input {
    width: 16px;
    height: 16px;
    margin: 0;
}
</style>
