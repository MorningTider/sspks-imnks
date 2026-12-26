<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
    approvePipeline,
    createPipeline,
    type PipelineDraft,
    type PipelineRevision,
} from "../api/buildTasks";
import {
    nativeServiceScript,
    nativeUpgradePolicy,
} from "../utils/nativeServiceScript";
import {
    defaultChangelogMode,
    type WorkflowChangelogMode,
} from "../api/upstreamWorkflow";
import PackageInfoEditor from "./PackageInfoEditor.vue";
import UpgradePolicyFields from "./UpgradePolicyFields.vue";
import { checkPackageInfo } from "../utils/packageInfoValidation";
import BuildPackageMetadataFields from "./BuildPackageMetadataFields.vue";

const props = defineProps<{
    projectId: string;
    revision?: PipelineRevision;
    versionFromTag?: boolean;
    changelogMode?: WorkflowChangelogMode | null;
}>();
const emit = defineEmits<{ approved: [revision: PipelineRevision] }>();
const mode = computed(() => props.changelogMode ?? defaultChangelogMode);
const info = ref("");
const icon = ref("");
const iconMode = ref<"ARCHIVE" | "PROJECT" | "PAYLOAD" | "UPLOAD" | "KEEP">(
    "PROJECT",
);
const iconUpload = ref("");
const iconFileReading = ref(false);
const service = ref("");
const beforeUpgrade = ref("");
const afterUpgrade = ref("");
const cleanupAfterUpgrade = ref<boolean | null | undefined>(null);
const upgradePolicy = ref<PipelineDraft["upgradePolicy"]>(null);
const command = ref("");
const dataDirectory = ref("");
const busy = ref(false);
const error = ref("");
const draft = ref<PipelineRevision>();
const metadata = ref<InstanceType<typeof BuildPackageMetadataFields>>();
const attributes = ref<InstanceType<typeof PackageInfoEditor>>();
const iconLabel = computed(
    () =>
        ({
            KEEP: "沿用当前图标",
            ARCHIVE: "归档内的 DSM 图标",
            PROJECT: "项目图标",
            UPLOAD: iconUpload.value ? "已上传" : "待上传",
            PAYLOAD: icon.value || "待填写路径",
        })[iconMode.value],
);

watch(
    () => props.revision,
    (revision) => {
        info.value = revision?.packageInfoSource ?? revision?.packageInfo ?? "";
        icon.value = revision?.payloadIconPath ?? "";
        if (!revision) iconMode.value = "PROJECT";
        else if (icon.value) iconMode.value = "PAYLOAD";
        else iconMode.value = revision.packageIconSource ? "KEEP" : "ARCHIVE";
        iconUpload.value = "";
        service.value = revision?.serviceScript ?? "";
        beforeUpgrade.value = revision?.preUpgrade ?? "";
        afterUpgrade.value = revision?.postUpgrade ?? "";
        upgradePolicy.value = revision?.upgradePolicy ?? null;
        cleanupAfterUpgrade.value = revision?.cleanupAfterUpgrade ?? null;
        draft.value = undefined;
        error.value = "";
    },
    { immediate: true },
);

watch(
    [
        info,
        icon,
        iconMode,
        iconUpload,
        service,
        beforeUpgrade,
        afterUpgrade,
        cleanupAfterUpgrade,
        upgradePolicy,
    ],
    () => {
        draft.value = undefined;
    },
);

const infoIssues = computed(() =>
    checkPackageInfo(
        info.value,
        props.revision?.packageInfoSource ?? props.revision?.packageInfo,
        props.versionFromTag,
    ),
);

const canSave = computed(
    () =>
        Boolean(service.value.trim()) &&
        !attributes.value?.invalidName &&
        !infoIssues.value.some((item) => item.severity === "error") &&
        (iconMode.value !== "UPLOAD" ||
            (!iconFileReading.value && Boolean(iconUpload.value))),
);

function selectIcon(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    iconUpload.value = "";
    error.value = "";
    if (!file) return;
    if (
        !["image/png", "image/jpeg"].includes(file.type) ||
        file.size > 256 * 1024
    ) {
        error.value = "请选择不超过 256 KiB 的 PNG 或 JPEG 图标。";
        input.value = "";
        return;
    }
    const reader = new FileReader();
    iconFileReading.value = true;
    reader.onload = () => {
        iconUpload.value = String(reader.result);
    };
    reader.onerror = () => {
        error.value = "无法读取图标文件。";
    };
    reader.onloadend = () => {
        iconFileReading.value = false;
    };
    reader.readAsDataURL(file);
}

function iconSettings(): PipelineDraft["packageIcon"] {
    switch (iconMode.value) {
        case "PAYLOAD":
            return undefined;
        case "UPLOAD":
            return { mode: "UPLOAD", upload: iconUpload.value.split(",")[1] };
        case "KEEP":
            return (
                props.revision && {
                    mode: "KEEP",
                    revisionId: props.revision.id,
                }
            );
        default:
            return { mode: iconMode.value };
    }
}

function generateService() {
    error.value = "";
    try {
        service.value = nativeServiceScript(command.value, dataDirectory.value);
    } catch (reason) {
        error.value = (reason as Error).message;
    }
}

function generateProtectedService() {
    if (upgradePolicy.value) return;
    generateService();
    if (error.value) return;
    upgradePolicy.value = nativeUpgradePolicy(dataDirectory.value);
    cleanupAfterUpgrade.value = false;
}

function revealInvalidField(event: Event) {
    const section = (event.target as HTMLElement).closest("details");
    if (section) section.open = true;
}

async function saveDraft() {
    if (busy.value || !canSave.value) return;
    busy.value = true;
    error.value = "";
    try {
        draft.value =
            (await createPipeline(props.projectId, {
                template: "package",
                stages: [],
                packageInfo: info.value,
                serviceScript: service.value,
                payloadIconPath:
                    iconMode.value === "PAYLOAD" ? icon.value : null,
                packageIcon: iconSettings(),
                preUpgrade: beforeUpgrade.value || null,
                postUpgrade: afterUpgrade.value || null,
                upgradePolicy: upgradePolicy.value,
                cleanupAfterUpgrade: cleanupAfterUpgrade.value,
            })) ?? undefined;
    } catch (reason) {
        error.value = (reason as Error).message;
    } finally {
        busy.value = false;
    }
}

async function approveDraft() {
    if (!draft.value) return;
    busy.value = true;
    error.value = "";
    try {
        const saved = await approvePipeline(props.projectId, draft.value.id);
        if (saved) emit("approved", saved);
    } catch (reason) {
        error.value = (reason as Error).message;
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <form
        class="package-profile"
        @submit.prevent="saveDraft"
        @invalid.capture="revealInvalidField"
    >
        <fieldset :disabled="busy">
            <BuildPackageMetadataFields
                ref="metadata"
                v-model="info"
                compact
                attribution
                :changelog-mode="mode"
                :version-from-tag="versionFromTag"
            />
            <details class="profile-section">
                <summary>
                    套件图标 <span>{{ iconLabel }}</span>
                </summary>
                <div class="section-body">
                    <label>
                        套件中心图标来源
                        <select v-model="iconMode" :disabled="iconFileReading">
                            <option
                                v-if="
                                    revision?.packageIconSource &&
                                    !revision.payloadIconPath
                                "
                                value="KEEP"
                            >
                                保留当前修订的图标
                            </option>
                            <option value="ARCHIVE">归档内的 DSM 图标</option>
                            <option value="PROJECT">采用项目图标设置</option>
                            <option value="UPLOAD">上传图标</option>
                            <option value="PAYLOAD">
                                应用文件中的图标路径
                            </option>
                        </select>
                    </label>
                    <small v-if="iconMode === 'ARCHIVE'">
                        使用归档 dsm/
                        目录中的两种尺寸图标。归档未提供时使用平台默认图标。
                    </small>
                    <label v-if="iconMode === 'PAYLOAD'">
                        应用文件中的图标路径
                        <input
                            v-model.trim="icon"
                            maxlength="512"
                            placeholder="例如 public/logo.png"
                            required
                        />
                    </label>
                    <template v-if="iconMode === 'UPLOAD'">
                        <label>
                            上传 SPK 图标
                            <input
                                type="file"
                                accept="image/png,image/jpeg"
                                :disabled="iconFileReading"
                                @change="selectIcon"
                            />
                        </label>
                        <img
                            v-if="iconUpload"
                            :src="iconUpload"
                            alt="套件图标预览"
                            width="64"
                            height="64"
                        />
                    </template>
                </div>
            </details>
            <details class="profile-section" :open="!revision?.serviceScript">
                <summary>
                    启停与升级
                    <span :class="{ missing: !service.trim() }">{{
                        service.trim() ? "已配置启停脚本" : "待填写启停脚本"
                    }}</span>
                </summary>
                <div class="section-body">
                    <div class="service-settings">
                        <label
                            >前台启动命令
                            <input
                                v-model="command"
                                maxlength="2048"
                                placeholder="./bin/start"
                            />
                        </label>
                        <label
                            >持久化子目录（可选）
                            <input
                                v-model.trim="dataDirectory"
                                maxlength="240"
                                placeholder="data"
                            />
                        </label>
                    </div>
                    <button
                        type="button"
                        class="secondary"
                        @click="generateService"
                    >
                        生成启停脚本
                    </button>
                    <button
                        v-if="!upgradePolicy"
                        type="button"
                        class="secondary"
                        @click="generateProtectedService"
                    >
                        生成启停脚本并保留升级前快照
                    </button>
                    <label
                        >DSM 启停脚本
                        <textarea
                            v-model="service"
                            rows="5"
                            required
                            maxlength="16384"
                            spellcheck="false"
                        />
                    </label>
                    <label
                        >升级前脚本（可选）
                        <textarea
                            v-model="beforeUpgrade"
                            rows="3"
                            maxlength="16384"
                        />
                    </label>
                    <label
                        >升级后脚本（可选）
                        <textarea
                            v-model="afterUpgrade"
                            rows="3"
                            maxlength="16384"
                        />
                    </label>
                    <UpgradePolicyFields
                        v-model="upgradePolicy"
                        v-model:cleanup="cleanupAfterUpgrade"
                    />
                </div>
            </details>
            <PackageInfoEditor
                ref="attributes"
                attribution
                @locate-field="metadata?.focusField($event)"
                :key="revision?.id ?? projectId"
                v-model="info"
                :issues="infoIssues"
                :disabled="busy"
                :version-from-tag="versionFromTag"
                :dynamic-changelog="mode !== 'MANUAL'"
            />
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <div class="profile-actions">
                <button
                    type="submit"
                    :class="{ secondary: draft }"
                    :disabled="!canSave || !!draft"
                >
                    {{ draft ? "草稿已保存" : "保存打包草稿" }}
                </button>
                <button
                    v-if="draft && canSave"
                    type="button"
                    @click="approveDraft"
                >
                    审批并应用到节点
                </button>
            </div>
        </fieldset>
    </form>
</template>

<style scoped>
.package-profile {
    min-width: 0;
    font-size: 14px;
    color: #1c3d47;
}
.package-profile > fieldset {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 0;
    border: 0;
    padding: 0;
    margin: 0;
    min-width: 0;
}
.package-profile label {
    display: grid;
    gap: 5px;
    min-width: 0;
}
.profile-section {
    border-top: 1px solid #dce8ea;
}
.profile-section summary {
    display: flex;
    align-items: center;
    gap: 8px;
    list-style: none;
    min-height: 42px;
    cursor: pointer;
    font-weight: 600;
}
.profile-section summary::-webkit-details-marker {
    display: none;
}
.profile-section summary::before {
    content: "";
    border-block: 5px solid transparent;
    border-inline-start: 7px solid #567a7d;
    margin-inline: 2px;
}
.profile-section[open] summary::before {
    transform: rotate(90deg);
}
.profile-section summary:hover,
.profile-section[open] summary {
    color: #096d66;
}
.profile-section summary span {
    margin-left: auto;
    max-width: 55%;
    text-overflow: ellipsis;
    overflow: hidden;
    white-space: nowrap;
    font-weight: 400;
    font-size: 13px;
    color: #536f78;
}
.profile-section summary span.missing {
    color: #995509;
}
.section-body,
.service-settings {
    display: grid;
    gap: 10px;
    min-width: 0;
}
.section-body {
    grid-template-columns: minmax(0, 1fr);
    padding-bottom: 14px;
}
.service-settings {
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 13rem), 1fr));
}
.section-body button {
    justify-self: start;
}
.section-body small {
    color: #526975;
    line-height: 1.5;
    font-size: 13px;
}
.package-profile .section-body textarea {
    font:
        13px/1.6 ui-monospace,
        monospace;
}
.profile-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin: 14px 0 4px;
}
.profile-actions button {
    flex: 1 0 auto;
}
</style>
