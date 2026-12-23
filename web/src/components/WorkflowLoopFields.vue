<script setup lang="ts">
import { validArchitecture } from "../utils/dsmTarget";
import { readInfoField } from "../utils/packageInfo";
import { computed, ref } from "vue";
import type { PipelineRevision } from "../api/buildTasks";
import type { WorkflowCall, WorkflowValuePort } from "../api/upstreamWorkflow";
import WorkflowChangelogFields from "./WorkflowChangelogFields.vue";

export type LoopMode = "LIST" | "COUNT" | "UNTIL";
export type LoopPort = WorkflowValuePort & { stepId: string; label: string };

const props = defineProps<{
    call: WorkflowCall;
    mode: LoopMode;
    outputs: LoopPort[];
    inputs: LoopPort[];
    path: string[];
    revisions?: PipelineRevision[];
    closed?: boolean;
    readonly?: boolean;
}>();

const emit = defineEmits<{
    apply: [mode: LoopMode, call: WorkflowCall];
    cancel: [];
    expand: [];
}>();

const builds = computed(() =>
    (props.call.steps ?? []).filter(
        (step) =>
            step.kind === "BUILD_APPLICATION" || step.kind === "PACKAGE_SPK",
    ),
);
const releaseLoop = computed(() => builds.value.length > 0);
// 与架构修订一样，只有应用循环属性时才写回节点设置。
const packages = ref(
    builds.value
        .filter((node) => node.kind === "PACKAGE_SPK")
        .map((node) => ({ ...node, settings: { ...node.settings } })),
);
const mode = ref<LoopMode>(releaseLoop.value ? "LIST" : props.mode);
const count = ref(props.call.times ?? 2);
const parallelism = ref(props.call.concurrency ?? 1);
const input = ref(bindingKey(props.call.input));
const output = ref(bindingKey(props.call.output));
const list = ref(JSON.stringify(props.call.argument ?? [], null, 2));
const error = ref("");
const architectures = computed(() => {
    if (!releaseLoop.value) return [];
    try {
        const parsed: unknown = JSON.parse(list.value);
        if (
            !Array.isArray(parsed) ||
            !parsed.length ||
            parsed.some((item) => !validArchitecture(item)) ||
            new Set(parsed).size !== parsed.length
        )
            return [];
        return parsed as string[];
    } catch {
        return [];
    }
});
const recipes = ref<Record<string, string>>(
    Object.fromEntries(
        builds.value.flatMap((node) =>
            (node.settings?.variants ?? []).map(
                ({ architecture, revision }) => [
                    node.id + "/" + architecture,
                    revision,
                ],
            ),
        ),
    ),
);

function revisionOptions(kind: string, architecture: string) {
    return (props.revisions ?? []).filter((item) =>
        kind === "BUILD_APPLICATION"
            ? item.template !== "package" && item.schemaVersion >= 4
            : item.template === "package" &&
              readInfoField(item.packageInfo ?? "", "arch")
                  .toLowerCase()
                  .split(/\s+/)
                  .some(
                      (value) => value === architecture || value === "noarch",
                  ),
    );
}

const possibleOutputs = computed(() =>
    props.outputs.filter((item) =>
        mode.value === "UNTIL"
            ? item.type === "BOOLEAN"
            : !["ARCHIVE", "SOURCE_ARCHIVE", "RELEASE"].includes(item.type),
    ),
);
const possibleInputs = computed(() =>
    props.inputs.filter((item) => item.type === "JSON"),
);

function bindingKey(value: WorkflowCall["input"] | LoopPort) {
    if (!value) return "";
    return value.stepId + "/" + ("output" in value ? value.output : value.name);
}

function selectOutput() {
    if (
        !possibleOutputs.value.some((item) => bindingKey(item) === output.value)
    )
        output.value = "";
}

function portBinding(port?: LoopPort) {
    return port ? { stepId: port.stepId, output: port.name } : null;
}

function apply() {
    error.value = "";
    const selectedInput = possibleInputs.value.find(
        (item) => bindingKey(item) === input.value,
    );
    const selectedOutput = possibleOutputs.value.find(
        (item) => bindingKey(item) === output.value,
    );
    let argument = props.call.argument ?? null;
    if (mode.value === "LIST" && !selectedInput) {
        try {
            argument = JSON.parse(list.value);
        } catch {
            error.value = "请填写有效的 JSON 数组。";
            return;
        }
        if (!Array.isArray(argument) || argument.length > 256) {
            error.value = "请输入最多 256 项的 JSON 数组。";
            return;
        }
    }
    if (mode.value === "UNTIL" && !selectedOutput) {
        error.value = "请选择用于结束循环的布尔输出。";
        return;
    }
    let steps = props.call.steps;
    if (releaseLoop.value) {
        if (
            !architectures.value.length ||
            builds.value.some((node) =>
                architectures.value.some(
                    (architecture) =>
                        !recipes.value[node.id + "/" + architecture],
                ),
            )
        ) {
            error.value =
                "请填写不同的目标架构，并为每项选择已审批的构建和打包配置。";
            return;
        }
        steps = (steps ?? []).map((node) => {
            if (node.kind === "VERIFY_SPK")
                return {
                    ...node,
                    targetArchitecture: null,
                    settings: node.settings?.checks
                        ? {
                              ...node.settings,
                              checks: {
                                  ...node.settings.checks,
                                  targetModel: null,
                              },
                          }
                        : node.settings,
                };
            if (!builds.value.some(({ id }) => id === node.id)) return node;
            const pack = packages.value.find((item) => item.id === node.id);
            return {
                ...node,
                settings: {
                    ...(pack ?? node).settings,
                    variants: architectures.value.map((architecture) => ({
                        architecture,
                        revision: recipes.value[node.id + "/" + architecture],
                    })),
                },
            };
        });
    }
    emit("apply", mode.value, {
        ...props.call,
        steps,
        projectId: null,
        input: mode.value === "LIST" ? portBinding(selectedInput) : null,
        argument: mode.value === "LIST" && !selectedInput ? argument : null,
        output: portBinding(selectedOutput),
        concurrency: mode.value === "LIST" ? parallelism.value : 1,
        times: mode.value === "LIST" ? 1 : count.value,
        untilTrue: mode.value === "UNTIL",
    });
}
</script>

<template>
    <h3>循环属性</h3>
    <p class="loop-path">{{ path.join(" → ") }}</p>
    <form class="loop-fields" @submit.prevent="apply">
        <fieldset :disabled="readonly">
            <label>
                循环方式
                <select
                    v-model="mode"
                    :disabled="releaseLoop"
                    @change="selectOutput"
                >
                    <option value="LIST">遍历列表</option>
                    <option value="COUNT">固定次数</option>
                    <option value="UNTIL">满足条件时结束</option>
                </select>
            </label>
            <template v-if="mode === 'LIST'">
                <label v-if="possibleInputs.length && !releaseLoop">
                    列表来源
                    <select v-model="input">
                        <option value="">填写列表</option>
                        <option
                            v-for="port in possibleInputs"
                            :key="bindingKey(port)"
                            :value="bindingKey(port)"
                        >
                            {{ port.label }}
                        </option>
                    </select>
                </label>
                <label v-if="!input">
                    列表（JSON）
                    <textarea
                        v-model="list"
                        rows="3"
                        spellcheck="false"
                        required
                    />
                </label>
                <label>
                    并发数
                    <input
                        v-model.number="parallelism"
                        type="number"
                        required
                        min="1"
                        max="16"
                    />
                </label>
            </template>
            <label v-else>
                {{ mode === "UNTIL" ? "最多执行次数" : "执行次数" }}
                <input
                    v-model.number="count"
                    type="number"
                    required
                    min="1"
                    max="256"
                />
            </label>
            <template v-if="releaseLoop">
                <WorkflowChangelogFields
                    v-for="pack in packages"
                    :key="pack.id"
                    :step="pack"
                    in-loop
                />
                <fieldset
                    v-for="architecture in architectures"
                    :key="architecture"
                    class="loop-variant"
                >
                    <legend>{{ architecture }}</legend>
                    <label v-for="node in builds" :key="node.id">
                        {{
                            node.name ||
                            (node.kind === "BUILD_APPLICATION"
                                ? "构建与测试"
                                : "生成 SPK")
                        }}
                        <select
                            v-model="recipes[node.id + '/' + architecture]"
                            required
                        >
                            <option value="">选择已审批的配置</option>
                            <option
                                v-for="item in revisionOptions(
                                    node.kind,
                                    architecture,
                                )"
                                :key="item.id"
                                :value="item.id"
                            >
                                {{ item.template }} · {{ item.id.slice(0, 8) }}
                            </option>
                        </select>
                    </label>
                </fieldset>
                <small
                    >每轮用当前架构校验套件。全部通过后，审批和发布接收这组
                    SPK。</small
                >
            </template>
            <label v-else>
                {{
                    mode === "UNTIL"
                        ? "结束条件（输出为 true 时退出）"
                        : "每轮输出（可选）"
                }}
                <select v-model="output" :required="mode === 'UNTIL'">
                    <option value="">
                        {{ mode === "UNTIL" ? "请选择布尔输出" : "不指定输出" }}
                    </option>
                    <option
                        v-for="port in possibleOutputs"
                        :key="bindingKey(port)"
                        :value="bindingKey(port)"
                    >
                        {{ port.label }}
                    </option>
                </select>
            </label>
        </fieldset>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <small
            >节点通过 SPK_INPUTS 读取本轮 input、item、index、count 和
            previous。</small
        >
        <div class="loop-actions">
            <button v-if="!readonly" type="submit">
                {{ closed ? "应用循环属性" : "创建循环" }}
            </button>
            <button
                v-if="closed"
                type="button"
                class="secondary"
                @click="emit('expand')"
            >
                查看循环路径
            </button>
            <button
                v-if="!readonly"
                type="button"
                class="secondary"
                @click="emit('cancel')"
            >
                {{ closed ? "取消循环并保留节点" : "取消拉线" }}
            </button>
        </div>
    </form>
</template>

<style scoped>
.loop-path {
    color: #875712;
    font-weight: 650;
    overflow-wrap: anywhere;
}
.loop-fields,
.loop-fields fieldset,
.loop-fields label {
    display: grid;
    min-width: 0;
    gap: 10px;
}
.loop-fields > fieldset {
    margin: 0;
    padding: 0;
    border: 0;
}
.loop-variant {
    border: 1px solid #c5d9dd;
    border-radius: 8px;
    margin: 0;
    padding: 8px;
}
.loop-fields small {
    color: #49607a;
}
.loop-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
}
</style>
