<script setup lang="ts">
import { computed, onMounted, ref, useId } from "vue";
import type { LibrarySlot } from "../api/workflowLibrary";
import { listPipelines, type BuildProject } from "../api/buildTasks";
import { listBuildImages } from "../api/buildImages";
import {
    listWorkflowConnections,
    listWorkflowNotificationConnections,
} from "../api/upstreamWorkflow";
import { listUpstreamResources } from "../api/upstreamResources";
import { listDevices, type Device } from "../api/devices";
import { defaultPolicy, testTargets } from "../utils/acceptance";

const props = defineProps<{
    slots: LibrarySlot[];
    projectId: string;
    projects: BuildProject[];
    bindings: Record<string, string>;
    missing?: string[];
}>();
const emit = defineEmits<{ bind: [key: string, value: string] }>();
const ids = useId();
const hints: Record<string, string> = {
    RECIPE: "选择目标项目已审批的构建或组包修订。",
    IMAGE: "填写 sha256 摘要或带 @sha256 摘要的镜像引用。",
    SCRIPT: "请在本地审查脚本，再粘贴脚本正文。不要填写令牌或密码。",
    DEVICE_POLICY:
        "可选一台测试机生成全新安装策略，再编辑 JSON。正式运行时仍需单独授权。",
    RESOURCE: "选择上游资源修订，或输入完整的修订 ID。",
    ARTIFACT: "填写目标平台的安装包 ID。",
    JSON: "填写有效的 JSON 文本。",
    NUMBER: "填写 JSON 数字。",
    PROJECT: "选择要调用的独立流水线。",
};
function optionKind(slot: LibrarySlot) {
    return slot.kind === "HTTP_TARGET" &&
        slot.key.includes("/settings/notifications/")
        ? "NOTIFICATION_TARGET"
        : slot.kind;
}
const slotsInUse = computed(() => new Set(props.slots.map(optionKind)));
type Suggestion = [string, string];
const options = ref<Record<string, Suggestion[]>>({
    GIT_CREDENTIAL: [["TARGET", "确认使用目标项目已有的 Git 凭证"]],
    GITHUB_CREDENTIAL: [["TARGET", "确认使用目标项目已有的 GitHub 凭证"]],
    CATALOG_CREDENTIAL: [["TARGET", "确认使用目标平台配置的目录下载令牌"]],
    CONFIRM: [["CONFIRMED", "我已分别核对外部来源和下载地址"]],
    BOOLEAN: [
        ["true", "是（true）"],
        ["false", "否（false）"],
    ],
    PROJECT: props.projects
        .filter(
            (project) =>
                project.source === "WORKSPACE" &&
                project.id !== props.projectId,
        )
        .map((p) => [p.id, p.name]),
});
const testDevices = ref<Device[]>([]);
const loading = ref(false);
const failed = ref<string[]>([]);
const lists: Record<string, () => Promise<Suggestion[]>> = {
    RECIPE: async () =>
        ((await listPipelines(props.projectId)) ?? [])
            .filter((p) => p.approvedBy)
            .map((p) => [
                p.id,
                [p.template, p.artifactPath, p.id.slice(0, 12)]
                    .filter(Boolean)
                    .join(" · "),
            ]),
    IMAGE: async () =>
        ((await listBuildImages())?.images ?? [])
            .filter(
                (item) => item.state === "SUCCEEDED" && !!item.actualImageId,
            )
            .map((item) => [
                item.actualImageId!,
                item.image + " · " + item.targetPlatform,
            ]),
    RESOURCE: async () =>
        ((await listUpstreamResources(1, "", "", false))?.items ?? []).map(
            (item) => [item.revisionId, item.name + " · 修订 " + item.revision],
        ),
    HTTP_TARGET: async () =>
        ((await listWorkflowConnections()) ?? []).map(({ id }) => [id, id]),
    NOTIFICATION_TARGET: async () =>
        ((await listWorkflowNotificationConnections()) ?? []).map(
            ({ id, name, channel }) => [id, name + " · " + channel],
        ),
    DEVICE_POLICY: async () => {
        testDevices.value = testTargets(await listDevices()).devices;
        return [];
    },
};
async function load() {
    if (loading.value) return;
    loading.value = true;
    failed.value = [];
    await Promise.all(
        Object.keys(lists)
            .filter((key) => slotsInUse.value.has(key))
            .map(async (key) => {
                try {
                    options.value[key] = await lists[key]();
                } catch {
                    failed.value.push(key);
                }
            }),
    );
    loading.value = false;
}
function bind(slot: LibrarySlot, event: Event) {
    emit("bind", slot.key, (event.target as HTMLInputElement).value);
}
function useDevice(slot: LibrarySlot, event: Event) {
    const target = event.target as HTMLSelectElement;
    const deviceId = target.value;
    target.value = "";
    if (deviceId)
        emit(
            "bind",
            slot.key,
            JSON.stringify({ ...defaultPolicy(), deviceId }, null, 2),
        );
}
onMounted(load);
</script>
<template>
    <section class="bindings" v-if="slots.length">
        <h3>绑定目标环境 · {{ slots.length }} 项</h3>
        <p>
            只填写配置引用和非敏感参数。凭证在目标项目中配置，请勿粘贴密码或令牌。
        </p>
        <p v-if="loading" role="status">正在获取本地可选项…</p>
        <p v-if="failed.length" role="alert">
            {{ failed.join("、") }} 可选项读取失败。<button
                class="secondary"
                type="button"
                @click="load"
            >
                重试
            </button>
        </p>
        <div
            class="binding"
            v-for="(slot, index) in slots"
            :key="slot.key"
            :class="{ missing: missing?.includes(slot.key) }"
        >
            <label :for="ids + '-' + index"
                >{{ slot.label }}
                <small>{{ slot.node }} · {{ slot.kind }}</small>
                <strong v-if="missing?.includes(slot.key)"
                    >未绑定</strong
                ></label
            >
            <small v-if="hints[slot.kind]">{{ hints[slot.kind] }}</small>
            <select
                v-if="
                    [
                        'GIT_CREDENTIAL',
                        'GITHUB_CREDENTIAL',
                        'CATALOG_CREDENTIAL',
                        'CONFIRM',
                        'BOOLEAN',
                        'PROJECT',
                        'RECIPE',
                        'HTTP_TARGET',
                    ].includes(slot.kind)
                "
                :id="ids + '-' + index"
                :value="bindings[slot.key] || ''"
                @change="bind(slot, $event)"
            >
                <option value="">请选择</option>
                <option
                    v-for="[value, text] in options[optionKind(slot)] ?? []"
                    :key="value"
                    :value="value"
                >
                    {{ text }}
                </option>
            </select>
            <template
                v-else-if="
                    ['JSON', 'SCRIPT', 'DEVICE_POLICY'].includes(slot.kind)
                "
            >
                <select
                    v-if="slot.kind === 'DEVICE_POLICY' && !bindings[slot.key]"
                    aria-label="选择测试设备生成安装策略"
                    @change="useDevice(slot, $event)"
                >
                    <option value="">选择测试设备生成安装策略</option>
                    <option
                        v-for="device in testDevices"
                        :key="device.id"
                        :value="device.id"
                    >
                        {{ device.name }}
                    </option>
                </select>
                <textarea
                    :id="ids + '-' + index"
                    rows="5"
                    autocomplete="off"
                    spellcheck="false"
                    :value="bindings[slot.key] ?? ''"
                    @input="bind(slot, $event)"
                ></textarea>
            </template>
            <template v-else>
                <input
                    :id="ids + '-' + index"
                    :list="ids + '-list-' + index"
                    autocomplete="off"
                    spellcheck="false"
                    :value="bindings[slot.key] ?? ''"
                    @input="bind(slot, $event)"
                />
                <datalist
                    v-if="options[slot.kind]"
                    :id="ids + '-list-' + index"
                >
                    <option
                        v-for="[value, text] in options[slot.kind]"
                        :key="value + text"
                        :value="value"
                    >
                        {{ text }}
                    </option>
                </datalist>
            </template>
            <small
                v-if="
                    !loading &&
                    ['RECIPE', 'PROJECT', 'HTTP_TARGET'].includes(slot.kind) &&
                    !options[optionKind(slot)]?.length
                "
                >没有可用选项，请先在目标环境创建对应配置。</small
            >
        </div>
    </section>
</template>
<style scoped>
.binding {
    display: grid;
    min-width: 0;
    gap: 6px;
    padding: 12px 0;
    border-top: 1px solid #dbe7ea;
}
.binding small {
    font-weight: 400;
    color: #526977;
}
.binding strong {
    color: #aa2936;
}
.binding.missing :is(input, textarea, select) {
    border-color: #aa2936;
}
.binding :is(input, textarea, select) {
    width: 100%;
    min-width: 0;
}
.binding textarea {
    font: 13px/1.5 monospace;
    resize: vertical;
}
</style>
