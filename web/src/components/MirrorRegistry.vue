<script setup lang="ts">
import { computed, ref } from "vue";
import type { Limits, MirrorRegistration } from "../api/automation";
import { request } from "../api/request";
import { confirmAdmin } from "../utils/adminConfirmation";
const props = defineProps<{ limits: Limits }>();
const emit = defineEmits<{ updated: [value: Limits] }>();
const origin = ref("");
const clearToken = ref(false);
const token = ref("");
const notice = ref("");
const error = ref("");
const busy = ref(false);
const entries = computed(() => props.limits.managed);
const existing = computed(() =>
    entries.value.find((row) => row.origin === origin.value),
);
const probes = computed(() =>
    Array.from(
        new Set([
            ...props.limits.registries,
            ...props.limits.mirrors.map((m) => m.origin),
            ...(props.limits.allowManaged
                ? entries.value.map((m) => m.origin)
                : []),
        ]),
    ),
);
const testOrigin = ref("");
async function act(
    action: "save" | "probe" | "remove",
    row?: MirrorRegistration,
) {
    if (busy.value) return;
    const address =
        action === "probe" ? testOrigin.value : (row?.origin ?? origin.value);
    if (!address) return;
    busy.value = true;
    error.value = notice.value = "";
    try {
        if (
            action !== "probe" &&
            !(await confirmAdmin({
                title: action === "remove" ? "移除镜像" : "确认镜像授权",
                message:
                    address +
                    " · " +
                    (action === "remove"
                        ? "移除目标及其凭证。"
                        : token.value
                          ? "向该地址发起请求时使用新令牌。"
                          : clearToken.value
                            ? "清除已有令牌，改用匿名访问。"
                            : row?.authenticated
                              ? "沿用已有令牌。"
                              : "使用匿名访问。"),
                confirmLabel: action === "remove" ? "确认移除" : "保存镜像",
            }))
        )
            return;
        const status = await request<number>(
            "/api/admin/platform/settings/mirrors" +
                (action === "save" ? "" : "/" + action),
            {
                method: action === "save" ? "PUT" : "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    origin: address,
                    version: row?.version,
                    clearToken: action === "save" && clearToken.value,
                    token: action === "save" ? token.value || null : undefined,
                }),
            },
        );
        if (action === "probe") {
            notice.value =
                address +
                " · HEAD / 返回 HTTP " +
                status +
                "。未跟随跳转，具体文件仍需通过下载和摘要校验。";
            return;
        }
        origin.value = "";
        token.value = "";
        clearToken.value = false;
        testOrigin.value = action === "save" ? address : "";
        const updated = await request<Limits>(
            "/api/admin/platform/settings/limits",
        );
        if (updated) emit("updated", updated);
        notice.value =
            action === "save"
                ? "已登记。请在来源规则选择此目标并保存策略。"
                : "已移除镜像。";
    } catch (e) {
        error.value = e instanceof Error ? e.message : "镜像操作失败";
    } finally {
        busy.value = false;
    }
}
function edit(row: MirrorRegistration) {
    origin.value = row.origin;
    token.value = "";
    clearToken.value = false;
}
</script>
<template>
    <section>
        <h3>锁文件镜像</h3>
        <p>仅用于带有摘要的依赖。镜像授权单独保存，策略回滚不会恢复令牌。</p>
        <div v-for="row in entries" :key="row.origin" class="entry">
            <span
                >{{ row.origin }} ·
                {{ row.authenticated ? "已绑定令牌" : "匿名" }}</span
            >
            <button
                type="button"
                v-if="limits.allowManaged"
                :disabled="busy"
                @click="edit(row)"
            >
                更新凭证
            </button>
            <button type="button" :disabled="busy" @click="act('remove', row)">
                移除
            </button>
        </div>
        <div class="entry" v-if="limits.allowManaged">
            <label
                >公网 HTTPS 源站<input
                    v-model.trim="origin"
                    placeholder="https://mirror.example.org"
                    maxlength="255"
                    autocomplete="off"
                    @input="
                        token = '';
                        clearToken = false;
                    "
            /></label>
            <label v-if="limits.canEncrypt"
                >访问令牌<input
                    v-model.trim="token"
                    type="password"
                    autocomplete="new-password"
                    maxlength="2048"
                    :disabled="clearToken"
                    :placeholder="
                        existing?.authenticated
                            ? '留空保留原令牌'
                            : '留空使用匿名访问'
                    "
            /></label>
            <span v-else>未配置主密钥，只能登记匿名镜像。</span>
            <label v-if="existing?.authenticated">
                <input
                    type="checkbox"
                    v-model="clearToken"
                    @change="token = ''"
                />清除已有令牌
            </label>
            <button
                type="button"
                :disabled="busy || !origin"
                @click="act('save', existing)"
            >
                {{ existing ? "更新镜像" : "登记镜像" }}
            </button>
        </div>
        <p v-else>部署端已指定白名单或代理，镜像范围由部署端维护。</p>
        <div class="entry">
            <label
                >连接测试<select v-model="testOrigin">
                    <option value="">选择已登记的目标</option>
                    <option v-for="item in probes" :key="item" :value="item">
                        {{ item }}
                    </option>
                </select></label
            >
            <button
                type="button"
                :disabled="busy || !testOrigin"
                @click="act('probe')"
            >
                测试连接
            </button>
        </div>
        <p v-if="notice" role="status">{{ notice }}</p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
    </section>
</template>
<style scoped>
section {
    background: #f4f9f9;
    border-radius: 8px;
    padding: 14px;
    margin-block: 12px;
}
.entry {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 10px;
    margin-block: 12px;
}
.entry label,
.entry span {
    display: grid;
    gap: 6px;
    min-width: 0;
    flex: 1 1 190px;
}
.entry input,
.entry select {
    min-width: 0;
    width: 100%;
}
.entry label:has(select) {
    max-width: 26rem;
}
.entry label:has(input[type="checkbox"]) {
    display: flex;
    align-items: center;
    min-height: var(--admin-control-height);
}
.entry input[type="checkbox"] {
    width: auto;
}
p {
    font-size: 14px;
    line-height: 1.6;
}
</style>
