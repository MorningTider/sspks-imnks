<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import type { AdminArtifact } from "../api/adminPackages";
import {
    approveTrustedImport,
    readTrustedImport,
    revokeTrustedImport,
    verifyTrustedImport,
    type ImportTarget,
    type TrustedImport,
} from "../api/trustedImport";
import { confirmAdmin } from "../utils/adminConfirmation";
import { confirmationMatches } from "../utils/signing";
import { usePolling, useRefreshInterval } from "../utils/useRefreshInterval";
import RefreshInterval from "./RefreshInterval.vue";
import TrustedImportReview from "./TrustedImportReview.vue";

const props = defineProps<{ artifact: AdminArtifact; disabled?: boolean }>();
const emit = defineEmits<{ pending: [busy: boolean]; changed: [] }>();
const data = ref<TrustedImport>();
const current = computed(() => data.value?.current);
const previous = computed(
    () =>
        data.value?.history.filter((item) => item.id !== current.value?.id) ??
        [],
);
const open = ref(false);
const busy = ref(false);
const error = ref("");
const source = ref("");
const digest = ref("");
const target = ref<ImportTarget>();
const interval = useRefreshInterval("trusted-import", 5);
const running = computed(() => current.value?.status === "RUNNING");
const eligible = computed(() => data.value?.enabled && data.value.eligible);
const canApply = computed(
    () =>
        eligible.value &&
        (!current.value ||
            ["FAILED", "REVOKED", "STALE"].includes(current.value.status)),
);
const canApprove = computed(
    () =>
        eligible.value &&
        current.value?.status === "VERIFIED" &&
        confirmationMatches(props.artifact.sha256, current.value.sha256),
);
const hasGrant = computed(
    () =>
        current.value?.status === "APPROVED" ||
        (current.value?.status === "STALE" &&
            current.value.reviewer &&
            !current.value.revokedBy),
);
const canRevoke = computed(
    () => hasGrant.value && props.artifact.state !== "PUBLISHED",
);
const disabled = computed(() => busy.value || props.disabled);
const sourceError = computed(() => {
    const url = source.value.trim();
    if (!url) return "";
    if (url.length > 1024) return "来源地址最多 1024 个字符。";
    if (
        /^https:\/\/[^/@]+(?:\/|$)/i.test(url) &&
        !/[?#\\\s]/.test(url) &&
        URL.canParse(url) &&
        new URL(url).port !== "0"
    )
        return "";
    return "请输入公开 HTTPS 来源，不含账号、密码、查询参数或片段。";
});
const digestError = computed(() => {
    const value = digest.value.trim();
    if (!value) return "";
    if (!/^[a-f0-9]{64}$/i.test(value))
        return "SHA-256 应为 64 位十六进制字符。";
    return confirmationMatches(props.artifact.sha256, value)
        ? ""
        : "与安装包摘要不一致，请核对来源文件。";
});
const canSubmit = computed(
    () =>
        !!(
            canApply.value &&
            target.value &&
            source.value.trim() &&
            !sourceError.value &&
            digest.value.trim() &&
            !digestError.value
        ),
);
const identity = computed(() =>
    [
        props.artifact.package_id,
        props.artifact.version,
        props.artifact.arch,
    ].join(" · "),
);
const targetLabel = (item: ImportTarget) =>
    [item.model, item.arch, "DSM " + item.firmware].join(" · ");

let disposed = false;
let lastApproved: boolean | undefined;
onBeforeUnmount(() => {
    disposed = true;
});
usePolling(
    computed(() => (open.value && running.value ? interval.value : 0)),
    refresh,
);

function toggle(event: Event) {
    open.value = (event.currentTarget as HTMLDetailsElement).open;
    if (open.value) void refresh();
}

async function run(action: () => Promise<TrustedImport>, write = false) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    if (write) emit("pending", true);
    try {
        const next = await action();
        if (disposed) return;
        data.value = next;
        const selected = target.value;
        if (selected)
            target.value = next.targets.find(
                (t) =>
                    t.model === selected.model &&
                    t.arch === selected.arch &&
                    t.firmware === selected.firmware,
            );
        const approved = next.current?.status === "APPROVED";
        if (lastApproved !== undefined && lastApproved !== approved)
            emit("changed");
        lastApproved = approved;
    } catch (e) {
        data.value = undefined;
        error.value = e instanceof Error ? e.message : "无法核对可信导入状态";
    } finally {
        busy.value = false;
        if (write) emit("pending", false);
    }
}

function refresh() {
    return run(() => readTrustedImport(props.artifact.id));
}

async function verify() {
    if (disabled.value || !canSubmit.value || !target.value) return;
    const selected = target.value;
    const url = source.value.trim();
    const sha256 = digest.value.trim().toLowerCase();
    const ok = await confirmAdmin({
        title: "提交隔离核验",
        message:
            identity.value +
            "。核对 " +
            url +
            " 提供的 SHA-256 " +
            sha256 +
            "，目标为 " +
            targetLabel(selected) +
            "。本次不会操作 NAS、签发或发布套件。",
        confirmLabel: "确认核验",
    });
    if (
        !ok ||
        disposed ||
        disabled.value ||
        !canSubmit.value ||
        selected !== target.value
    )
        return;
    await run(
        () => verifyTrustedImport(props.artifact.id, url, sha256, selected),
        true,
    );
    if (data.value) {
        source.value = digest.value = "";
        target.value = undefined;
    }
}

async function approve() {
    const item = current.value;
    if (disabled.value || !canApprove.value || !item) return;
    const ok = await confirmAdmin({
        title: "批准可信导入",
        message:
            identity.value +
            "。请确认已核对 " +
            item.source +
            "、SHA-256 " +
            item.sha256 +
            " 和 " +
            targetLabel(item) +
            " 的核验结果。批准仅授予该文件按常规流程申请签发和审批的资格，保留手动上传来源。",
        confirmLabel: "确认批准",
    });
    if (
        ok &&
        !disposed &&
        !disabled.value &&
        canApprove.value &&
        item === current.value
    )
        await run(() => approveTrustedImport(props.artifact.id, item.id), true);
}

async function revoke() {
    const item = current.value;
    if (disabled.value || !canRevoke.value || !item) return;
    const ok = await confirmAdmin({
        title: "撤销可信导入授权",
        message:
            identity.value +
            "。撤销后该文件无法再凭本次授权申请签发、审批或发布。原始文件和核验记录保留。",
        confirmLabel: "确认撤销",
    });
    if (
        ok &&
        !disposed &&
        !disabled.value &&
        canRevoke.value &&
        item === current.value
    )
        await run(() => revokeTrustedImport(props.artifact.id, item.id), true);
}
</script>

<template>
    <details class="version-section trusted-import" @toggle="toggle">
        <summary>可信导入</summary>
        <div class="actions">
            <RefreshInterval
                v-if="running"
                v-model="interval"
                label="刷新核验状态"
            />
            <button
                type="button"
                class="secondary"
                :disabled="disabled"
                @click="refresh"
            >
                刷新状态
            </button>
        </div>
        <p v-if="busy" role="status">正在核对可信导入状态…</p>
        <p v-if="error" class="error" role="alert">
            {{ error }} 请刷新状态后再操作。
        </p>
        <template v-if="data">
            <p v-if="data.reason">{{ data.reason }}</p>
            <p v-else-if="!data.enabled">
                逐包审核已关闭。管理员可在「安装包列表 →
                安装包来源策略」检查设置。
            </p>
            <TrustedImportReview v-if="current" :review="current" />
            <p v-if="running">
                隔离核验不会在 NAS 上安装套件。关闭本页后，核验仍会继续。
            </p>
            <template v-if="canApply">
                <p v-if="!data.targets.length">
                    暂无可用的 DSM 目标。请核对目标配置后刷新状态。
                </p>
                <form v-else @submit.prevent="verify">
                    <p>
                        请从可信发布方单独取得文件摘要。平台只记录来源地址，不会访问该地址。平台会核验文件、目标兼容性和运行依赖，人工批准前仍受来源限制。
                    </p>
                    <label
                        >可信来源（HTTPS）
                        <input
                            v-model="source"
                            type="url"
                            required
                            autocomplete="off"
                            placeholder="发布方的公开下载页或校验清单"
                            :disabled="disabled"
                        />
                    </label>
                    <span v-if="sourceError" class="error" role="alert">{{
                        sourceError
                    }}</span>
                    <label
                        >独立取得的 SHA-256
                        <input
                            v-model="digest"
                            required
                            autocomplete="off"
                            spellcheck="false"
                            placeholder="请勿抄录平台显示的摘要"
                            :disabled="disabled"
                        />
                    </label>
                    <span v-if="digestError" class="error" role="alert">{{
                        digestError
                    }}</span>
                    <label
                        >核验目标
                        <select v-model="target" required :disabled="disabled">
                            <option disabled :value="undefined">
                                请选择机型、架构和 DSM 版本
                            </option>
                            <option
                                v-for="item in data.targets"
                                :key="targetLabel(item)"
                                :value="item"
                            >
                                {{ targetLabel(item) }}
                            </option>
                        </select>
                    </label>
                    <button type="submit" :disabled="disabled || !canSubmit">
                        提交隔离核验
                    </button>
                </form>
            </template>
            <template v-if="current?.status === 'VERIFIED'">
                <p
                    v-if="!confirmationMatches(artifact.sha256, current.sha256)"
                    class="error"
                    role="alert"
                >
                    核验记录与当前文件的摘要不一致，不能授权。
                </p>
                <template v-else-if="canApprove">
                    <p>
                        请核对来源、摘要和检查结果。批准后仍须按当前策略完成签发和发布审批。
                    </p>
                    <button type="button" :disabled="disabled" @click="approve">
                        批准可信导入
                    </button>
                </template>
            </template>
            <template v-if="hasGrant">
                <p v-if="data.enabled && current?.status === 'APPROVED'">
                    授权只适用于此文件，不能用于流水线复用。若已启用独立签名，请先核验文件并签发，再按常规流程审批和发布。
                </p>
                <p v-if="artifact.state === 'PUBLISHED'">
                    请先下架此版本，再撤销授权。
                </p>
                <button
                    v-else
                    type="button"
                    class="secondary danger-action"
                    :disabled="disabled"
                    @click="revoke"
                >
                    撤销授权
                </button>
            </template>
            <details v-if="previous.length">
                <summary>历史核验记录 · {{ previous.length }}</summary>
                <TrustedImportReview
                    v-for="item in previous"
                    :key="item.id"
                    :review="item"
                />
            </details>
        </template>
    </details>
</template>

<style scoped>
.trusted-import {
    min-width: 0;
    background: #f8fbfb;
    line-height: 1.55;
    overflow-wrap: anywhere;
}
summary {
    color: #175854;
    cursor: pointer;
    font-weight: 650;
}
form,
label {
    display: grid;
    gap: 8px;
    min-width: 0;
    grid-template-columns: minmax(0, 1fr);
}
form {
    gap: 12px;
}
form button {
    justify-self: start;
}
.actions {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    justify-content: space-between;
    gap: 10px;
    margin-top: 10px;
}
details details {
    margin-top: 16px;
}
p {
    margin: 10px 0;
}
</style>
