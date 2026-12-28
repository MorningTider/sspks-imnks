<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import { readWorkflow } from "../api/upstreamWorkflow";
import {
    resourceFetchPolicy,
    type PolicyScope,
    type ResourceFetchPolicy,
    type ResourceFetchSettings,
} from "../api/resourceFetch";
import {
    activeStrategies,
    availableStrategies,
    budgetError,
    fetchNodes,
    fieldGroups,
    scopeName,
    strategyLabel,
} from "../utils/resourceFetch";
import { confirmAdmin } from "../utils/adminConfirmation";

const props = defineProps<{ initialProjectId?: string }>();
type Field = keyof ResourceFetchSettings;
const scopes: PolicyScope[] = ["global", "project", "node"];
const scope = ref<PolicyScope>(props.initialProjectId ? "project" : "global");
const projectId = ref(props.initialProjectId ?? "");
const nodeId = ref("");
const projects = ref<BuildProject[]>([]);
const nodes = ref<ReturnType<typeof fetchNodes>>([]);
const policy = ref<ResourceFetchPolicy>();
const draft = ref<Partial<ResourceFetchSettings>>({});
const saving = ref(false);
const loading = ref(false);
const busy = computed(() => saving.value || loading.value);
const error = ref("");
const message = ref("");
const combinations = availableStrategies();
const target = computed(() => ({
    projectId: scope.value === "global" ? undefined : projectId.value,
    nodeId: scope.value === "node" ? nodeId.value : undefined,
}));
const dirty = computed(() => {
    if (!policy.value) return false;
    const original = policy.value.overrides;
    return (
        Object.keys(draft.value).length !== Object.keys(original).length ||
        (Object.keys(draft.value) as Field[]).some(
            (key) =>
                JSON.stringify(original[key]) !==
                JSON.stringify(draft.value[key]),
        )
    );
});

const effective = computed(() => {
    if (!policy.value) return;
    return dirty.value
        ? { ...policy.value.inherited, ...draft.value }
        : policy.value.effective;
});
const orderIndex = computed(() =>
    combinations.findIndex(
        (order) => order.join() === effective.value?.strategies.join(),
    ),
);
const invalid = computed(() =>
    effective.value ? budgetError(effective.value) : "",
);
function apply(value: ResourceFetchPolicy) {
    policy.value = value;
    draft.value = { ...value.overrides };
}
async function load() {
    loading.value = true;
    policy.value = undefined;
    message.value = error.value = "";
    try {
        if (scope.value !== "global") {
            projects.value = (await listBuildProjects()) ?? [];
            if (!projects.value.some((item) => item.id === projectId.value)) {
                projectId.value = "";
                nodeId.value = "";
                nodes.value = [];
                return;
            }
            if (scope.value === "node") {
                const workflow = await readWorkflow(projectId.value);
                nodes.value = workflow?.revision
                    ? fetchNodes(workflow.steps)
                    : [];
                if (!nodes.value.some((item) => item.id === nodeId.value)) {
                    nodeId.value = "";
                    return;
                }
            }
        }
        apply(await resourceFetchPolicy(target.value));
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "读取策略失败。";
    } finally {
        loading.value = false;
    }
}
async function selectScope(
    next: PolicyScope,
    project = projectId.value,
    node = "",
    select?: HTMLSelectElement,
) {
    if (busy.value) return;
    if (
        dirty.value &&
        !(await confirmAdmin({
            title: "放弃未保存的更改？",
            message: "切换或刷新会重新读取策略。",
            confirmLabel: "放弃更改",
        }))
    ) {
        if (select)
            select.value =
                select.id === "fetch-project" ? projectId.value : nodeId.value;
        return;
    }
    scope.value = next;
    projectId.value = project;
    nodeId.value = node;
    await load();
}
function changeSelection(event: Event) {
    const select = event.target as HTMLSelectElement;
    if (select.id === "fetch-project")
        return selectScope(scope.value, select.value, "", select);
    return selectScope(scope.value, projectId.value, select.value, select);
}
function overridden(key: Field) {
    return Object.hasOwn(draft.value, key);
}
function source(key: Field) {
    if (!dirty.value) return scopeName[policy.value!.sources[key]];
    return scopeName[
        overridden(key) ? scope.value : policy.value!.inheritedSources[key]
    ];
}
function actionLabel(key: Field) {
    if (!overridden(key)) return key === "strategies" ? "覆盖顺序" : "覆盖";
    return scope.value === "global" ? "恢复默认" : "恢复继承";
}
function toggle(key: Field) {
    message.value = error.value = "";
    if (overridden(key)) delete draft.value[key];
    else Object.assign(draft.value, { [key]: effective.value![key] });
}
function reset() {
    draft.value = {};
    message.value = error.value = "";
}
function update(key: Field, event: Event) {
    const control = event.target as HTMLInputElement | HTMLSelectElement;
    const value = control.value;
    message.value = error.value = "";
    if (key === "strategies") {
        draft.value.strategies = combinations[Number(value)];
        return;
    }
    Object.assign(draft.value, {
        [key]:
            key === "backoff"
                ? value
                : control.type === "number"
                  ? value === ""
                      ? ""
                      : Number(value)
                  : value === "true",
    });
}
async function save() {
    if (busy.value || !dirty.value || invalid.value) return;
    saving.value = true;
    error.value = message.value = "";
    try {
        apply(await resourceFetchPolicy(target.value, draft.value));
        message.value =
            "已保存" +
            scopeName[scope.value] +
            "策略，Worker 下次领取任务时生效。";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "保存策略失败。";
    } finally {
        saving.value = false;
    }
}
onMounted(load);
</script>
<template>
    <section class="card fetch-policy">
        <header>
            <h2>资源获取策略</h2>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="selectScope(scope, projectId, nodeId)"
            >
                重新读取
            </button>
        </header>
        <p class="muted">
            逐项采用节点、项目、全局中最具体的设置。未覆盖的字段会随上级变化。定时检查规则在「定时检查与发现」和项目流水线中设置。
        </p>
        <div class="selectors">
            <div class="scope" role="group" aria-label="配置范围">
                <button
                    type="button"
                    v-for="level in scopes"
                    :key="level"
                    :disabled="busy"
                    :class="{ secondary: scope !== level }"
                    :aria-pressed="scope === level"
                    @click="scope !== level && selectScope(level)"
                >
                    {{ scopeName[level] }}
                </button>
            </div>
            <label v-if="scope !== 'global'"
                >项目
                <select
                    id="fetch-project"
                    :value="projectId"
                    :disabled="busy"
                    @change="changeSelection"
                >
                    <option value="">选择项目</option>
                    <option
                        v-for="project in projects"
                        :key="project.id"
                        :value="project.id"
                    >
                        {{ project.name }}
                    </option>
                </select>
            </label>
            <label v-if="scope === 'node'"
                >已保存的流水线节点
                <select
                    id="fetch-node"
                    :value="nodeId"
                    :disabled="busy || !nodes.length"
                    @change="changeSelection"
                >
                    <option value="">选择节点</option>
                    <option
                        v-for="node in nodes"
                        :key="node.id"
                        :value="node.id"
                    >
                        {{ node.name }}
                    </option>
                </select>
            </label>
        </div>
        <p v-if="loading" role="status">正在读取配置…</p>
        <p
            v-else-if="!error && scope !== 'global' && !projects.length"
            class="muted"
        >
            请先添加项目。
        </p>
        <p
            v-else-if="!error && scope === 'node' && projectId && !nodes.length"
            class="muted"
        >
            此项目暂无可配置的节点。请在流水线中保存应用构建、SPK
            构建、组包或脚本节点。
        </p>
        <form v-if="policy && effective" @submit.prevent="save">
            <fieldset :disabled="busy">
                <section v-for="group in fieldGroups" :key="group.title">
                    <h3>{{ group.title }}</h3>
                    <p class="muted">{{ group.help }}</p>
                    <div
                        class="fields"
                        :class="{ six: group.fields.length === 6 }"
                    >
                        <div
                            v-for="[key, title, min, max] in group.fields"
                            :key="key"
                        >
                            <label
                                >{{ title }}
                                <input
                                    v-if="min !== undefined"
                                    :aria-label="title"
                                    type="number"
                                    required
                                    :min="min"
                                    :max="max"
                                    :value="effective[key]"
                                    :disabled="
                                        scope !== 'global' && !overridden(key)
                                    "
                                    @input="update(key, $event)"
                                />
                                <select
                                    v-else
                                    :aria-label="title"
                                    :value="String(effective[key])"
                                    :disabled="
                                        scope !== 'global' && !overridden(key)
                                    "
                                    @change="update(key, $event)"
                                >
                                    <template v-if="key === 'backoff'"
                                        ><option value="exponential">
                                            逐次翻倍
                                        </option>
                                        <option value="fixed">
                                            固定间隔
                                        </option></template
                                    >
                                    <template v-else
                                        ><option value="true">开启</option>
                                        <option value="false">
                                            关闭
                                        </option></template
                                    >
                                </select>
                            </label>
                            <div class="origin">
                                <span>{{ source(key) }}</span>
                                <button
                                    v-if="scope !== 'global' || overridden(key)"
                                    type="button"
                                    class="secondary"
                                    :aria-label="
                                        title + ' · ' + actionLabel(key)
                                    "
                                    @click="toggle(key)"
                                >
                                    {{ actionLabel(key) }}
                                </button>
                            </div>
                        </div>
                    </div>
                </section>
                <section>
                    <h3>Git 获取顺序</h3>
                    <p class="muted">
                        实际步骤受开关和仓库能力限制。开启续传且有未完成的批次时，Worker
                        优先续传。完整性校验始终开启。
                    </p>
                    <label class="fetch-order">
                        <select
                            aria-label="Git 获取顺序"
                            :value="orderIndex"
                            :disabled="
                                scope !== 'global' && !overridden('strategies')
                            "
                            @change="update('strategies', $event)"
                        >
                            <option
                                v-for="(order, index) in combinations"
                                :key="index"
                                :value="index"
                            >
                                {{ strategyLabel(order) }}
                            </option>
                        </select>
                    </label>
                    <div class="origin">
                        <span>{{ source("strategies") }}</span>
                        <button
                            type="button"
                            class="secondary"
                            v-if="
                                scope !== 'global' || overridden('strategies')
                            "
                            @click="toggle('strategies')"
                        >
                            {{ actionLabel("strategies") }}
                        </button>
                    </div>
                    <p class="preview">
                        <b>{{ dirty ? "保存后" : "当前" }}启用</b>
                        {{ strategyLabel(activeStrategies(effective)) }}
                    </p>
                </section>
                <footer>
                    <button type="submit" :disabled="!dirty || !!invalid">
                        {{
                            saving
                                ? "正在保存…"
                                : "保存" + scopeName[scope] + "策略"
                        }}
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!Object.keys(draft).length"
                        @click="reset"
                    >
                        {{
                            scope === "global" ? "全部恢复默认" : "全部恢复继承"
                        }}
                    </button>
                    <span v-if="dirty">有未保存的更改</span>
                </footer>
            </fieldset>
            <p v-if="invalid" class="error" role="alert">{{ invalid }}</p>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="message" role="status">{{ message }}</p>
    </section>
</template>
<style scoped>
.fetch-policy,
fieldset {
    min-width: 0;
}
fieldset {
    border: 0;
    padding: 0;
    margin: 0;
}
header,
.selectors,
.scope,
footer,
.origin {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 10px;
}
header {
    margin-bottom: 12px;
}
.fetch-policy {
    container-type: inline-size;
}
header h2 {
    margin: 0 auto 0 0;
}
.selectors {
    align-items: end;
    padding: 14px;
    background: #f3f8f8;
    border-radius: 8px;
}
.selectors label {
    flex: 1 1 220px;
}
section section {
    border-bottom: 1px solid #dce9e9;
    padding: 18px 0;
}
h3 {
    margin: 0;
    font-size: 16px;
}
p {
    font-size: 14px;
    line-height: 1.6;
    margin: 10px 0 16px;
}
.fields {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: 14px 18px;
}
.fields.six {
    grid-template-columns: repeat(3, minmax(0, 1fr));
}
@container (min-width:1130px) {
    .fields.six {
        grid-template-columns: repeat(6, minmax(0, 1fr));
    }
}
@container (max-width:740px) {
    .fields {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width:555px) {
    .fields.six {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width:365px) {
    .fields,
    .fields.six {
        grid-template-columns: minmax(0, 1fr);
    }
    .selectors {
        padding: 10px;
    }
    .scope {
        gap: 5px;
    }
    .fetch-policy .scope button {
        padding-inline: 8px;
    }
}
label {
    display: grid;
    gap: 7px;
    font-size: 14px;
    min-width: 0;
}
.fields > div {
    min-width: 0;
    display: grid;
    grid-template-rows: 1fr auto;
}
.fields label {
    align-content: end;
}
.fetch-order {
    max-width: 34rem;
}
@supports (grid-template-rows: subgrid) {
    .fields > div {
        grid-row: span 2;
        grid-template-rows: subgrid;
        row-gap: 0;
    }
}
select,
input {
    width: 100%;
    min-width: 0;
    height: 40px;
}
select:disabled,
input:disabled {
    opacity: 1;
    background: #f3f6f6;
    color: #41585e;
}
.origin {
    font-size: 12px;
    color: #536975;
    min-height: 28px;
    gap: 8px;
    margin-top: 5px;
}
.origin button {
    padding: 2px 7px;
    font-size: 12px;
    min-height: 24px;
}
.preview {
    margin: 10px 0 0;
    padding: 10px 14px;
    border-radius: 6px;
    color: #125e59;
    background: #eef8f6;
    overflow-wrap: anywhere;
}
.preview b {
    margin-right: 10px;
}
footer {
    padding-top: 16px;
    font-size: 14px;
}
</style>
