<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    signingOverview,
    initializeSigning,
    rotateCertificate,
    revokeCertificate,
    exportCertificate,
    type SigningCertificate,
    type SigningOverview,
} from "../api/signing";
import {
    certificateStates,
    certificateText,
    downloadSigningFile,
} from "../utils/signing";
import { confirmAdmin } from "../utils/adminConfirmation";
import PlatformDateTime from "../components/PlatformDateTime.vue";
import SigningArtifactList from "../components/SigningArtifactList.vue";

const data = ref<SigningOverview>();
const active = computed(() =>
    data.value?.certificates.find(
        (cert) =>
            cert.id === data.value?.activeCertificateId &&
            cert.status === "ACTIVE",
    ),
);
const ready = computed(
    () => data.value?.masterKeyConfigured && data.value?.keytoolAvailable,
);
const understood = ref(false);
const revoking = ref("");
const reason = ref("");
const busy = ref("");
const error = ref("");
const notice = ref("");
const revision = ref(0);
const now = ref(Date.now());
function resetRevoke() {
    revoking.value = "";
    reason.value = "";
}
function editRevoke(cert: SigningCertificate) {
    resetRevoke();
    revoking.value = cert.id;
}
function apply(result: SigningOverview) {
    data.value = result;
    now.value = Date.now();
    revision.value++;
    understood.value = false;
    resetRevoke();
}
async function run(label: string, action: () => Promise<void>) {
    if (busy.value) return;
    notice.value = error.value = "";
    busy.value = label;
    try {
        await action();
    } catch (e) {
        error.value =
            e instanceof Error ? e.message : "无法确认操作结果，请刷新。";
    } finally {
        busy.value = "";
    }
}
function refresh() {
    return run("正在读取证书和签名统计…", async () =>
        apply(await signingOverview()),
    );
}
function initialize() {
    const status = data.value;
    if (!status || status.enabled || !ready.value || !understood.value) return;
    return run("正在启用独立签名…", async () => {
        if (
            !(await confirmAdmin({
                title: "启用独立签名",
                message:
                    "此操作无法关闭。当前有 " +
                    status.unsignedCount +
                    " 个未签名制品。启用后，未签名、无效或证书已撤销的包将停止供源，并禁止下载、审批、发布和验收。未签名历史包须逐个核验后签发。",
                confirmLabel: "确认启用",
            }))
        )
            return;
        apply(await initializeSigning());
        notice.value =
            "已启用独立签名。请另存证书指纹，并逐个处理未签名历史包。";
    });
}
function rotate() {
    const cert = active.value;
    if (!data.value?.enabled || !cert || !ready.value) return;
    return run("正在轮换证书…", async () => {
        if (
            !(await confirmAdmin({
                title: "轮换签名证书",
                message:
                    "指纹 " +
                    cert.fingerprint +
                    " 的证书将退役，后续签发使用新证书。退役证书仍可验证旧签名。请同步新的可信指纹。",
                confirmLabel: "确认轮换",
            }))
        )
            return;
        apply(await rotateCertificate(cert.id));
        notice.value = "已轮换证书。退役证书仍可验证旧签名。";
    });
}
function revoke(cert: SigningCertificate) {
    const text = reason.value.trim();
    if (
        cert.status !== "RETIRED" ||
        cert.id !== revoking.value ||
        !text ||
        text.length > 200
    )
        return;
    return run("正在撤销证书…", async () => {
        if (
            !(await confirmAdmin({
                title: "撤销退役证书",
                message:
                    "撤销指纹 " +
                    cert.fingerprint +
                    " 的证书不可恢复。该证书关联 " +
                    cert.signedCount +
                    " 条签名记录，受影响的包将停止供源、下载、审批、发布与验收。请先为仍需使用的可信文件换签。",
                confirmLabel: "确认撤销",
            }))
        )
            return;
        apply(await revokeCertificate(cert.id, text));
        notice.value = "已撤销证书。请核对受影响的制品。";
    });
}
function download(cert: SigningCertificate, kind: "certificate" | "key") {
    return run("正在导出公开信息…", async () => {
        const file = await exportCertificate(cert.id);
        downloadSigningFile(
            certificateText(cert, file, kind),
            "sspks-" +
                cert.fingerprint +
                (kind === "key" ? ".pub.pem" : ".crt.pem"),
        );
    });
}
onMounted(refresh);
</script>
<template>
    <div class="signing">
        <section class="card">
            <div class="section-head">
                <h2>
                    平台独立签名
                    <span v-if="data" :class="{ active: data.enabled }">{{
                        data.enabled ? "已启用" : "未启用"
                    }}</span>
                </h2>
                <button
                    type="button"
                    class="secondary"
                    :disabled="!!busy"
                    @click="refresh"
                >
                    刷新证书与记录
                </button>
            </div>
            <p>
                对最终 SPK
                的摘要和制品信息签发独立证明，保留文件原始字节和上游签名。DSM
                仍会提示第三方套件。
            </p>
            <p v-if="busy" role="status">{{ busy }}</p>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <p v-if="notice" role="status" class="success">{{ notice }}</p>
            <template v-if="data">
                <dl class="metrics">
                    <div>
                        <dt>未签名</dt>
                        <dd>{{ data.unsignedCount }}</dd>
                    </div>
                    <div>
                        <dt>签名有效</dt>
                        <dd>{{ data.validCount }}</dd>
                    </div>
                    <div>
                        <dt>签名无效</dt>
                        <dd>{{ data.invalidCount }}</dd>
                    </div>
                    <div>
                        <dt>证书已撤销</dt>
                        <dd>{{ data.revokedCount }}</dd>
                    </div>
                </dl>
                <p v-if="!data.masterKeyConfigured" class="error">
                    请先在服务端配置独立的 SPK_SIGNING_MASTER_KEY，值为 64
                    个十六进制字符。请将该密钥与数据库备份分开保管，勿填入工作台。
                </p>
                <p v-if="!data.keytoolAvailable" class="error">
                    服务端无法使用 keytool，暂时不能生成或轮换证书。
                </p>
                <div v-if="!data.enabled" class="warning">
                    <h3>启用前请核对历史包</h3>
                    <p>
                        开启后，新入库的 SPK
                        将自动签发。未签名、签名无效或证书已撤销的包将停止供源，也不能下载、验收、审批或发布。历史包不会自动补签。
                    </p>
                    <p>
                        请先从可信来源另存历史包的
                        SHA-256，安排维护时间。启用后在下方筛选「未签名」，逐条核验文件与来源，再签发独立签名。
                    </p>
                    <label class="choice"
                        ><input
                            type="checkbox"
                            v-model="understood"
                            :disabled="!ready || !!busy"
                        />我已了解历史包将停止供源，启用后无法关闭</label
                    >
                    <button
                        type="button"
                        :disabled="!!busy || !ready || !understood"
                        @click="initialize"
                    >
                        启用独立签名
                    </button>
                </div>
                <template v-else>
                    <p v-if="!active" class="error">
                        缺少在用证书，请检查服务端配置。
                    </p>
                    <p v-if="active && active.expiresAt <= now" class="error">
                        在用证书已过期。请轮换后继续签发，历史签名仍可核验。
                    </p>
                    <p
                        v-if="
                            data.unsignedCount ||
                            data.invalidCount ||
                            data.revokedCount
                        "
                        class="warning"
                    >
                        未签名、签名无效或证书已撤销的包不能供源、下载、验收、审批或发布。请到下方逐条核验，无法确认来源的包应通过流水线重新构建。
                    </p>
                    <p v-else>
                        新入库的 SPK
                        自动签发，签名状态与实际文件可在下方逐条核验。
                    </p>
                </template>
            </template>
        </section>
        <section class="card" v-if="data?.certificates.length">
            <div class="section-head">
                <h2>签名证书</h2>
                <button
                    v-if="active"
                    type="button"
                    class="secondary"
                    :disabled="!!busy || !ready"
                    @click="rotate"
                >
                    轮换证书
                </button>
            </div>
            <p>
                轮换后旧证书可继续验签。若要撤销，请先核查关联制品。只导出公开证书和公钥，私钥不离开服务端。
            </p>
            <article v-for="cert in data.certificates" :key="cert.id">
                <h3>
                    {{ certificateStates[cert.status] }} · {{ cert.subject }}
                </h3>
                <p>
                    SHA-256 指纹 <code>{{ cert.fingerprint }}</code>
                </p>
                <p>
                    {{ cert.creator }} 创建于
                    <PlatformDateTime :value="cert.createdAt" /> · 到期
                    <PlatformDateTime :value="cert.expiresAt" /> · 关联签名
                    {{ cert.signedCount }} 条
                </p>
                <p v-if="cert.retiredAt">
                    退役于 <PlatformDateTime :value="cert.retiredAt" />
                </p>
                <p v-if="cert.revokedAt">
                    {{ cert.revokedBy }} 撤销于
                    <PlatformDateTime :value="cert.revokedAt" /> ·
                    {{ cert.reason }}
                </p>
                <div class="row-actions">
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!!busy"
                        @click="download(cert, 'certificate')"
                    >
                        导出证书
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!!busy"
                        @click="download(cert, 'key')"
                    >
                        导出公钥
                    </button>
                    <button
                        v-if="cert.status === 'RETIRED' && revoking !== cert.id"
                        type="button"
                        class="secondary danger"
                        :disabled="!!busy"
                        @click="editRevoke(cert)"
                    >
                        撤销证书
                    </button>
                </div>
                <form
                    v-if="revoking === cert.id"
                    @submit.prevent="revoke(cert)"
                    class="warning"
                >
                    <label
                        >撤销原因<input
                            v-model.trim="reason"
                            required
                            maxlength="200"
                            :disabled="!!busy"
                            placeholder="请勿填写密码或密钥"
                    /></label>
                    <div class="row-actions">
                        <button
                            type="submit"
                            class="danger"
                            :disabled="!!busy || !reason.trim()"
                        >
                            核对撤销影响
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            :disabled="!!busy"
                            @click="resetRevoke"
                        >
                            取消
                        </button>
                    </div>
                </form>
            </article>
        </section>
        <SigningArtifactList
            v-if="data"
            :refresh-key="revision"
            @changed="refresh"
        />
    </div>
</template>
<style scoped>
.signing {
    min-width: 0;
    overflow-wrap: anywhere;
}
.signing .section-head {
    align-items: center;
}
.signing h2 span {
    background: #eef2f4;
    color: #48606d;
    padding: 5px 9px;
    border-radius: 5px;
    font-size: 0.85rem;
    vertical-align: middle;
}
.signing h2 span.active {
    background: #e0f5eb;
    color: #0a6953;
}
.metrics {
    display: grid;
    gap: 12px;
    grid-template-columns: repeat(auto-fit, minmax(min(145px, 100%), 1fr));
}
.metrics div {
    padding: 14px 16px;
    background: #f1f7f7;
    border-radius: 10px;
}
.metrics dt {
    color: #476272;
    font-size: 0.9rem;
}
.metrics dd {
    font-size: 1.55rem;
    font-weight: 700;
    margin: 3px 0 0;
}
.warning {
    padding: 14px;
    background: #fff6e7;
    color: #754710;
    border-left: 4px solid #cb8227;
    line-height: 1.55;
}
.signing h3,
.signing p {
    margin: 9px 0;
}
.signing .choice {
    display: flex;
    align-items: center;
    gap: 8px;
    margin: 15px 0;
}
.signing article {
    padding: 14px 0;
    border-top: 1px solid #d7e5e5;
}
.signing article code {
    white-space: normal;
    user-select: all;
}
.signing form {
    margin-top: 12px;
}
.signing form input {
    margin: 6px 0 12px;
}
.signing .danger {
    color: #af241e;
    background: white;
    border-color: #deaba8;
}
</style>
