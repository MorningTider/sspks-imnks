<script setup lang="ts">
import { computed, nextTick, ref, watch } from "vue";
import { saveDevice, type Device, type DeviceSettings } from "../api/devices";
import AdminFormDialog from "./AdminFormDialog.vue";
const props = defineProps<{ device?: Device }>();
const open = defineModel<boolean>({ required: true });
const emit = defineEmits<{ saved: [device: Device] }>();
const saving = ref(false);
const error = ref("");
const errorBox = ref<HTMLElement>();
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
const enteringKey = computed(
    () => mode.value === "change" && form.value.authType === "PRIVATE_KEY",
);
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
        const message = e instanceof Error ? e.message : "请稍后重试。";
        error.value = message.includes("SPK_DEVICE_MASTER_KEY")
            ? "平台无法加密 SSH 凭证。请管理员核对服务端 SPK_DEVICE_MASTER_KEY，重启服务后再保存。"
            : message;
        await nextTick();
        errorBox.value?.focus();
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
            <fieldset :disabled="saving">
                <legend>设备信息</legend>
                <div class="field-grid">
                    <label class="tablet-full">
                        设备名称
                        <input
                            required
                            v-model.trim="form.name"
                            maxlength="100"
                            autofocus
                        />
                    </label>
                    <label>
                        环境
                        <select v-model="form.environment">
                            <option value="PRODUCTION">生产 · 只读</option>
                            <option value="TEST">测试 · 只读</option>
                        </select>
                    </label>
                    <label>
                        设备组（可选）
                        <input v-model.trim="form.groupName" maxlength="100" />
                    </label>
                    <label class="half">
                        主机地址
                        <input
                            required
                            v-model.trim="form.host"
                            placeholder="IP 或域名，不含端口"
                            spellcheck="false"
                        />
                    </label>
                    <label class="half">
                        备用地址（可选）
                        <input
                            v-model.trim="form.fallbackHost"
                            placeholder="同一台设备的另一地址"
                            spellcheck="false"
                        />
                    </label>
                </div>
            </fieldset>

            <fieldset :disabled="saving">
                <legend>
                    <label class="check" v-if="!device?.credentialConfigured">
                        <input
                            type="checkbox"
                            v-model="configureSsh"
                            :disabled="saving"
                            @change="resetCredential"
                        />
                        配置 SSH 连接
                    </label>
                    <template v-else>SSH 连接</template>
                </legend>
                <p v-if="!configureSsh" class="hint">
                    保存后，在设备详情中配对 NAS Agent 即可同步清单。
                </p>
                <div v-else class="field-grid">
                    <label>
                        SSH 账号
                        <input
                            required
                            v-model.trim="form.username"
                            maxlength="128"
                            autocomplete="off"
                            spellcheck="false"
                            @change="resetCredential"
                        />
                    </label>
                    <label>
                        SSH 端口
                        <input
                            required
                            v-model.number="form.port"
                            type="number"
                            min="1"
                            max="65535"
                        />
                    </label>
                    <label
                        :class="{
                            'tablet-full':
                                enteringKey ||
                                (device?.credentialConfigured &&
                                    mode === 'change'),
                        }"
                    >
                        认证方式
                        <select
                            v-model="form.authType"
                            @change="resetCredential"
                        >
                            <option value="PASSWORD">密码</option>
                            <option value="PRIVATE_KEY">SSH 私钥</option>
                        </select>
                    </label>
                    <label
                        v-if="device?.credentialConfigured"
                        :class="{ full: mode === 'change' }"
                    >
                        已保存凭证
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
                            <option value="clear">清除凭证</option>
                        </select>
                    </label>
                    <label
                        v-if="mode === 'change' && form.authType === 'PASSWORD'"
                        :class="{ 'tablet-full': device?.credentialConfigured }"
                    >
                        SSH 密码
                        <input
                            required
                            v-model="secret"
                            type="password"
                            autocomplete="new-password"
                        />
                    </label>
                    <label v-if="enteringKey" class="full">
                        SSH 私钥（无口令）
                        <textarea
                            required
                            rows="4"
                            v-model="secret"
                            autocomplete="off"
                            spellcheck="false"
                        ></textarea>
                    </label>
                    <label :class="{ half: enteringKey }">
                        连接超时（秒）
                        <input
                            required
                            type="number"
                            v-model.number="form.timeoutSeconds"
                            min="1"
                            max="120"
                        />
                    </label>
                    <label :class="{ half: enteringKey }">
                        SSH 补采间隔（清单未更新的分钟数，0 表示仅手动）
                        <input
                            required
                            type="number"
                            v-model.number="form.syncMinutes"
                            min="0"
                            max="10080"
                        />
                    </label>
                </div>
                <p
                    v-if="configureSsh && mode === 'clear'"
                    class="notice"
                    role="status"
                >
                    保存后将同时清除 SSH 凭证、主机信任与设备快照。
                </p>
                <p v-else-if="configureSsh && !device" class="hint">
                    保存后请核对主机指纹。只使用 NAS Agent 时，可取消勾选 SSH
                    连接。
                </p>
            </fieldset>
            <div class="notice" role="status" v-if="device">
                <p v-if="invalidatesLinks">
                    连接变更后，现有设备验收地址和渠道订阅会被撤销。重新同步后请分配新地址。
                </p>
                <p
                    v-else-if="
                        device.groupName && device.groupName !== form.groupName
                    "
                >
                    离开原设备组后，按原组分配的渠道订阅会失效。
                </p>
                <p>
                    保存后将撤销成员的清单与命令行权限。如需继续使用，请在「系统管理
                    → 成员授权」重新授权。
                </p>
            </div>
            <div
                v-if="error"
                ref="errorBox"
                role="alert"
                class="error"
                tabindex="-1"
            >
                <strong>设备未保存</strong>
                <p>{{ error }}</p>
            </div>
            <div class="device-actions">
                <label class="check">
                    <input
                        type="checkbox"
                        v-model="form.enabled"
                        :disabled="saving"
                    />
                    启用设备
                </label>
                <button type="submit" :disabled="saving">
                    {{ saving ? "保存中…" : "保存设备" }}
                </button>
            </div>
        </form>
    </AdminFormDialog>
</template>
<style scoped>
.device-fields {
    display: grid;
    gap: 18px;
    font-size: 14px;
    line-height: 1.5;
}
.device-fields fieldset {
    margin: 0;
    padding: 0;
    border: 0;
    min-width: 0;
}
.device-fields legend {
    margin-bottom: 10px;
    padding: 0;
    font-weight: 650;
    color: var(--admin-accent);
}
.field-grid {
    display: grid;
    grid-template-columns: repeat(6, minmax(0, 1fr));
    gap: 12px 16px;
    align-items: end;
}
.field-grid label {
    grid-column: span 2;
    display: grid;
    gap: 5px;
    min-width: 0;
}
.field-grid .half {
    grid-column: span 3;
}
.field-grid .full {
    grid-column: 1/-1;
}
.device-fields p {
    margin: 0;
}
.device-fields .hint {
    color: #526977;
    font-size: 13px;
}
.field-grid + .hint,
.field-grid + .notice {
    margin-top: 9px;
}
.notice,
.device-fields .error {
    min-width: 0;
    padding: 10px 12px;
    font-size: 13px;
    border-radius: 7px;
    overflow-wrap: anywhere;
}
.notice {
    background: #fff7e7;
    color: #82510d;
}
.device-actions,
.check {
    display: flex;
    align-items: center;
    gap: 8px;
}
.device-actions {
    border-top: 1px solid var(--admin-border);
    padding-top: 16px;
    justify-content: space-between;
}
.check input {
    width: 16px;
    height: 16px;
    margin: 0;
}
@media (max-width: 675px) {
    .field-grid label {
        grid-column: span 3;
    }
    .field-grid .tablet-full,
    .field-grid .full {
        grid-column: 1/-1;
    }
}
@media (max-width: 480px) {
    .field-grid {
        display: flex;
        flex-direction: column;
        align-items: stretch;
    }
}
</style>
