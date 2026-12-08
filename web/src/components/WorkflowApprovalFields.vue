<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listAiProviders, type AiProvider } from "../api/aiProviders";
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

function setMode(event: Event) {
    const mode = (event.target as HTMLSelectElement)
        .value as WorkflowApproval["mode"];
    step.value.settings = {
        ...step.value.settings,
        approval: {
            ...approval.value,
            mode,
            firmware:
                mode === "MANUAL"
                    ? null
                    : (approval.value?.firmware ?? "7.4-90080"),
        },
    };
}

function changeScope(event: Event) {
    step.value.value = (event.target as HTMLSelectElement).value;
    if (step.value.value === "WORKFLOW") {
        step.value.input = null;
        step.value.settings = {
            ...step.value.settings,
            approval: {
                ...approval.value,
                mode: "MANUAL",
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
                <input v-model.trim="approval.packageId" maxlength="128"
            /></label>
            <label
                >要求通过实机验证的 DSM 版本
                <input
                    :value="approval.firmware ?? ''"
                    placeholder="7.4-90080，留空仅核对校验结果"
                    @input="
                        approval.firmware =
                            ($event.target as HTMLInputElement).value.trim() ||
                            null
                    "
                />
            </label>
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
            <p>
                缺少验证证据、模型超时或要求人工复核时，运行停在「待人工审批」。
            </p>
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
                placeholder="已注册的平台用户名"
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
