<script setup lang="ts">
import { computed, ref } from "vue";
import PlatformCombobox from "./PlatformCombobox.vue";
import { listAdminPackageIds } from "../api/adminPackages";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import { readWorkflow } from "../api/upstreamWorkflow";
import {
    readSourcePolicy,
    saveSourcePolicy,
    sourceLabels,
    type SourcePolicy,
    type SourceRule,
    type WorkflowProduct,
} from "../api/spkSources";
import { confirmAdmin } from "../utils/adminConfirmation";

const policy = ref<SourcePolicy>();
const baseline = ref("");
const projects = ref<BuildProject[]>([]);
const packageOptions = ref<[string, string][]>([]);
const error = ref("");
const message = ref("");
const busy = ref(false);
const kinds: WorkflowProduct[] = ["BUILD", "UPSTREAM", "EXTERNAL"];
const dirty = computed(
    () => !!policy.value && JSON.stringify(policy.value) !== baseline.value,
);
const invalidRelease = computed(() => {
    const ids =
        policy.value?.releaseRules?.map((rule) => rule.packageId.trim()) ?? [];
    return (
        ids.some((id) => !/^[A-Za-z0-9_.-]{1,128}$/.test(id)) ||
        new Set(ids).size !== ids.length
    );
});
const invalid = computed(() =>
    policy.value?.rules.some(
        (rule) =>
            (!rule.packageId?.trim() && !rule.projectId) ||
            !rule.kinds.length ||
            (rule.packageId &&
                !/^[A-Za-z0-9_.-]{1,128}$/.test(rule.packageId.trim())) ||
            (rule.revision &&
                (!rule.projectId ||
                    !/^[A-Za-z0-9_.-]{1,128}$/.test(rule.revision.trim()))),
    ),
);

function apply(value: SourcePolicy | null) {
    if (!value) throw new Error("未读取到来源策略");
    policy.value = value;
    baseline.value = JSON.stringify(value);
}

function resetUploadMode() {
    const value = policy.value;
    if (!value) return;
    value.allowManualUpload = false;
    if (value.allowManualDraftUpload !== undefined)
        value.allowManualDraftUpload = false;
    resetTrustedImports();
}

function resetTrustedImports() {
    if (policy.value?.allowTrustedImports !== undefined)
        policy.value.allowTrustedImports = false;
}

async function perform(action: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    message.value = "";
    try {
        await action();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "来源策略操作失败";
    } finally {
        busy.value = false;
    }
}

function reload() {
    return perform(async () => {
        const [settings, available, ids] = await Promise.all([
            readSourcePolicy(),
            listBuildProjects(),
            listAdminPackageIds(),
        ]);
        projects.value = available ?? [];
        packageOptions.value = (ids ?? []).map((id) => [id, ""]);
        apply(settings);
    });
}

function openPanel(event: Event) {
    if ((event.currentTarget as HTMLDetailsElement).open && !policy.value)
        reload();
}

function addRule() {
    policy.value?.rules.push({
        packageId: null,
        projectId: null,
        revision: null,
        kinds: ["BUILD"],
    });
}

function deleteRule(index: number) {
    policy.value?.rules.splice(index, 1);
}

function addReleaseRule() {
    policy.value?.releaseRules?.push({
        packageId: "",
        mode: "FIRST_OR_CROSS",
        device: false,
        business: false,
        backup: false,
    });
}

function deleteReleaseRule(index: number) {
    policy.value?.releaseRules?.splice(index, 1);
}

function projectChanged(rule: SourceRule) {
    rule.revision = null;
}

function lockRevision(rule: SourceRule) {
    const project = rule.projectId;
    if (!project) return;
    return perform(async () => {
        const current = await readWorkflow(project);
        if (!current?.revision) throw new Error("该项目没有已保存的流水线修订");
        rule.revision = current.revision;
    });
}

function save() {
    return perform(async () => {
        const value = policy.value;
        if (!value || invalid.value || invalidRelease.value) return;
        const allowTrustedImports =
            value.allowTrustedImports &&
            value.requireWorkflowBuild &&
            value.allowManualDraftUpload === true;
        const ok = await confirmAdmin({
            title: "保存安装包来源策略",
            message:
                "新规则将立即用于入库、审批、发布和回退。已发布的版本仍保留在套件源中。" +
                (allowTrustedImports
                    ? "管理员可在版本详情中逐包核验并批准可信导入。批准后仍须按发布要求签发和审批。"
                    : value.requireWorkflowBuild && value.allowManualDraftUpload
                      ? "管理员直传的新包仅保存为受限草稿。历史包不会自动取得补签资格。"
                      : "缺少首次入库凭据的包无法通过受限发布。") +
                (value.allowTrustedImports !== undefined
                    ? "保存新策略会使先前的可信导入授权失效。"
                    : ""),
            confirmLabel: "保存并生效",
        });
        if (!ok) return;
        apply(
            await saveSourcePolicy({
                ...value,
                releaseRules: value.releaseRules?.map((rule) => ({
                    ...rule,
                    packageId: rule.packageId.trim(),
                })),
                allowManualDraftUpload:
                    value.allowManualDraftUpload && value.requireWorkflowBuild,
                allowTrustedImports,
                rules: value.rules.map((rule) => ({
                    ...rule,
                    packageId: rule.packageId?.trim() || null,
                    revision: rule.revision?.trim() || null,
                })),
            }),
        );
        message.value = "策略已生效";
    });
}
</script>

<template>
    <details class="source-policy" @toggle="openPanel">
        <summary>安装包来源策略与公开发布证据</summary>
        <div v-if="busy" role="status">正在处理来源策略…</div>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <form v-if="policy" @submit.prevent="save">
            <fieldset :disabled="busy">
                <legend>平台规则 · 第 {{ policy.version }} 版</legend>
                <label class="choice">
                    <input
                        type="checkbox"
                        v-model="policy.requireWorkflowBuild"
                        @change="resetUploadMode"
                    />
                    默认只允许发布通过流水线构建的 SPK
                </label>
                <small
                    >手动和定时启动的流水线均可。启用后，外部成品和独立任务的产物无法入库。</small
                >
                <template v-if="policy.requireWorkflowBuild">
                    <template
                        v-if="
                            typeof policy.allowManualDraftUpload === 'boolean'
                        "
                    >
                        <label class="choice">
                            <input
                                type="checkbox"
                                v-model="policy.allowManualDraftUpload"
                                @change="resetTrustedImports"
                            />
                            允许管理员手动上传新 SPK 为受限草稿
                        </label>
                        <small>
                            仅限「上传安装包」直传。套件 ID
                            白名单仍生效。受限草稿不能直接签发、审批或发布，历史包的来源不变。
                        </small>
                        <template
                            v-if="
                                policy.allowManualDraftUpload &&
                                typeof policy.allowTrustedImports === 'boolean'
                            "
                        >
                            <label class="choice">
                                <input
                                    type="checkbox"
                                    v-model="policy.allowTrustedImports"
                                />
                                允许逐包审核可信导入
                            </label>
                            <small
                                >首次申请仅限手动上传的草稿，包括保留手动标记且未关联构建任务的历史草稿。请在「版本详情」中逐包提交来源和摘要。隔离核验通过并经人工批准后，才能按常规要求签发、审批和发布。授权不能用于流水线复用。保存新策略会使先前授权失效。</small
                            >
                        </template>
                    </template>
                    <small v-else>当前服务端的流水线模式禁止手动上传。</small>
                </template>
                <label v-else class="choice">
                    <input type="checkbox" v-model="policy.allowManualUpload" />
                    允许手动上传，包括随第三方目录上传的本地 SPK
                </label>
            </fieldset>
            <fieldset :disabled="busy">
                <legend>流水线白名单</legend>
                <p>
                    仅选项目可限制该项目的全部流程。填写套件 ID
                    可同时限制工作台和其他项目对该套件的操作。每条规则都要求真实的流水线来源。
                </p>
                <small
                    >同一范围内符合任一规则即可。项目与套件同时受限时，两边都要通过。平台规则始终生效。</small
                >
                <div
                    class="rule"
                    v-for="(rule, index) in policy.rules"
                    :key="index"
                >
                    <label
                        >套件 ID
                        <PlatformCombobox
                            :model-value="rule.packageId ?? ''"
                            :options="packageOptions"
                            :disabled="busy"
                            @update:model-value="rule.packageId = $event"
                            maxlength="128"
                            placeholder="留空适用于所选项目"
                        />
                    </label>
                    <label
                        >允许的项目
                        <select
                            v-model="rule.projectId"
                            @change="projectChanged(rule)"
                        >
                            <option :value="null">任意项目</option>
                            <option
                                v-if="
                                    rule.projectId &&
                                    !projects.some(
                                        (item) => item.id === rule.projectId,
                                    )
                                "
                                :value="rule.projectId"
                            >
                                {{ rule.projectId }}（已移除）
                            </option>
                            <option
                                v-for="project in projects"
                                :key="project.id"
                                :value="project.id"
                            >
                                {{ project.name }}
                            </option>
                        </select>
                    </label>
                    <label
                        >流水线修订
                        <input
                            v-model="rule.revision"
                            maxlength="128"
                            :disabled="!rule.projectId"
                            placeholder="留空允许全部修订"
                        />
                    </label>
                    <button
                        class="secondary"
                        type="button"
                        :disabled="!rule.projectId"
                        @click="lockRevision(rule)"
                    >
                        填入当前修订
                    </button>
                    <div class="kinds">
                        <label class="choice" v-for="kind in kinds" :key="kind">
                            <input
                                type="checkbox"
                                v-model="rule.kinds"
                                :value="kind"
                            />
                            {{ sourceLabels[kind] }}
                        </label>
                    </div>
                    <button
                        type="button"
                        class="secondary"
                        @click="deleteRule(index)"
                    >
                        移除规则
                    </button>
                </div>
                <button
                    type="button"
                    class="secondary"
                    :disabled="policy.rules.length >= 256"
                    @click="addRule"
                >
                    添加限制
                </button>
            </fieldset>
            <p v-if="invalid" class="error" role="alert">
                请选择项目或填写套件 ID，检查修订标识，并至少允许一种产物。
            </p>
            <fieldset v-if="policy.releaseRules" :disabled="busy">
                <legend>
                    公开发布证据 · {{ policy.releaseRules.length }} 个套件
                </legend>
                <p>
                    只约束列出的套件。手动发布、自动发布和重新发布时都要复核。同一架构已有公开版本时，默认要求用最近的较低版本做升级验证。
                </p>
                <small
                    >先在「自动验收」配置必测项。此处只核对已有报告，无法提供记录的手动上传包也会被拦截。实机验收还要在流水线添加对应节点。保存不会安装套件或下架已公开的版本。</small
                >
                <div
                    class="rule evidence"
                    v-for="(rule, index) in policy.releaseRules"
                    :key="index"
                >
                    <label
                        >套件 ID
                        <PlatformCombobox
                            :model-value="rule.packageId"
                            :options="packageOptions"
                            :disabled="busy"
                            @update:model-value="rule.packageId = $event"
                            maxlength="128"
                            placeholder="选择或填写唯一标识"
                        />
                    </label>
                    <label
                        >验收范围
                        <select v-model="rule.mode">
                            <option value="FIRST_OR_CROSS">
                                首发验证全新安装，后续跨版本升级
                            </option>
                            <option value="CROSS">
                                必须跨版本升级，无基线则拦截
                            </option>
                            <option value="REPLAY_OR_CROSS">
                                允许同版重放或跨版本升级
                            </option>
                        </select>
                    </label>
                    <div class="kinds">
                        <label class="choice"
                            ><input
                                type="checkbox"
                                v-model="rule.backup"
                            />备份恢复</label
                        >
                        <label class="choice"
                            ><input
                                type="checkbox"
                                v-model="rule.business"
                            />业务样本写入与读回</label
                        >
                        <label class="choice"
                            ><input
                                type="checkbox"
                                v-model="rule.device"
                            />本次流水线实机验收</label
                        >
                    </div>
                    <button
                        type="button"
                        class="secondary"
                        @click="deleteReleaseRule(index)"
                    >
                        移除要求
                    </button>
                </div>
                <p v-if="invalidRelease" class="error" role="alert">
                    请填写有效且不重复的套件 ID。
                </p>
                <button
                    type="button"
                    class="secondary"
                    :disabled="policy.releaseRules.length >= 256"
                    @click="addReleaseRule"
                >
                    新增发布要求
                </button>
            </fieldset>
            <div class="actions">
                <button
                    type="submit"
                    :disabled="busy || !dirty || invalid || invalidRelease"
                >
                    保存来源策略
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="reload"
                >
                    重新读取
                </button>
                <span v-if="!dirty" role="status">{{ message }}</span>
            </div>
        </form>
        <button
            v-else-if="!busy"
            type="button"
            class="secondary"
            @click="reload"
        >
            重新读取
        </button>
    </details>
</template>

<style scoped>
.source-policy {
    margin: 12px 0 20px;
    border: 1px solid #ccdfdf;
    padding: 12px 16px;
    border-radius: 9px;
    background: #f9fcfc;
}
summary {
    cursor: pointer;
    font-weight: 650;
    color: #175854;
}
form,
fieldset {
    display: grid;
    gap: 12px;
    min-width: 0;
}
form {
    margin-top: 16px;
}
fieldset {
    border: 1px solid #ccdfdf;
    border-radius: 8px;
    background: white;
    padding: 14px;
}
fieldset > button {
    justify-self: start;
}
.rule {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr)) auto;
    align-items: end;
    gap: 10px;
    border-top: 1px solid #dbe7e7;
    padding-top: 12px;
}
.rule > label {
    min-width: 0;
}
.choice,
.kinds,
.actions {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
}
.kinds {
    grid-column: 1/-2;
    align-self: center;
    gap: 18px;
}
.choice {
    font-size: 14px;
}
p {
    margin: 0;
    font-size: 14px;
}
small {
    color: #456470;
    line-height: 1.5;
}
@media (max-width: 960px) {
    .rule {
        grid-template-columns: 1fr;
    }
    .kinds {
        grid-column: auto;
    }
}
@media (min-width: 961px) {
    .evidence {
        grid-template-columns: minmax(0, 1fr) minmax(0, 2fr) auto;
    }
    .evidence > label:nth-child(2) {
        grid-column: 2 / -1;
    }
}
</style>
