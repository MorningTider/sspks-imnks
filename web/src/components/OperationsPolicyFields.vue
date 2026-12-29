<script setup lang="ts">
import { computed } from "vue";
import type { OperationsPolicy, OperationLimits } from "../api/automation";
import type { AutomationSection } from "../utils/automationSections";

const props = defineProps<{
    section: AutomationSection;
    limits: OperationLimits;
    saved?: OperationsPolicy;
}>();
const emit = defineEmits<{ restore: [] }>();
const policy = defineModel<OperationsPolicy>({ required: true });
const MiB = 1024 * 1024;
const flags = computed(() =>
    props.section === "publishing"
        ? "synologyDependenciesEnabled"
        : "toolchainPublicEnabled",
);
const groups = computed(() => {
    if (props.section === "monitoring")
        return [
            {
                title: "后台轮询",
                note: "任务完成后开始计时。更改间隔不会中断正在执行的检查或通知投递。",
                fields: [
                    ["warningPollMs", "告警检查间隔（秒）", 1000, 5, 3600],
                    [
                        "webhookPollMs",
                        "Webhook 投递检查间隔（秒）",
                        1000,
                        5,
                        3600,
                    ],
                ],
            },
        ] as const;
    if (props.section !== "catalogPolicy") return [];
    return [
        {
            title: "版本目录缓存",
            note: "两个期限都从核验成功时算起。离线时限填 0 可禁止复用过期记录。主动重新检测始终联网。",
            fields: [
                ["toolchainCacheMinutes", "缓存有效期（分钟）", 1, 1, 1440],
                ["toolchainOfflineHours", "离线复用时限（小时）", 1, 0, 168],
            ],
        },
        {
            title: "归档上传",
            note: "每个新归档单独计量。调整限额不会删除现有文件。",
            fields: [
                [
                    "imageArchiveBytes",
                    "镜像归档上限（MiB）",
                    MiB,
                    1,
                    props.limits.imageArchiveBytes / MiB,
                ],
                [
                    "dependencyUploadBytes",
                    "依赖归档上限（MiB）",
                    MiB,
                    1,
                    props.limits.dependencyUploadBytes / MiB,
                ],
            ],
        },
    ] as const;
});
type NumberField = Exclude<
    keyof OperationLimits,
    "toolchainPublicEnabled" | "synologyDependenciesEnabled"
>;

function changeNumber(key: NumberField, divisor: number, event: Event) {
    const input = event.target as HTMLInputElement;
    const scaled = input.valueAsNumber * divisor;
    // 秒保留三位小数，消除毫秒换算误差。输入精度超过步长时交给表单提示。
    policy.value[key] =
        input.value === ""
            ? null
            : divisor === 1000 && !input.validity?.stepMismatch
              ? Math.round(scaled)
              : scaled;
}
function retainedLimit(key: NumberField, max: number, divisor: number) {
    const saved = props.saved?.[key];
    return (
        saved != null && policy.value[key] === saved && saved / divisor > max
    );
}
function restoreGroup() {
    for (const group of groups.value)
        for (const [key] of group.fields) policy.value[key] = null;
    if (props.section !== "monitoring") policy.value[flags.value] = null;
    emit("restore");
}
</script>

<template>
    <div class="operations">
        <section v-if="section !== 'monitoring'">
            <h3>
                {{
                    section === "publishing"
                        ? "群晖官方依赖查询"
                        : "公开工具版本查询"
                }}
            </h3>
            <div class="options">
                <label
                    >查询策略
                    <select v-model="policy[flags]">
                        <option :value="null">
                            沿用部署（{{ limits[flags] ? "开启" : "关闭" }}）
                        </option>
                        <option :value="true" :disabled="!limits[flags]">
                            {{ limits[flags] ? "开启" : "开启（部署已禁用）" }}
                        </option>
                        <option :value="false">关闭</option>
                    </select>
                </label>
                <p v-if="!limits[flags]">部署已关闭此项，平台无法开启。</p>
                <p v-else-if="section === 'publishing'">
                    当套件源缺少必需依赖时，查询群晖下载中心。关闭后仍会检查依赖是否齐全。
                </p>
                <p v-else>
                    关闭后，自动匹配仅使用符合条件的环境预设。已锁定的构建步骤保持原修订。
                </p>
            </div>
        </section>
        <section v-for="group in groups" :key="group.title">
            <h3>{{ group.title }}</h3>
            <p>{{ group.note }}</p>
            <div class="options">
                <label
                    v-for="[key, label, divisor, min, max] in group.fields"
                    :key="key"
                >
                    {{ label }}
                    <input
                        type="number"
                        :min="
                            divisor === MiB && policy[key] === saved?.[key]
                                ? 0
                                : min
                        "
                        :max="
                            retainedLimit(key, max, divisor) ? undefined : max
                        "
                        :disabled="max < min"
                        :step="
                            divisor === 1000
                                ? 0.001
                                : divisor === MiB &&
                                    policy[key] != null &&
                                    policy[key] === saved?.[key]
                                  ? 'any'
                                  : 1
                        "
                        :value="
                            policy[key] == null ? '' : policy[key]! / divisor
                        "
                        :placeholder="'沿用部署 · ' + limits[key] / divisor"
                        @input="changeNumber(key, divisor, $event)"
                    />
                    <small v-if="retainedLimit(key, max, divisor)"
                        >当前仅生效
                        {{ max }}
                        MiB。要调整此项，请填写不超过部署上限的值。</small
                    >
                    <small v-else-if="max < min"
                        >部署上限不足 1 MiB，沿用部署值。</small
                    >
                    <small v-else
                        >可填 {{ min }} – {{ Math.floor(max) }}，留空沿用部署值
                        {{ limits[key] / divisor }}</small
                    >
                </label>
            </div>
        </section>
        <button type="button" class="secondary" @click="restoreGroup">
            恢复本组部署默认值
        </button>
    </div>
</template>
<style scoped>
.operations {
    display: grid;
    gap: 18px;
    min-width: 0;
    margin: 12px 0 20px;
}
.operations section {
    border-bottom: 1px solid var(--line, #dae5e7);
    padding-bottom: 18px;
}
h3 {
    font-size: 15px;
    margin: 0 0 10px;
}
.options {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 260px), 1fr));
    gap: 16px;
    align-items: center;
}
label {
    display: grid;
    gap: 6px;
    min-width: 0;
}
small,
p {
    color: var(--muted, #526d78);
    font-size: 13px;
    line-height: 1.65;
}
p {
    margin: 0 0 10px;
}
.options p {
    margin: 0;
}
button {
    justify-self: start;
}
</style>
