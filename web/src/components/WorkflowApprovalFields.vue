<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { request } from "../api/request";
import { readAutomation } from "../api/automation";
import { listAiProviders, type AiProvider } from "../api/aiProviders";
import type { PublicationTarget } from "../api/deviceAcceptance";
import PublicationDevicePicker from "./PublicationDevicePicker.vue";
import WorkflowNotificationTargets from "./WorkflowNotificationTargets.vue";
import type {
    WorkflowApproval,
    WorkflowNotification,
    WorkflowStep,
} from "../api/upstreamWorkflow";

const step = defineModel<WorkflowStep>({ required: true });
const providers = ref<AiProvider[]>([]);
const error = ref("");
const approval = computed(() => step.value.settings?.approval);
const locked = ref<string[]>([]);
const extra = ref<string[]>([]);
const policyWarning = ref("");
const protectedBy = computed(() => {
    const id = approval.value?.packageId;
    return !id
        ? ""
        : locked.value.includes(id)
          ? "部署保护"
          : extra.value.includes(id)
            ? "平台保护"
            : "";
});
const approvalNotices = computed({
    get: () =>
        approval.value?.notification ? [approval.value.notification] : [],
    set: (items: WorkflowNotification[]) => {
        if (approval.value) approval.value.notification = items[0] ?? null;
    },
});
const models = computed(
    () =>
        providers.value.find((item) => item.name === approval.value?.provider)
            ?.models ??
        providers.value
            .filter((item) => item.name === approval.value?.provider)
            .map((item) => item.model),
);

const evidenceType = computed(() =>
    approval.value?.publishTarget
        ? "device"
        : approval.value?.firmware != null
          ? "legacy"
          : "static",
);

function setDevice(target: PublicationTarget | null) {
    if (!approval.value) return;
    approval.value.publishTarget = target ?? {
        deviceId: "",
        model: "",
        architecture: "",
        firmware: "",
    };
    approval.value.firmware = target?.firmware ?? null;
}

function changeEvidence(event: Event) {
    if (!approval.value) return;
    const choice = (event.target as HTMLSelectElement).value;
    if (choice === "device") {
        setDevice(null);
        return;
    }
    approval.value.publishTarget = null;
    approval.value.firmware = choice === "legacy" ? "" : null;
}

const expectedPackage = computed({
    get: () => approval.value?.packageId ?? "",
    set: (id: string) => {
        const current = approval.value;
        if (!current || id === current.packageId) return;
        current.packageId = id;
        // Changing the package invalidates the choice, but must not downgrade its evidence requirement.
        if (evidenceType.value === "device") setDevice(null);
        else if (evidenceType.value === "legacy") current.firmware = "";
    },
});

// Keep the previous selection in this editor only. A manual approval never submits it.
let suspended:
    | {
          nodeId: string;
          manual: WorkflowApproval;
          previous: WorkflowApproval;
      }
    | undefined;

function setMode(event: Event) {
    const mode = (event.target as HTMLSelectElement)
        .value as WorkflowApproval["mode"];
    const current = approval.value;
    if (current?.mode === mode) return;
    const resume =
        suspended &&
        suspended.nodeId === step.value.id &&
        suspended.manual === current &&
        suspended.previous.packageId === current.packageId &&
        step.value.value !== "WORKFLOW"
            ? suspended.previous
            : null;
    const evidence = current?.mode === "MANUAL" ? resume : current;
    step.value.settings = {
        ...step.value.settings,
        approval: {
            ...current,
            mode,
            rejectMissingEvidence: current?.rejectMissingEvidence ?? true,
            firmware: mode === "MANUAL" ? null : (evidence?.firmware ?? null),
            publishTarget:
                mode === "MANUAL" ? null : (evidence?.publishTarget ?? null),
        },
    };
    suspended =
        mode === "MANUAL" && current && approval.value
            ? {
                  nodeId: step.value.id,
                  manual: approval.value,
                  previous: current,
              }
            : undefined;
}

function setEvidenceMode(event: Event) {
    if (approval.value)
        approval.value.rejectMissingEvidence =
            (event.target as HTMLSelectElement).value === "reject";
}

function changeScope(event: Event) {
    suspended = undefined;
    step.value.value = (event.target as HTMLSelectElement).value;
    if (step.value.value === "WORKFLOW") {
        step.value.input = null;
        step.value.settings = {
            ...step.value.settings,
            approval: {
                ...approval.value,
                mode: "MANUAL",
                firmware: null,
                publishTarget: null,
            },
        };
    }
}

function clearUnassignedNotice() {
    if (approval.value && !approval.value.approver)
        approval.value.notification = null;
}

function changeProvider() {
    if (approval.value) approval.value.model = models.value[0] ?? "";
}

onMounted(async () => {
    if (!step.value.settings?.approval)
        step.value.settings = {
            ...step.value.settings,
            approval: { mode: "MANUAL" },
        };
    try {
        const [readOnly, policy] = await Promise.all([
            request<string[]>("/api/admin/platform/settings/locked-packages"),
            readAutomation(),
        ]);
        locked.value = readOnly ?? [];
        extra.value = policy?.protectedIds ?? [];
    } catch {
        policyWarning.value = "暂时无法预检发布保护，运行时将重新核对。";
    }
    try {
        providers.value = ((await listAiProviders()) ?? []).filter(
            (item) => item.enabled,
        );
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取模型服务";
    }
});
</script>

<template>
    <label>
        审批对象
        <select aria-label="审批对象" :value="step.value" @change="changeScope">
            <option value="">待发布套件</option>
            <option value="WORKFLOW">当前流程</option>
        </select>
    </label>
    <label>
        审批方式
        <select
            aria-label="审批方式"
            :value="approval?.mode ?? 'MANUAL'"
            @change="setMode"
        >
            <option value="MANUAL">人工审批</option>
            <option value="AUTO" :disabled="step.value === 'WORKFLOW'">
                自动审批
            </option>
            <option value="AI" :disabled="step.value === 'WORKFLOW'">
                AI 审批
            </option>
        </select>
    </label>
    <template v-if="approval">
        <template v-if="approval.mode !== 'MANUAL'">
            <label
                >预期套件 ID
                <input v-model.trim="expectedPackage" maxlength="128"
            /></label>
            <small role="alert" class="error" v-if="protectedBy"
                >此 ID 命中{{
                    protectedBy
                }}。按当前配置将拒绝审批，跳过发布。</small
            >
            <small v-else-if="policyWarning">{{ policyWarning }}</small>
            <label
                >实机验证要求
                <select
                    aria-label="实机验证要求"
                    :value="evidenceType"
                    @change="changeEvidence"
                >
                    <option value="static">仅静态校验</option>
                    <option value="device">指定已登记设备</option>
                    <option value="legacy">仅按 DSM 版本（旧版）</option>
                </select>
            </label>
            <template v-if="evidenceType === 'device'">
                <PublicationDevicePicker
                    :model-value="
                        approval.publishTarget?.deviceId
                            ? approval.publishTarget
                            : null
                    "
                    :disabled="false"
                    label="审批验收设备"
                    @update:model-value="setDevice"
                />
                <small
                    >审批和发布时复核当前制品摘要、指定设备及最新清单，要求同版本套件正在运行。</small
                >
            </template>
            <template v-else-if="evidenceType === 'legacy'">
                <label
                    >实机验证的 DSM 版本
                    <input
                        v-model.trim="approval.firmware"
                        required
                        placeholder="如 7.2-64570"
                    />
                </label>
                <small
                    >旧版仅接受该 DSM
                    版本下未绑定设备的人工记录。要使用指定设备的记录，请切换验证要求。</small
                >
            </template>
            <label v-if="evidenceType !== 'static'"
                >缺少实机通过记录时
                <select
                    :value="approval.rejectMissingEvidence ? 'reject' : 'wait'"
                    @change="setEvidenceMode"
                >
                    <option value="reject">拒绝并结束（无人值守）</option>
                    <option value="wait">等待补充验证记录</option>
                </select>
            </label>
            <small>{{
                evidenceType !== "static"
                    ? "已要求实机通过，最新验证失败时直接拒绝。"
                    : "仅做静态校验，无需实机记录。发布保护仍生效。"
            }}</small>
        </template>
        <template v-if="approval.mode === 'AI'">
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <label>
                模型服务
                <select
                    aria-label="模型服务"
                    v-model="approval.provider"
                    @change="changeProvider"
                >
                    <option value="">选择已配置的服务</option>
                    <option
                        v-for="item in providers"
                        :key="item.name"
                        :value="item.name"
                    >
                        {{ item.name }}
                    </option>
                </select>
            </label>
            <label>
                模型
                <select aria-label="模型" v-model="approval.model">
                    <option v-for="model in models" :key="model" :value="model">
                        {{ model }}
                    </option>
                </select>
            </label>
            <p>模型超时或要求人工复核时，运行停在「待人工审批」。</p>
        </template>
        <label>
            {{ approval.mode === "AI" ? "审核规则" : "审批说明" }}
            <textarea
                v-model.trim="approval.instructions"
                rows="3"
                maxlength="1500"
            />
        </label>
        <label
            >指定审批人
            <input
                v-model.trim="approval.approver"
                maxlength="128"
                placeholder="留空时由流水线创建人审批"
                autocomplete="off"
                @change="clearUnassignedNotice"
            />
        </label>
        <details
            v-if="approval.approver"
            :open="Boolean(approval.notification)"
        >
            <summary>待审批时自动通知</summary>
            <WorkflowNotificationTargets v-model="approvalNotices" :limit="1" />
        </details>
    </template>
</template>
