<script setup lang="ts">
import { computed, ref } from "vue";
import type { ReleaseAsset } from "../api/buildTasks";
import type { ReleaseSetup } from "../api/upstreamWorkflow";
import UpstreamSpkPattern from "./UpstreamSpkPattern.vue";

const props = defineProps<{
    tag: string;
    assets: ReleaseAsset[];
    savedPattern?: string | null;
    busy: boolean;
    manualApproval?: boolean;
}>();
const emit = defineEmits<{ enable: [release: ReleaseSetup] }>();

// 与 ReleaseSpkSelector 相同，变量取标签末尾的点分数字版本。
const version = props.tag.match(/[0-9]+(?:\.[0-9]+)+$/)?.[0];
function matches(name: string, rule: string) {
    const lower = name.toLowerCase();
    const pattern = rule.toLowerCase();
    if (!pattern.includes("{version}")) return lower.endsWith(pattern);
    return !!version && lower === pattern.replace("{version}", version);
}
function suggestPattern(name: string) {
    if (!version || !name.includes(version)) return name;
    const parts = name.split(version);
    if (parts.length !== 2 || /\d$/.test(parts[0]) || /^\d/.test(parts[1]))
        return "";
    return parts.join("{version}");
}

const choices = props.assets.filter((asset) =>
    matches(asset.name, props.savedPattern ?? ""),
);
const assetName = ref(choices.length === 1 ? choices[0].name : "");
const selected = computed(() =>
    choices.find((asset) => asset.name === assetName.value),
);
const pattern = ref(props.savedPattern || suggestPattern(assetName.value));
const packageId = ref("");
const validId = computed(() =>
    /^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$/.test(packageId.value),
);
const confirmed = ref(false);

function resetConfirmation() {
    confirmed.value = false;
}

function selectAsset() {
    pattern.value = props.savedPattern || suggestPattern(assetName.value);
    resetConfirmation();
}

const issue = computed(() => {
    if (!choices.length) return "没有符合项目规则的 SPK，请核对项目配置。";
    if (props.savedPattern && choices.length > 1)
        return "项目规则匹配了多个 SPK，请先编辑项目，指定唯一的架构和文件。";
    if (!selected.value) return "请选择与目标 DSM 和处理器架构相符的 SPK。";
    if (!/^sha256:[a-fA-F0-9]{64}$/.test(selected.value.digest ?? ""))
        return "此附件缺少有效的 SHA-256 摘要，无法自动发布。";
    const rule = pattern.value;
    if (
        rule.length > 128 ||
        !/^[a-z0-9._-]*(?:\{version\}[a-z0-9._-]*)?\.spk$/i.test(rule)
    )
        return "请填写有效的 SPK 文件名规则。";
    const matching = choices.filter((asset) => matches(asset.name, rule));
    if (matching.length !== 1 || matching[0].name !== selected.value.name)
        return "规则必须唯一匹配所选 SPK，请核对版本和架构。";
    return "";
});

function enable() {
    if (
        props.busy ||
        issue.value ||
        !confirmed.value ||
        !validId.value ||
        !selected.value?.digest
    )
        return;
    emit("enable", {
        packageId: packageId.value,
        ref: props.tag,
        assetName: selected.value.name,
        digest: selected.value.digest,
        pattern: pattern.value,
    });
}
</script>

<template>
    <form class="release" @submit.prevent="enable">
        <fieldset :disabled="busy">
            <label v-if="choices.length">
                Release 附件 · {{ tag }}
                <select v-model="assetName" required @change="selectAsset">
                    <option value="" disabled>选择 SPK 文件</option>
                    <option
                        v-for="asset in choices"
                        :key="asset.name"
                        :value="asset.name"
                    >
                        {{ asset.name }}
                    </option>
                </select>
            </label>
            <code v-if="selected?.digest">{{ selected.digest }}</code>
            <p v-if="savedPattern">
                沿用项目附件规则 <code>{{ savedPattern }}</code>
            </p>
            <UpstreamSpkPattern
                v-else-if="selected"
                v-model="pattern"
                @update:model-value="resetConfirmation"
                required
            />
            <p v-if="issue" role="status">{{ issue }}</p>
            <label>
                预期套件 ID
                <input
                    v-model.trim="packageId"
                    @input="resetConfirmation"
                    maxlength="128"
                    required
                    :aria-invalid="!!packageId && !validId"
                />
                <small
                    >请按 SPK 内 INFO 的 package
                    字段填写，校验不一致时停止发布。</small
                >
                <small v-if="packageId && !validId" class="error" role="alert">
                    以英文字母或数字开头，可包含点、下划线和连字符。
                </small>
            </label>
            <p>
                首次运行立即入队。之后按相同规则获取新版 SPK，校验摘要和套件
                ID，{{ manualApproval ? "人工" : "自动" }}审批通过后发布。
            </p>
            <label class="confirm">
                <input
                    type="checkbox"
                    v-model="confirmed"
                    required
                    :disabled="!!issue || !validId"
                />
                我已核对来源和架构，确认有权再分发此套件并启用{{
                    manualApproval ? "人工审批" : "自动发布"
                }}。
            </label>
            <button type="submit" :disabled="!!issue || !validId || !confirmed">
                {{
                    manualApproval
                        ? "启用人工审批并立即运行"
                        : "启用自动发布并立即运行"
                }}
            </button>
        </fieldset>
    </form>
</template>

<style scoped>
.release fieldset,
.release label {
    display: grid;
    gap: 12px;
    min-width: 0;
}
.release fieldset {
    border: 0;
    padding: 0;
    margin: 0;
}
.release label {
    gap: 6px;
}
.release p {
    margin: 0;
}
.release code {
    overflow-wrap: anywhere;
}
.release select,
.release input {
    min-width: 0;
    max-width: 100%;
}
.release .confirm {
    display: flex;
    align-items: center;
}
.release button {
    justify-self: start;
}
</style>
