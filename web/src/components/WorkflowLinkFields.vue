<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type {
    WorkflowDecision,
    WorkflowKind,
    WorkflowOutcome,
    WorkflowStep,
    WorkflowValuePort,
} from "../api/upstreamWorkflow";
import WorkflowDecisionFields from "./WorkflowDecisionFields.vue";

type Rule = WorkflowOutcome | "PREDICATE";
type Option = { value: Rule; label: string; disabled?: boolean };

const props = defineProps<{
    source: WorkflowStep;
    target: WorkflowStep;
    sourceTitle: string;
    targetTitle: string;
    ports: WorkflowValuePort[];
    carried: string[];
    consumesSource: boolean;
    allowsRecovery: boolean;
    allowsAny: boolean;
    readonly?: boolean;
    runStatus?: string;
    endpoints: { id: string; label: string; acceptsInput: boolean }[];
}>();

const emit = defineEmits<{
    apply: [
        rule: Rule,
        predicate: WorkflowDecision | null,
        join: "ALL" | "ANY" | null,
    ];
    remove: [];
    reconnect: [from: string, to: string];
}>();

const from = ref(props.source.id);
const to = ref(props.target.id);
const rule = ref<Rule>("SUCCEEDED");
const predicate = ref<WorkflowDecision | null>(null);
const join = ref<"ALL" | "ANY" | null>(null);
const selected = computed(
    () => props.target.routing?.predicates?.[props.source.id],
);
const sources = computed(() =>
    props.ports
        .filter((port) => ["STRING", "NUMBER", "BOOLEAN"].includes(port.type))
        .map((port) => ({
            ...port,
            label: port.name,
            stepId: props.source.id,
        })),
);
const options = computed<Option[]>(() => {
    const available: Option[] = [{ value: "SUCCEEDED", label: "成功后" }];
    const kind: WorkflowKind = props.source.kind;
    if (["IF", "GATE", "APPROVAL"].includes(kind)) {
        available.push(
            { value: "TRUE", label: kind !== "IF" ? "审批通过" : "条件成立" },
            {
                value: "FALSE",
                label: kind !== "IF" ? "审批拒绝" : "条件不成立",
            },
        );
    }
    if (["GATE", "APPROVAL"].includes(kind) && props.target.kind === "NOTIFY") {
        available.push({ value: "WAITING_APPROVAL", label: "待人工审批" });
    }
    if (props.allowsRecovery) {
        available.push(
            {
                value: "FAILED",
                label: "失败时",
                disabled:
                    props.consumesSource && !["HTTP", "NOTIFY"].includes(kind),
            },
            {
                value: "FINISHED",
                label: "结束后",
                disabled: props.consumesSource,
            },
        );
    }
    if (sources.value.length || selected.value)
        available.push({ value: "PREDICATE", label: "按输出判定" });
    return available;
});
const disabled = computed(
    () =>
        options.value.find((option) => option.value === rule.value)?.disabled ||
        (rule.value === "PREDICATE" && predicate.value?.expected == null) ||
        (join.value === "ANY" && !props.allowsAny),
);

watch(
    () =>
        [
            props.source.id,
            props.target.id,
            selected.value,
            props.target.conditions?.[props.source.id],
            props.target.routing?.join,
        ] as const,
    () => {
        rule.value = selected.value
            ? "PREDICATE"
            : (props.target.conditions?.[props.source.id] ?? "SUCCEEDED");
        predicate.value = selected.value
            ? JSON.parse(JSON.stringify(selected.value))
            : null;
        join.value = props.target.routing?.join ?? null;
    },
    { immediate: true },
);

function apply() {
    emit(
        "apply",
        rule.value,
        rule.value === "PREDICATE" ? predicate.value : null,
        join.value,
    );
}
</script>

<template>
    <h3>连线属性</h3>
    <p class="link-path">{{ sourceTitle }} → {{ targetTitle }}</p>
    <p v-if="runStatus" role="status">{{ runStatus }}</p>
    <dl class="link-summary">
        <dt>起点</dt>
        <dd>{{ sourceTitle }}</dd>
        <dt>终点</dt>
        <dd>{{ targetTitle }}</dd>
        <dt v-if="carried.length">传递数据</dt>
        <dd v-if="carried.length">{{ carried.join("、") }}</dd>
    </dl>
    <form class="link-fields" @submit.prevent="apply">
        <fieldset :disabled="readonly">
            <label>
                流转规则
                <select v-model="rule">
                    <option
                        v-for="option in options"
                        :key="option.value"
                        :value="option.value"
                        :disabled="option.disabled"
                    >
                        {{ option.label }}
                    </option>
                </select>
            </label>
            <WorkflowDecisionFields
                v-if="rule === 'PREDICATE'"
                v-model="predicate"
                :sources="sources"
            />
            <label v-if="target.after.length > 1">
                汇合规则
                <select v-model="join">
                    <option :value="null">每条入线都匹配</option>
                    <option value="ALL">全部参与分支成功</option>
                    <option value="ANY" :disabled="!allowsAny">
                        任一分支成功
                    </option>
                </select>
                <small v-if="!allowsAny"
                    >目标需要固定的前置数据或校验结果，所有必需输入就绪后才能执行。</small
                >
            </label>
        </fieldset>
        <div v-if="!readonly" class="link-actions">
            <button type="submit" :disabled="disabled">应用连线属性</button>
            <button type="button" class="secondary" @click="emit('remove')">
                删除连线
            </button>
        </div>
        <small v-if="!readonly">应用后，再点击「保存流水线」。</small>
    </form>
    <details v-if="!readonly" class="link-endpoints">
        <summary>更换起点或终点</summary>
        <form class="link-fields" @submit.prevent="emit('reconnect', from, to)">
            <label>
                新起点
                <select v-model="from">
                    <option
                        v-for="node in endpoints"
                        :key="node.id"
                        :value="node.id"
                    >
                        {{ node.label }}
                    </option>
                </select>
            </label>
            <label>
                新终点
                <select v-model="to">
                    <option
                        v-for="node in endpoints.filter(
                            (node) => node.acceptsInput,
                        )"
                        :key="node.id"
                        :value="node.id"
                    >
                        {{ node.label }}
                    </option>
                </select>
            </label>
            <small>改接后请检查流转规则和输入绑定。</small>
            <button
                type="submit"
                class="secondary"
                :disabled="
                    from === to || (from === source.id && to === target.id)
                "
            >
                应用端点
            </button>
        </form>
    </details>
</template>

<style scoped>
.link-path {
    margin: 0;
    color: #08776d;
    font-weight: 650;
    overflow-wrap: anywhere;
}
.link-summary {
    display: grid;
    grid-template-columns: max-content minmax(0, 1fr);
    gap: 8px 11px;
    margin: 16px 0;
}
.link-summary dt {
    color: #49607a;
}
.link-summary dd {
    margin: 0;
    overflow-wrap: anywhere;
}
.link-fields,
.link-fields fieldset,
.link-fields label {
    display: grid;
    min-width: 0;
    gap: 10px;
}
.link-fields > fieldset {
    margin: 0;
    padding: 0;
    border: 0;
}
.link-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
}
.link-endpoints summary {
    margin: 8px 0;
    cursor: pointer;
    color: #215957;
    font-weight: 600;
}
.link-fields small {
    color: #49607a;
}
</style>
