<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    signatureRecord,
    verifyArtifact,
    signArtifact,
    exportProof,
    type ArtifactSignature,
} from "../api/signing";
import {
    checkRecord,
    signatureStates,
    certificateStates,
    integrityStates,
    canIssue,
    canExport,
    proofText,
    confirmationMatches,
    downloadSigningFile,
} from "../utils/signing";
import { confirmAdmin } from "../utils/adminConfirmation";
import PlatformDateTime from "./PlatformDateTime.vue";

const props = defineProps<{ artifactId: string; sha256: string }>();
const emit = defineEmits<{ changed: []; pending: [value: boolean] }>();
const current = ref<ArtifactSignature>();
const checked = ref(false);
const digest = ref("");
const error = ref("");
const busy = ref("");
const notice = ref("");
const issue = computed(
    () => checked.value && current.value && canIssue(current.value),
);
const ready = computed(
    () => issue.value && confirmationMatches(props.sha256, digest.value),
);
const proof = computed(
    () => checked.value && current.value && canExport(current.value),
);

async function run(label: string, action: () => Promise<void>) {
    if (busy.value) return;
    error.value = notice.value = "";
    busy.value = label;
    emit("pending", true);
    try {
        await action();
    } catch (e) {
        checked.value = false;
        digest.value = "";
        error.value =
            e instanceof Error ? e.message : "操作失败，请重新核验文件。";
    } finally {
        busy.value = "";
        emit("pending", false);
    }
}
function inspect(verify = false) {
    return run(
        verify ? "正在读取 SPK 文件并核验签名…" : "正在读取签名记录…",
        async () => {
            checked.value = false;
            digest.value = "";
            current.value = undefined;
            const record = verify
                ? await verifyArtifact(props.artifactId)
                : await signatureRecord(props.artifactId);
            current.value = checkRecord(record, props.artifactId, props.sha256);
            checked.value = verify;
        },
    );
}
function sign() {
    const record = current.value;
    if (!record || !ready.value || !record.activeCertificateId) return;
    const target = record.activeCertificateId;
    return run("等待确认并签发独立签名…", async () => {
        if (
            !(await confirmAdmin({
                title: "签发独立签名",
                message:
                    "确认已从可信来源独立核对 " +
                    record.packageId +
                    " " +
                    record.version +
                    "（" +
                    record.arch +
                    "）的 SHA-256 " +
                    record.sha256 +
                    "。将使用指纹 " +
                    record.activeFingerprint +
                    " 的证书签发，替换现有签名记录。此操作不修改 SPK，也不代表审批通过。",
                confirmLabel: "确认签发",
            }))
        )
            return;
        const next = checkRecord(
            await signArtifact(record.artifactId, target, record.sha256),
            record.artifactId,
            props.sha256,
        );
        if (
            next.certificateId !== target ||
            next.fingerprint !== record.activeFingerprint ||
            !canExport(next)
        )
            throw new Error("无法确认签发结果，请重新核验。");
        current.value = next;
        digest.value = "";
        notice.value = "已签发。SPK 文件与摘要未改动。";
        emit("changed");
    });
}
function download() {
    const record = current.value;
    if (!record || !proof.value) return;
    return run("正在读取独立证明…", async () => {
        const file = await exportProof(record.artifactId);
        downloadSigningFile(
            proofText(record, file),
            "sspks-" + record.sha256 + ".proof.json",
        );
    });
}
onMounted(() => inspect());
</script>
<template>
    <section class="signatures">
        <div class="section-head">
            <h3>平台独立签名</h3>
            <button
                type="button"
                class="secondary"
                :disabled="!!busy"
                @click="inspect(true)"
            >
                核验文件与签名
            </button>
        </div>
        <p v-if="busy" role="status">{{ busy }}</p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-if="notice" role="status" class="success">{{ notice }}</p>
        <template v-if="current">
            <div class="summary">
                <strong :class="{ valid: proof }">{{
                    signatureStates[current.status]
                }}</strong>
                <span>{{
                    checked
                        ? integrityStates[current.integrity]
                        : "尚未核验文件"
                }}</span>
                <span v-if="current.certificateStatus"
                    >证书{{
                        certificateStates[current.certificateStatus]
                    }}</span
                >
            </div>
            <p v-if="!current.enabled">
                平台尚未启用签名。管理员可到「套件发布 → 套件签名」配置。
            </p>
            <p v-if="current.sourceBlocked" class="error">
                当前来源策略不允许直接补签。开启受限草稿上传不会改变历史包的来源。手动上传的草稿可在「安装包列表
                → 查看版本 →
                版本详情」查看可信导入资格。缺少首次入库凭据的历史草稿须保留手动标记且未关联构建任务，否则请通过允许的流水线构建新版本。
            </p>
            <p v-if="current.message">{{ current.message }}</p>
            <p>
                库内 SHA-256 <code>{{ current.sha256 }}</code>
            </p>
            <template v-if="current.fingerprint">
                <p>
                    证书指纹 <code>{{ current.fingerprint }}</code>
                </p>
                <p>
                    签发人 {{ current.signer || "—" }} ·
                    <PlatformDateTime :value="current.signedAt" />
                </p>
            </template>
            <p
                v-if="
                    current.integrity === 'MISMATCH' ||
                    current.status === 'INVALID'
                "
                role="alert"
                class="error"
            >
                文件或签名异常，禁止直接重签。请核对原始产物与流水线记录，必要时重新构建。
            </p>
            <p
                v-else-if="
                    current.enabled &&
                    (current.status === 'UNSIGNED' ||
                        current.status === 'REVOKED')
                "
            >
                此包不能下载、供源、验收、审批或发布。请先核对来源，并核验实际文件。{{
                    !current.sourceBlocked && !current.canSign
                        ? "当前无法签发，请检查平台签名配置。"
                        : ""
                }}
            </p>
            <form v-if="issue" @submit.prevent="sign">
                <h4>
                    {{
                        current.status === "VALID"
                            ? "使用新证书换签"
                            : "核对来源后签发"
                    }}
                </h4>
                <p>
                    在用证书指纹 <code>{{ current.activeFingerprint }}</code>
                </p>
                <p>签发时会重新核对文件与来源策略。</p>
                <label
                    >已核对的 SHA-256
                    <input
                        v-model.trim="digest"
                        autocomplete="off"
                        spellcheck="false"
                        required
                        :disabled="!!busy"
                        placeholder="输入可信来源提供的 64 位十六进制摘要"
                    />
                </label>
                <p v-if="digest && !ready" role="alert" class="error">
                    摘要与当前文件不一致，请核对可信来源。
                </p>
                <button :disabled="!!busy || !ready" type="submit">
                    签发独立签名
                </button>
            </form>
            <template v-if="proof">
                <button
                    type="button"
                    class="secondary"
                    :disabled="!!busy"
                    @click="download"
                >
                    导出独立证明
                </button>
                <p>
                    JSON
                    包含签名清单、签名、证书及公钥。离线验签时，请另行核对可信指纹与撤销状态。
                </p>
            </template>
            <small
                >独立签名保留原始 SPK 与上游签名，DSM
                仍按第三方套件提示。</small
            >
        </template>
    </section>
</template>
<style scoped>
.signatures {
    margin: 14px 0;
    padding: 16px;
    min-width: 0;
    border: 1px solid #d3e4e4;
    border-radius: 10px;
    overflow-wrap: anywhere;
}
.signatures :is(h3, h4, p) {
    margin: 8px 0;
}
.signatures code {
    white-space: normal;
    overflow-wrap: anywhere;
    user-select: all;
}
.summary {
    display: flex;
    align-items: center;
    gap: 12px;
    flex-wrap: wrap;
}
.summary strong {
    padding: 4px 8px;
    background: #fff1de;
    color: #864709;
    border-radius: 5px;
}
.summary strong.valid {
    background: #daf5ea;
    color: #0b654c;
}
.signatures form {
    border-block: 1px solid #d3e4e4;
    padding: 14px 0;
    margin: 12px 0;
}
.signatures label {
    display: grid;
    gap: 6px;
    min-width: 0;
    margin-bottom: 10px;
}
.signatures input {
    min-width: 0;
    width: 100%;
}
.signatures small {
    display: block;
    margin-top: 10px;
    color: #576e7b;
}
</style>
