<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import type { BindingField, BindingRevision } from "../types/trustedBindings";
import { editable, useTrustedBindings } from "../utils/useTrustedBindings";
import { formatDateTime } from "../utils/dateTime";

const emit = defineEmits<{ dirty: [value: boolean] }>();
const {
    rows,
    detail,
    active,
    draft,
    revision,
    busy,
    error,
    notice,
    selected,
    version,
    latest,
    dirty,
    changes,
    problem,
    canApprove,
    canRestore,
    refresh,
    open,
    save,
    approve,
    restore,
} = useTrustedBindings();

const filter = ref("");
const fieldFilter = ref("");
const phase = { build: "构建", verify: "校验", upgrade: "升级" };
const protocol = {
    MIGRATION: "数据库迁移",
    POSTGRES: "PostgreSQL",
    HTTP: "HTTP 业务演练",
};
const source = { BASELINE: "升级迁入", OPERATOR: "部署追加" };
const matches = computed(() => {
    const query = filter.value.trim().toLowerCase();
    return rows.value.filter((item) =>
        [
            item.packageId,
            item.rule,
            item.platform,
            phase[item.phase],
            protocol[item.protocol],
            source[item.source],
        ].some((field) => field.toLowerCase().includes(query)),
    );
});
const groups = computed(() => {
    const grouped = new Map<string, BindingField[]>();
    const query = fieldFilter.value.trim().toLowerCase();
    for (const field of detail.value?.fields ?? []) {
        if (
            ![field.group, field.label, field.path].some((value) =>
                value.toLowerCase().includes(query),
            )
        )
            continue;
        if (!grouped.has(field.group)) grouped.set(field.group, []);
        grouped.get(field.group)!.push(field);
    }
    return grouped;
});

function status(item: BindingRevision) {
    if (item.revision === detail.value?.activeRevision) return "生效中";
    if (item.approvedBy) return "已审批";
    return item.revision === detail.value?.latestRevision ? "待审批" : "未审批";
}
function choose(event: Event) {
    const control = event.target as HTMLSelectElement;
    const next = Number(control.value);
    control.value = String(revision.value);
    if (selected.value && next !== revision.value)
        return open(selected.value, next);
}
function reload() {
    if (selected.value) return open(selected.value);
}
function warnBeforeLeave(event: BeforeUnloadEvent) {
    event.preventDefault();
    event.returnValue = true;
}
watch(detail, () => (fieldFilter.value = ""));
watch(dirty, (value) => {
    emit("dirty", value);
    if (value) globalThis.addEventListener?.("beforeunload", warnBeforeLeave);
    else globalThis.removeEventListener?.("beforeunload", warnBeforeLeave);
});
onUnmounted(() =>
    globalThis.removeEventListener?.("beforeunload", warnBeforeLeave),
);
onMounted(refresh);
</script>

<template>
    <section class="bindings" :aria-busy="busy">
        <div class="toolbar">
            <h2>
                受信绑定
                <small v-if="!busy"
                    >· {{ matches.length }} / {{ rows.length }}</small
                >
            </h2>
            <input
                v-model="filter"
                type="search"
                placeholder="套件 ID、规则、平台或来源"
                aria-label="筛选受信绑定"
            />
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="refresh"
            >
                刷新列表
            </button>
        </div>
        <p>
            以下规则按套件 ID
            执行，独立于项目验收策略。升级迁入的模板可以修改参数并提交审批。部署追加的规则只读。
        </p>
        <p v-if="!error && !busy && !rows.length" role="status">
            当前没有按套件 ID 绑定的附加要求。项目验收策略仍会执行。
        </p>
        <p v-else-if="!busy && rows.length && !matches.length" role="status">
            没有符合筛选条件的规则。
        </p>
        <div v-else-if="matches.length" class="scroll">
            <table>
                <thead>
                    <tr>
                        <th>套件 ID</th>
                        <th>操作</th>
                        <th>验收能力</th>
                        <th>规则</th>
                        <th>执行阶段</th>
                        <th>目标平台</th>
                        <th>来源</th>
                        <th>修订状态</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="row in matches"
                        :key="row.packageId"
                        :class="{ chosen: row.packageId === detail?.packageId }"
                    >
                        <td>
                            <strong>{{ row.packageId }}</strong>
                        </td>
                        <td>
                            <button
                                v-if="editable(row)"
                                type="button"
                                class="secondary"
                                :disabled="busy"
                                :aria-label="'管理模板 ' + row.packageId"
                                :aria-pressed="
                                    row.packageId === detail?.packageId
                                "
                                @click="open(row)"
                            >
                                管理模板
                            </button>
                            <span v-else>只读</span>
                        </td>
                        <td>{{ protocol[row.protocol] }}</td>
                        <td>
                            <code>{{ row.rule }}</code>
                        </td>
                        <td>{{ phase[row.phase] }}</td>
                        <td>{{ row.platform }}</td>
                        <td>{{ source[row.source] }}</td>
                        <td>
                            <template v-if="editable(row)">
                                生效 {{ row.activeRevision }}
                                <span
                                    v-if="
                                        row.activeRevision !==
                                        row.latestRevision
                                    "
                                    class="pending"
                                >
                                    · 待审 {{ row.latestRevision }}</span
                                >
                            </template>
                            <template v-else>—</template>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <p v-if="busy" role="status">正在处理受信模板…</p>
        <fieldset v-if="detail && version" class="editor" :disabled="busy">
            <div class="toolbar">
                <h3>{{ detail.packageId }} · 受信模板</h3>
                <label
                    >查看修订
                    <select :value="revision" @change="choose">
                        <option
                            v-for="item in detail.history"
                            :key="item.revision"
                            :value="item.revision"
                        >
                            修订 {{ item.revision }} · {{ status(item)
                            }}{{
                                item.restoredFrom
                                    ? " · 回滚自 " + item.restoredFrom
                                    : ""
                            }}
                        </option>
                    </select>
                </label>
                <button type="button" class="secondary" @click="reload">
                    重新载入最新修订
                </button>
            </div>
            <p>
                生效修订 {{ detail.activeRevision }} · 最新修订
                {{ detail.latestRevision }} · {{ version.author }} 创建于
                {{ formatDateTime(version.createdAt) }}
                <span v-if="version.approvedBy">
                    · {{ version.approvedBy }} 审批于
                    {{ formatDateTime(version.approvedAt) }}</span
                >
                <span v-if="version.restoredFrom">
                    · 回滚自修订 {{ version.restoredFrom }}</span
                >
            </p>
            <p v-if="!latest">历史修订只读。选择最新修订可继续编辑。</p>
            <p v-else>
                只允许编辑以下参数。脚本、密钥和执行权限由部署管理。请勿填写账号或凭据。
            </p>
            <input
                v-if="detail.fields.length"
                type="search"
                v-model="fieldFilter"
                aria-label="筛选模板参数"
                placeholder="查找参数、分组或路径"
            />
            <p v-if="!detail.fields.length">此规则没有可编辑的参数。</p>
            <p v-else-if="!groups.size">没有匹配的参数。请调整搜索条件。</p>
            <fieldset
                v-for="[group, fields] in groups"
                :key="group"
                class="group"
            >
                <legend>{{ group }}</legend>
                <div class="fields">
                    <label v-for="field in fields" :key="field.path">
                        <span
                            >{{ field.label }}
                            <small
                                v-if="
                                    draft[field.path] !==
                                    detail.values[field.path]
                                "
                                class="pending"
                            >
                                · 未保存</small
                            >
                        </span>
                        <input
                            v-if="field.type === 'integer'"
                            v-model.number="draft[field.path]"
                            type="number"
                            step="1"
                            :min="field.minimum ?? undefined"
                            :max="field.maximum ?? undefined"
                            :readonly="!latest"
                            required
                        />
                        <input
                            v-else
                            v-model="draft[field.path]"
                            type="text"
                            :readonly="!latest"
                            autocomplete="off"
                            spellcheck="false"
                            required
                        />
                        <code>{{ field.path }}</code>
                    </label>
                </div>
            </fieldset>
            <div v-if="changes.length" class="diff">
                <strong
                    >与生效修订 {{ detail.activeRevision }} 对比 ·
                    {{ changes.length }} 项改动</strong
                >
                <div v-for="field in changes" :key="field.path">
                    <span>{{ field.group }} · {{ field.label }}</span>
                    <del>{{ active[field.path] }}</del>
                    <span>→</span>
                    <ins>{{ draft[field.path] }}</ins>
                </div>
            </div>
            <p v-else-if="revision !== detail.activeRevision || dirty">
                参数与当前生效版本相同。
            </p>
            <p v-if="problem" role="alert">{{ problem }}</p>
            <div class="row-actions">
                <button
                    v-if="latest && detail.fields.length"
                    type="button"
                    :disabled="!dirty || !!problem"
                    @click="save"
                >
                    保存待审批修订
                </button>
                <button v-if="canApprove" type="button" @click="approve">
                    审批并启用
                </button>
                <button v-if="canRestore" type="button" @click="restore">
                    回滚为新草稿
                </button>
                <span v-if="dirty" class="pending">尚有未保存的修改</span>
            </div>
        </fieldset>
        <p v-if="error" role="alert">{{ error }}</p>
        <p v-if="notice" role="status" class="success">{{ notice }}</p>
    </section>
</template>

<style scoped>
.bindings,
.editor {
    min-width: 0;
    display: grid;
    gap: 14px;
}
.toolbar {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 0.75rem;
}
h2,
h3 {
    margin: 0 auto 0 0;
}
p {
    margin: 0;
}
small,
p,
code {
    color: #536d78;
}
input[type="search"] {
    max-width: min(100%, 20rem);
}
.scroll {
    overflow: auto;
}
table {
    width: 100%;
    border-collapse: collapse;
    text-align: left;
}
th,
td {
    padding: 0.7rem;
    border-bottom: 1px solid #dae6e7;
    white-space: nowrap;
}
td:first-child {
    max-width: clamp(8rem, 28vw, 22rem);
    white-space: normal;
    overflow-wrap: anywhere;
}
th {
    background: #f1f6f6;
}
.chosen,
.diff {
    background: #eff8f6;
}
[role="alert"] {
    color: #a92b38;
}
.success,
ins {
    color: #07654e;
}
.pending,
del {
    color: #905300;
}
.editor,
.group {
    border: 0;
    margin: 0;
    padding: 0;
    min-width: 0;
}
.editor {
    border-top: 1px solid var(--admin-border);
    padding-top: 18px;
}
legend {
    font-weight: 700;
    margin-bottom: 10px;
}
.fields {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 260px), 1fr));
    gap: 14px;
}
label {
    display: grid;
    gap: 5px;
    min-width: 0;
}
label :is(input, select) {
    min-width: 0;
    max-width: 100%;
    width: 100%;
}
input[readonly] {
    background: #f3f6f7;
}
.diff {
    padding: 14px;
    border-radius: 8px;
    overflow-wrap: anywhere;
}
.diff div {
    display: grid;
    grid-template-columns: 1fr 1fr auto 1fr;
    gap: 10px;
    padding-top: 10px;
}
ins {
    text-decoration: none;
}
@media (max-width: 620px) {
    .diff div {
        grid-template-columns: 1fr auto 1fr;
    }
    .diff div span:first-child {
        grid-column: 1/-1;
    }
}
</style>
