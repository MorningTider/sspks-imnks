<script setup>
import { readTargetProfile } from "../utils/targetProfile";
import SpkOriginHistory from "./SpkOriginHistory.vue";
import SpkDiffPanel from "./SpkDiffPanel.vue";
import ArtifactSignaturePanel from "./ArtifactSignaturePanel.vue";
import TrustedImportPanel from "./TrustedImportPanel.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import { computed, onMounted, ref } from "vue";
import { formatDateTime } from "../utils/dateTime";
import { confirmAdmin } from "../utils/adminConfirmation";
import { spkFileLabel, versionSummary } from "../utils/packageFile";
import {
    getAdminArtifact,
    getAdminPackageVersions,
} from "../api/adminPackages";
import { listArtifactBuilds } from "../api/buildTasks";
import { getExternalImportSources } from "../api/externalSources";
import { stateLabel } from "../api/artifactState";
import { request } from "../api/request";
import DsmCategoryEditor from "./DsmCategoryEditor.vue";
import CatalogCreditEditor from "./CatalogCreditEditor.vue";
import RuntimeChecksPanel from "./RuntimeChecksPanel.vue";

const defaultTarget = ref(null);
const publicationPaused = ref(false);
const legacyVisible = ref(false);
const legacyModel = computed(
    () => defaultTarget.value?.legacyModel ?? "旧版目标",
);
const props = defineProps({ artifact: { type: Object, required: true } });
const emit = defineEmits(["close", "changed", "open-build", "delete-version"]);
const versionDetails = ref(null);
const history = ref(null);
const verificationOnly = computed(
    () => history.value?.state === "VERIFICATION_ONLY",
);
const error = ref("");
const working = ref(false);
const signatureBusy = ref(false);
const trustedBusy = ref(false);
const signingRevision = ref(0);
const busy = computed(
    () => working.value || signatureBusy.value || trustedBusy.value,
);
const available = computed(
    () =>
        !["ARCHIVED", "PURGED", "PURGING", "DELETING"].includes(
            history.value?.state,
        ),
);
const manualSource = computed(() => {
    const artifact = history.value?.artifact;
    const source = artifact?.sources?.[0];
    const evidence = artifact?.legacy_evidence;
    return (
        source === "MANUAL" ||
        (source === "UNKNOWN" && evidence?.manualUpload && !evidence.taskId)
    );
});

function trustedChanged() {
    signingRevision.value++;
    emit("changed");
}

const packageVersions = ref([]);
const categoryInput = ref("");
const offeredVersion = ref(null);
const acceptance = ref(null);
const acceptanceAddress = ref("");
const dsmPresentation = ref(null);
const dsmPresentationBusy = ref(false);
const dsmPresentationError = ref("");
const dsmPresentationFacts = computed(() => {
    const presentation = dsmPresentation.value;
    if (!presentation) return [];
    return [
        ["简体中文简介", presentation.chineseDescription],
        ["默认简介", presentation.description],
        ["开发者", presentation.maintainer],
        ["开发者主页", presentation.maintainerUrl],
        ["发布人员", presentation.distributor],
        ["发布人员主页", presentation.distributorUrl],
        ["从属套件（INFO）", presentation.dependencies || "未声明"],
        ["打开入口协议", presentation.adminProtocol],
        ["打开入口端口", presentation.adminPort],
        ["打开入口路径", presentation.adminUrl],
        ["DSM 应用标识", presentation.dsmAppName],
        [
            "容器运行声明",
            presentation.containerRuntimeDeclared ? "已声明" : "未声明",
        ],
    ].filter(([, value]) => value);
});

async function run(work) {
    if (busy.value) return;
    error.value = "";
    working.value = true;
    try {
        await work();
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "操作失败";
    } finally {
        working.value = false;
    }
}

onMounted(() => {
    versionDetails.value.showModal();
    showHistory(props.artifact);
});

function showHistory(item) {
    return run(() => loadHistory(item));
}

async function loadHistory(item) {
    const [
        events,
        sources,
        downloads,
        compatibility,
        builds,
        versions,
        publication,
    ] = await Promise.all([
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
        getAdminPackageVersions(item.package_id),
        item.state === "VERIFICATION_ONLY"
            ? null
            : request(
                  publicationEndpoint(item.package_id) +
                      "/automatic-publication",
              ),
    ]);
    packageVersions.value = versions ?? [];
    offeredVersion.value = null;
    acceptance.value = null;
    legacyVisible.value = false;
    publicationPaused.value = !!publication?.automaticPublicationPaused;
    acceptanceAddress.value = "";
    dsmPresentation.value = null;
    dsmPresentationError.value = "";
    categoryInput.value = item.category ?? "";
    history.value = {
        artifact: item,
        id: item.id,
        packageId: item.package_id,
        public_release_blocked: item.public_release_blocked,
        state: item.state,
        name: item.display_name || item.package_id,
        version: item.version,
        sha256: item.sha256,
        events: events ?? [],
        sources: sources ?? [],
        downloadCount: downloads?.count ?? 0,
        compatibility,
        builds: builds ?? [],
    };
}

function publicationEndpoint(packageId) {
    return "/api/admin/repository/packages/" + encodeURIComponent(packageId);
}

function toggleLegacy() {
    if (legacyVisible.value) {
        legacyVisible.value = false;
        acceptanceAddress.value = "";
        offeredVersion.value = null;
        return;
    }
    const record = history.value;
    return run(async () => {
        const [target, source] = await Promise.all([
            readTargetProfile(),
            request(acceptanceEndpoint(record.packageId)),
        ]);
        if (record !== history.value) return;
        defaultTarget.value = target;
        acceptance.value = source;
        legacyVisible.value = true;
    });
}

function acceptanceEndpoint(packageId) {
    return (
        "/api/admin/repository/ds920-plus/" +
        encodeURIComponent(packageId) +
        "/acceptance"
    );
}

function selectAcceptance(create) {
    const selected = history.value;
    return run(async () => {
        const source = await request(acceptanceEndpoint(selected.packageId), {
            method: "PUT",
            body: new URLSearchParams({
                artifactId: selected.id,
                create: String(create),
            }),
        });
        acceptance.value = source;
        acceptanceAddress.value = source?.url ?? "";
    });
}

function revokeAcceptance() {
    const selected = history.value;
    return run(async () => {
        await request(acceptanceEndpoint(selected.packageId), {
            method: "DELETE",
        });
        acceptance.value = null;
        acceptanceAddress.value = "";
    });
}

function inspectDsmPresentation() {
    const id = history.value.id;
    return run(async () => {
        dsmPresentation.value = null;
        dsmPresentationError.value = "";
        dsmPresentationBusy.value = true;
        try {
            dsmPresentation.value = await request(
                "/api/admin/packages/" +
                    encodeURIComponent(id) +
                    "/dsm-presentation",
            );
        } catch (failure) {
            dsmPresentationError.value =
                failure instanceof Error ? failure.message : "读取套件声明失败";
        } finally {
            dsmPresentationBusy.value = false;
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
        packageVersions.value = packageVersions.value.map((item) => ({
            ...item,
            category,
        }));
        emit("changed");
        categoryInput.value = category;
    });
}

function closeHistory() {
    emit("close");
}

function openBuildTrace(build) {
    emit("open-build", build);
}

function refreshRollback() {
    const record = history.value;
    emit("changed");
    offeredVersion.value = null;
    return run(async () => {
        const current = await getAdminArtifact(record.id);
        if (current && history.value === record) await loadHistory(current);
    });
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

async function rollbackHistory() {
    const record = history.value;
    const expectedVersion = offeredVersion.value?.version;
    if (
        !expectedVersion ||
        !(await confirmAdmin({
            title: "回退供源版本",
            message: `将 ${legacyModel.value} 套件源从 ${expectedVersion} 回退到 ${record.version}？系统会下架更高的兼容版本，并暂停本套件的自动发布。`,
            confirmLabel: "回退版本",
        }))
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
        emit("changed");
        if (history.value !== record) return;
        const [current, versions] = await Promise.all([
            getAdminArtifact(record.id),
            getAdminPackageVersions(record.packageId),
        ]);
        if (history.value !== record) return;
        record.state = current?.state ?? record.state;
        if (current) record.artifact = current;
        packageVersions.value = versions ?? [];
        offeredVersion.value = result;
        publicationPaused.value = !!result?.automaticPublicationPaused;
        const events = await request(
            "/api/admin/packages/" +
                encodeURIComponent(record.id) +
                "/publication-history",
        );
        if (history.value === record) record.events = events ?? [];
    });
}

async function resumeAutomaticPublication() {
    const record = history.value;
    if (
        !(await confirmAdmin({
            title: "恢复自动发布",
            message:
                "恢复已配置的自动发布规则？后续通过验证的新版可能替换当前供源版本。",
            confirmLabel: "恢复自动发布",
        }))
    )
        return;
    return run(async () => {
        const route = publicationEndpoint(record.packageId);
        const result = await request(route + "/resume-auto-publication", {
            method: "POST",
        });
        if (history.value === record)
            publicationPaused.value = !!result?.automaticPublicationPaused;
    });
}

function publishHistory() {
    return changePublication("publish");
}

function deleteHistory() {
    emit("delete-version", history.value.artifact);
}

async function unlistHistory() {
    if (
        !(await confirmAdmin({
            title: "下架安装包版本",
            message: `${versionSummary(history.value.artifact)}。确认下架此版本？下架后文件仍保留，套件源将改为提供仍在发布的最高兼容版本。`,
            confirmLabel: "下架版本",
        }))
    )
        return;
    return changePublication("unlist");
}

function changePublication(action) {
    return run(async () => {
        await request(
            "/api/admin/packages/" +
                encodeURIComponent(history.value.id) +
                "/" +
                action,
            { method: "POST" },
        );
        emit("changed");
        emit("close");
    });
}

function approveHistory() {
    return changePublication("approve");
}
</script>

<template>
    <dialog
        ref="versionDetails"
        class="card version-dialog"
        aria-labelledby="history-title"
        @cancel.prevent="closeHistory"
    >
        <div class="section-head">
            <h2 id="history-title">
                {{
                    history
                        ? history.name + " " + history.version + " 的版本详情"
                        : "版本详情"
                }}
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
        <p v-if="!history && error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="!history" role="status">正在读取版本详情…</p>
        <div v-if="history" class="version-dialog-body">
            <p class="source-value">
                套件 ID <strong>{{ history.packageId }}</strong> ·
                {{ history.artifact.arch }} ·
                {{ spkFileLabel(history.artifact) }}
            </p>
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
                                :aria-pressed="version.id === history.id"
                                :disabled="busy"
                                @click="showHistory(version)"
                            >
                                <strong>{{ version.version }}</strong>
                                <span>{{ version.arch }}</span>
                                <span
                                    >{{ stateLabel(version.state) }}
                                    <small>{{ spkFileLabel(version) }}</small>
                                </span>
                            </button>
                        </li>
                    </ul>
                </section>
                <section
                    class="version-publication"
                    aria-labelledby="publication-heading"
                >
                    <h3 id="publication-heading">
                        {{ verificationOnly ? "仅验证" : "套件发布" }}
                    </h3>
                    <p v-if="verificationOnly">
                        此包仅供隔离运行验证，不能安装或发布。
                    </p>
                    <p v-else>
                        供源回退会暂停此套件的自动发布。请在「设备验收与供源回退」选择实际设备，核对机型、固件及全局影响。
                    </p>
                    <template v-if="!verificationOnly && publicationPaused">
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
                    <p
                        v-if="
                            !verificationOnly && history.public_release_blocked
                        "
                    >
                        当前部署限制此套件公开发布。
                    </p>
                    <button
                        v-if="
                            history.state === 'APPROVED' ||
                            history.state === 'UNLISTED'
                        "
                        type="button"
                        :disabled="busy || history.public_release_blocked"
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
                    <button
                        v-if="
                            verificationOnly ||
                            history.state === 'UNLISTED' ||
                            history.state === 'WITHDRAWN' ||
                            history.state === 'DELETING'
                        "
                        type="button"
                        class="secondary danger-action"
                        :disabled="busy"
                        @click="deleteHistory"
                    >
                        {{
                            history.state === "DELETING"
                                ? "重试删除"
                                : "删除版本"
                        }}
                    </button>
                </section>
            </div>
            <p v-if="error" class="error" role="alert">
                {{ error }}
            </p>
            <TrustedImportPanel
                v-if="available && manualSource && !verificationOnly"
                :key="'trusted-' + history.id"
                :artifact="history.artifact"
                :disabled="working || signatureBusy"
                @pending="trustedBusy = $event"
                @changed="trustedChanged"
            />
            <RuntimeChecksPanel
                v-if="!verificationOnly"
                :key="history.id"
                :package-id="history.packageId"
                :version="history.version"
                :artifact-id="history.id"
                :sha256="history.sha256"
                :state="history.state"
                @recorded="emit('changed')"
                @rolled-back="refreshRollback"
            />
            <button
                v-if="!verificationOnly"
                type="button"
                class="secondary"
                :aria-expanded="legacyVisible"
                :disabled="busy"
                @click="toggleLegacy"
            >
                {{
                    legacyVisible
                        ? "收起旧版供源入口"
                        : "查看旧版未绑定设备的供源与验收"
                }}
            </button>
            <ArtifactSignaturePanel
                v-if="available && !verificationOnly"
                :inert="trustedBusy"
                @pending="signatureBusy = $event"
                :key="'signing-' + history.id + '-' + signingRevision"
                :artifact-id="history.id"
                :sha256="history.sha256"
            />
            <SpkDiffPanel
                :key="'diff-' + history.id"
                :artifact="history.artifact"
                :versions="packageVersions"
            />
            <section
                v-if="legacyVisible && !verificationOnly"
                class="version-publication version-acceptance"
                aria-labelledby="acceptance-heading"
            >
                <h3 id="acceptance-heading">旧版供源 · {{ legacyModel }}</h3>
                <p>
                    保留历史未绑定设备的供源与验收设置，使用平台默认 DSM 版本。
                </p>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="checkOfferedVersion"
                >
                    查看 {{ legacyModel }} 当前供源版本
                </button>
                <p v-if="offeredVersion" role="status">
                    DSM {{ defaultTarget?.firmware ?? "未读取" }} ·
                    {{
                        offeredVersion.configured
                            ? offeredVersion.version || "暂无兼容发布版本"
                            : "尚未配置公开套件源地址"
                    }}
                </p>
                <button
                    v-if="
                        offeredVersion?.version &&
                        offeredVersion.version !== history.version &&
                        ['APPROVED', 'UNLISTED', 'PUBLISHED'].includes(
                            history.state,
                        ) &&
                        !history.public_release_blocked
                    "
                    type="button"
                    :disabled="busy"
                    @click="rollbackHistory"
                >
                    回退供源到此版本
                </button>
                <template v-if="!history.public_release_blocked">
                    <h4>{{ legacyModel }} 验收源</h4>
                    <p>
                        将 24
                        小时内有效的地址加到群晖套件中心。持有地址即可下载当前验收版本。
                    </p>
                    <p v-if="acceptance" role="status">
                        当前供源 {{ acceptance.version }} ·
                        <PlatformDateTime :value="acceptance.expiresAt" /> 到期
                    </p>
                    <label v-if="acceptanceAddress">
                        验收地址仅在生成时显示，请复制到套件中心。
                        <input :value="acceptanceAddress" type="url" readonly />
                    </label>
                    <div class="version-acceptance-actions">
                        <button
                            v-if="
                                acceptance &&
                                acceptance.artifactId !== history.id &&
                                ['DRAFT', 'APPROVED', 'PUBLISHED'].includes(
                                    history.state,
                                )
                            "
                            type="button"
                            class="secondary"
                            :disabled="busy"
                            @click="selectAcceptance(false)"
                        >
                            用原地址供给此版本
                        </button>
                        <button
                            v-if="
                                ['DRAFT', 'APPROVED', 'PUBLISHED'].includes(
                                    history.state,
                                )
                            "
                            type="button"
                            class="secondary"
                            :disabled="busy"
                            @click="selectAcceptance(true)"
                        >
                            {{
                                acceptance
                                    ? "更换地址并供给此版本"
                                    : "生成验收地址"
                            }}
                        </button>
                        <button
                            v-if="acceptance"
                            type="button"
                            class="secondary"
                            :disabled="busy"
                            @click="revokeAcceptance"
                        >
                            撤销验收地址
                        </button>
                    </div>
                </template>
            </section>
            <form
                v-if="!verificationOnly"
                class="version-category"
                @submit.prevent="saveCategory"
            >
                <label
                    >网页分类<input
                        v-model="categoryInput"
                        maxlength="40"
                        :disabled="busy"
                /></label>
                <button type="submit" class="secondary" :disabled="busy">
                    保存网页分类
                </button>
            </form>
            <DsmCategoryEditor
                v-if="!verificationOnly"
                :key="history.packageId"
                :artifact-id="history.id"
            />
            <CatalogCreditEditor
                v-if="!verificationOnly"
                :key="history.id"
                :artifact-id="history.id"
            />
            <section class="version-section" v-if="history.compatibility">
                <h3>DSM 兼容声明</h3>
                <dl class="version-facts">
                    <dt>最低 DSM 版本</dt>
                    <dd>
                        {{ history.compatibility.minimumDsm || "未声明" }}
                    </dd>
                    <dt>最高 DSM 版本</dt>
                    <dd>
                        {{ history.compatibility.maximumDsm || "未声明" }}
                    </dd>
                    <dt v-if="history.compatibility.models">指定机型</dt>
                    <dd v-if="history.compatibility.models">
                        {{ history.compatibility.models }}
                    </dd>
                    <dt v-if="history.compatibility.excludedModels">
                        排除机型
                    </dt>
                    <dd v-if="history.compatibility.excludedModels">
                        {{ history.compatibility.excludedModels }}
                    </dd>
                    <dt v-if="history.compatibility.excludedArchitectures">
                        排除架构
                    </dt>
                    <dd v-if="history.compatibility.excludedArchitectures">
                        {{ history.compatibility.excludedArchitectures }}
                    </dd>
                    <dt v-if="history.compatibility.maintainer">维护者</dt>
                    <dd v-if="history.compatibility.maintainer">
                        {{ history.compatibility.maintainer }}
                    </dd>
                    <dt v-if="history.compatibility.description">套件说明</dt>
                    <dd v-if="history.compatibility.description">
                        {{ history.compatibility.description }}
                    </dd>
                </dl>
            </section>
            <p v-else>无法读取 DSM 兼容声明。</p>
            <section
                class="version-section"
                aria-labelledby="dsm-presentation-heading"
            >
                <div class="version-activity">
                    <h3 id="dsm-presentation-heading">SPK 套件中心声明</h3>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy"
                        @click="inspectDsmPresentation"
                    >
                        {{
                            dsmPresentationBusy
                                ? "正在校验…"
                                : "校验并读取安装包"
                        }}
                    </button>
                </div>
                <p v-if="dsmPresentationError" class="error" role="alert">
                    {{ dsmPresentationError }}
                </p>
                <dl
                    v-if="dsmPresentation"
                    class="version-facts dsm-presentation-facts"
                >
                    <template
                        v-for="[label, value] in dsmPresentationFacts"
                        :key="label"
                    >
                        <dt>{{ label }}</dt>
                        <dd>{{ value }}</dd>
                    </template>
                </dl>
                <details
                    v-if="dsmPresentation?.pkgDeps != null"
                    class="package-dependencies"
                    open
                >
                    <summary>从属套件（PKG_DEPS）</summary>
                    <p>DSM 优先读取此文件中的依赖和版本条件。</p>
                    <pre v-if="dsmPresentation.pkgDeps.trim()">{{
                        dsmPresentation.pkgDeps
                    }}</pre>
                    <p v-else>依赖文件为空。</p>
                </details>
            </section>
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
                        <th>北京时间</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="(event, index) in history.events" :key="index">
                        <td>
                            {{ stateLabel(event.previousState) }} →
                            {{ stateLabel(event.newState) }}
                        </td>
                        <td>{{ event.actor }}</td>
                        <td>
                            <time :datetime="event.occurredAt">{{
                                formatDateTime(event.occurredAt)
                            }}</time>
                        </td>
                    </tr>
                </tbody>
            </table>
            <div
                class="version-review"
                v-if="
                    history.state === 'DRAFT' || history.state === 'WITHDRAWN'
                "
            >
                <button type="button" :disabled="busy" @click="approveHistory">
                    审核通过
                </button>
            </div>
            <SpkOriginHistory :key="history.id" :artifact-id="history.id" />
            <section
                v-if="history.builds.length"
                class="version-section version-provenance"
            >
                <h3>构建来源</h3>
                <ul>
                    <li v-for="build in history.builds" :key="build.id">
                        <p class="source-value">
                            {{ build.repository }} ·
                            {{ build.source }}
                            {{ build.refName }}
                        </p>
                        <p class="source-value">
                            提交 <code>{{ build.commitSha }}</code>
                        </p>
                        <p class="source-value">
                            应用版本 {{ build.applicationVersion ?? "未记录" }}
                            <span v-if="build.spkRevision">
                                · SPK 修订号 {{ build.spkRevision }}</span
                            >
                        </p>
                        <p class="source-value">
                            配置镜像 <code>{{ build.image }}</code>
                        </p>
                        <p v-if="build.actualImageId" class="source-value">
                            实际镜像 ID
                            <code>{{ build.actualImageId }}</code>
                            <span v-if="build.actualImagePlatform">
                                ·
                                {{ build.actualImagePlatform }}</span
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
                            <code>{{ build.pipelineRevisionId }}</code>
                        </div>
                        <div v-if="build.packageVersion">
                            锁定的 SPK 版本
                            <code>{{ build.packageVersion }}</code>
                        </div>
                        <p v-if="build.recipeSha256" class="source-value">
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
                            <PlatformDateTime :value="source.importedAt" />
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
<style scoped>
.source-value {
    overflow-wrap: anywhere;
}
.version-option small {
    display: block;
    margin-top: 3px;
}
.package-dependencies {
    margin-top: 0.75rem;
}
.package-dependencies pre {
    max-height: 16rem;
    overflow: auto;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
