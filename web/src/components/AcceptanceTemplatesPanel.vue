<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    composeAcceptanceModules,
    approveAcceptanceTemplate,
    previewAutoAcceptance,
    listAcceptanceTemplates,
    readAcceptanceTemplate,
    saveAcceptanceTemplate,
} from "../api/autoAcceptance";
import type {
    AcceptanceOverview,
    AcceptanceReport,
    AcceptanceTemplate,
    TemplateSummary,
    TemplateContent,
} from "../types/autoAcceptance";
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatDateTime } from "../utils/dateTime";
import {
    exportBundle,
    parseBundle,
    templateContent,
    sharedPolicy,
} from "../utils/acceptanceTemplates";
import { parsePolicy } from "../utils/autoAcceptance";
import AutoAcceptanceReport from "./AutoAcceptanceReport.vue";
import AutoAcceptancePolicy from "./AutoAcceptancePolicy.vue";

const props = defineProps<{
    projectDraft?: string;
    projectId: string;
    revision?: number;
    artifact: AcceptanceOverview["artifact"];
    disabled: boolean;
}>();
const emit = defineEmits<{
    apply: [template: AcceptanceTemplate];
    dirty: [changed: boolean];
}>();
const entries = ref<TemplateSummary[]>([]);
const selected = ref<AcceptanceTemplate>();
const busy = ref(false);
const name = ref("");
const policy = ref("{}");
const baseline = ref("{}");
const problem = ref("");
const notice = ref("");
const key = ref(0);
const preview = ref<AcceptanceReport>();
let generation = 0;
watch(
    [
        policy,
        () => props.projectId,
        () => props.revision,
        () => props.artifact?.id,
        selectionKey,
    ],
    () => {
        generation++;
        preview.value = undefined;
    },
);
function selectionKey() {
    return selected.value?.id + "/" + selected.value?.revision;
}
function previewTemplate() {
    return request(async () => {
        if (props.revision === undefined || !props.artifact) return;
        const content = templateContent(name.value || "预览草稿", policy.value);
        const ticket = generation;
        preview.value = undefined;
        const response = await previewAutoAcceptance(
            props.projectId,
            props.revision,
            props.artifact.id,
            content.policy,
        );
        if (ticket !== generation) return;
        if (!response) throw new Error("未收到模板预览。");
        preview.value = response;
    });
}
const upload = ref<HTMLInputElement>();
const selection = computed(() =>
    selected.value ? versionKey(selected.value) : "",
);
const latest = computed(() =>
    entries.value
        .filter((item) => item.id === selected.value?.id)
        .reduce((rev, item) => Math.max(rev, item.revision), 0),
);
const changed = computed(
    () =>
        name.value !== (selected.value?.name || "") ||
        policy.value !== baseline.value,
);
const older = computed(
    () => !!selected.value && selected.value.revision < latest.value,
);

function versionKey(item: TemplateSummary) {
    return item.id + "/" + item.revision;
}

function show(item?: AcceptanceTemplate, copy?: TemplateContent) {
    selected.value = item;
    name.value = copy?.name ?? item?.name ?? "";
    baseline.value = item ? JSON.stringify(item.policy, null, 2) : "{}";
    policy.value = copy ? JSON.stringify(copy.policy, null, 2) : baseline.value;
    key.value++;
}

async function request(operation: () => Promise<void>) {
    if (busy.value || props.disabled) return;
    busy.value = true;
    problem.value = notice.value = "";
    try {
        await operation();
    } catch (error) {
        problem.value =
            error instanceof Error ? error.message : "操作失败，请重试。";
    } finally {
        busy.value = false;
    }
}

async function discard() {
    return (
        !changed.value ||
        (await confirmAdmin({
            title: "放弃未保存的模板修改？",
            message: "此操作只影响模板编辑器，项目策略不会改变。",
            confirmLabel: "放弃修改",
        }))
    );
}

function reload() {
    return request(async () => {
        const result = await listAcceptanceTemplates();
        if (!result) throw new Error("未读取到模板列表。");
        entries.value = result;
        if (selected.value && !changed.value) {
            const current = await readAcceptanceTemplate(selected.value);
            if (current) show(current);
        }
    });
}

function choose(event: Event) {
    const input = event.target as HTMLSelectElement;
    const entry = entries.value.find((row) => versionKey(row) === input.value);
    input.value = selection.value;
    return request(async () => {
        if (!(await discard())) return;
        if (!entry) return show();
        const next = await readAcceptanceTemplate(entry);
        if (!next || versionKey(next) !== versionKey(entry))
            throw new Error("未取得所选模板，请刷新后重试。");
        show(next);
    });
}

const picked = ref<TemplateSummary[]>([]);
const choices = computed(() =>
    entries.value.filter(
        (item) =>
            item.approvedBy &&
            !item.composite &&
            !picked.value.some((other) => other.id === item.id),
    ),
);
function addModule(event: Event) {
    const input = event.target as HTMLSelectElement;
    const entry = choices.value.find((row) => versionKey(row) === input.value);
    input.value = "";
    if (entry && picked.value.length < 16) picked.value.push(entry);
}
function compose() {
    return request(async () => {
        if (!picked.value.length || !(await discard())) return;
        const resolved = await composeAcceptanceModules(
            picked.value.map(({ id, revision }) => ({ id, revision })),
        );
        if (!resolved) throw new Error("未取得模块内容。");
        show(undefined, { name: "", policy: resolved });
        notice.value =
            "已合并所选版本。请核对检查顺序并填写模板名称，保存并审批后才能引用。";
    });
}
function create() {
    return request(async () => {
        if (await discard()) show();
    });
}
function copyProject() {
    return request(async () => {
        if (!props.projectDraft || !(await discard())) return;
        show(undefined, {
            name: "",
            policy: sharedPolicy(parsePolicy(props.projectDraft)),
        });
        notice.value =
            "已复制当前项目的策略草稿，模型设置保留在项目内。请核对共享内容。";
    });
}
function importFile(event: Event) {
    const control = event.target as HTMLInputElement;
    const file = control.files?.[0];
    control.value = "";
    return request(async () => {
        if (!file || !(await discard())) return;
        if (file.size > 262144) throw new Error("模板文件不能超过 256 KiB。");
        const content = parseBundle(await file.text());
        show(undefined, content);
        notice.value = "已载入新的模板草稿。保存后需审批，现有模板不受影响。";
    });
}
function download() {
    const item = selected.value;
    if (!item || changed.value) return;
    const url = URL.createObjectURL(
        new Blob([exportBundle(item)], { type: "application/json" }),
    );
    const link = document.createElement("a");
    link.href = url;
    link.download = "acceptance-" + item.id + "-r" + item.revision + ".json";
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
}
function record(item: AcceptanceTemplate) {
    entries.value = [
        item,
        ...entries.value.filter((row) => versionKey(row) !== versionKey(item)),
    ];
    show(item);
}
function save() {
    return request(async () => {
        const content = templateContent(name.value, policy.value);
        if (
            older.value &&
            !(await confirmAdmin({
                title: "基于历史版本创建新修订？",
                message:
                    "将从修订 " +
                    selected.value?.revision +
                    " 复制到新草稿，已有项目继续使用原策略。",
                confirmLabel: "创建待审批修订",
            }))
        )
            return;
        const item = await saveAcceptanceTemplate(
            content,
            selected.value
                ? { id: selected.value.id, revision: latest.value }
                : undefined,
        );
        if (!item) throw new Error("未能确认新修订，请刷新列表。");
        record(item);
        notice.value = "模板已保存，审批通过后可供项目引用。";
    });
}
function approve() {
    return request(async () => {
        const item = selected.value;
        if (!item || changed.value || older.value || item.approvedBy) return;
        if (
            !(await confirmAdmin({
                title: "批准此模板供项目引用？",
                message:
                    item.name +
                    " · 修订 " +
                    item.revision +
                    "。已保存的项目策略保持不变。",
                confirmLabel: "批准模板",
            }))
        )
            return;
        const result = await approveAcceptanceTemplate(item);
        if (!result) throw new Error("未能确认审批结果，请刷新列表。");
        record(result);
        notice.value = "审批通过。选择项目后可载入此版本。";
    });
}
function apply() {
    if (selected.value?.approvedBy && !changed.value && props.projectDraft)
        emit("apply", selected.value);
}
function reset() {
    return request(async () => {
        if (await discard()) show(selected.value);
    });
}
function uploadFile() {
    upload.value?.click();
}
watch(changed, (value) => emit("dirty", value));
onMounted(reload);
</script>

<template>
    <fieldset class="library" :disabled="disabled || busy" :aria-busy="busy">
        <h2>通用验收模板</h2>
        <details>
            <summary>组合验收模块</summary>
            <p>
                将
                HTTP、数据库、文件、媒体、进程或升级检查分别保存为模板并审批。按顺序添加独立模板的指定修订，每个阶段依次执行。媒体检查核对不超过
                1 MiB
                的响应文件头。组合模板可以直接应用到项目，不能再作为独立模块嵌套。
            </p>
            <div class="line">
                <label
                    >已审批模块<select
                        :disabled="!choices.length || picked.length >= 16"
                        @change="addModule"
                    >
                        <option value="">
                            {{
                                choices.length
                                    ? "请选择独立模板"
                                    : "暂无可添加的已审批独立模板"
                            }}
                        </option>
                        <option
                            v-for="row in choices"
                            :key="versionKey(row)"
                            :value="versionKey(row)"
                        >
                            {{ row.name }} · 修订 {{ row.revision }}
                        </option>
                    </select></label
                >
                <button
                    class="secondary"
                    type="button"
                    :disabled="!picked.length"
                    @click="compose"
                >
                    组合为新草稿
                </button>
            </div>
            <ol>
                <li v-for="(row, i) in picked" :key="versionKey(row)">
                    {{ row.name }} · 修订 {{ row.revision }}
                    <button
                        type="button"
                        class="secondary"
                        :disabled="!i"
                        @click="picked.splice(i - 1, 0, ...picked.splice(i, 1))"
                    >
                        上移
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        @click="picked.splice(i, 1)"
                    >
                        移除
                    </button>
                </li>
            </ol>
        </details>
        <p>
            复用进程、HTTP、TCP、文件、数据库、升级与恢复检查。项目固定引用已审批的模板版本，可调整端口和路径。模板更新不会改动项目。
        </p>
        <p>
            需要自定义脚本时，请在流水线中使用经过审核的脚本步骤。模板仅接收声明式检查，AI
            服务由项目单独指定。
        </p>
        <div class="line">
            <label
                >模板与修订<select :value="selection" @change="choose">
                    <option value="">新建模板</option>
                    <option
                        v-for="row in entries"
                        :key="versionKey(row)"
                        :value="versionKey(row)"
                    >
                        {{ row.name }} · 修订 {{ row.revision }} ·
                        {{ row.approvedBy ? "已审批" : "待审批" }} ·
                        {{ row.id.slice(0, 8) }}
                    </option>
                </select></label
            >
            <div class="row-actions">
                <button type="button" class="secondary" @click="reload">
                    刷新列表
                </button>
                <button type="button" class="secondary" @click="create">
                    新建
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="!projectDraft"
                    @click="copyProject"
                >
                    从项目草稿创建
                </button>
                <button type="button" class="secondary" @click="uploadFile">
                    导入 JSON
                </button>
                <input
                    ref="upload"
                    type="file"
                    accept=".json,application/json"
                    hidden
                    @change="importFile"
                />
                <button
                    type="button"
                    class="secondary"
                    :disabled="!selected || changed"
                    @click="download"
                >
                    导出此版本
                </button>
            </div>
        </div>
        <div v-if="selected" class="row-actions">
            <span
                >{{ selected.actor }} 创建于
                {{ formatDateTime(selected.createdAt) }}</span
            >
            <span v-if="selected.approvedBy && selected.approvedAt"
                >{{ selected.approvedBy }} 审批于
                {{ formatDateTime(selected.approvedAt) }}</span
            >
            <button
                v-if="!selected.approvedBy && !older"
                type="button"
                :disabled="changed"
                @click="approve"
            >
                审批通过
            </button>
            <button
                v-if="selected.approvedBy"
                type="button"
                :disabled="changed || !projectDraft"
                @click="apply"
            >
                载入当前项目草稿
            </button>
        </div>
        <p v-if="older">
            当前查看历史版本。可复制为新修订，重新审批后由各项目选择是否使用。
        </p>
        <p v-if="problem" role="alert" class="error">{{ problem }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <label class="name"
            >模板名称<input
                v-model="name"
                maxlength="100"
                placeholder="例如 HTTP 服务与升级恢复"
        /></label>
        <AutoAcceptancePolicy
            :key="key"
            v-model="policy"
            :providers="[]"
            shared
        />
        <div class="row-actions">
            <button
                type="button"
                class="secondary"
                :disabled="!artifact"
                @click="previewTemplate"
            >
                用当前项目的安装包预览模板
            </button>
            <button type="button" :disabled="!changed && !older" @click="save">
                {{ older && !changed ? "回滚为新修订" : "保存待审批修订" }}
            </button>
            <button
                type="button"
                class="secondary"
                :disabled="!changed"
                @click="reset"
            >
                放弃修改
            </button>
        </div>
        <p v-if="!artifact">
            选择有可用安装包的项目并确认工具就绪后，可预览这份模板。
        </p>
        <AutoAcceptanceReport
            v-if="preview"
            :entry="preview"
            preview
            read-only
            :busy="busy"
            :can-run="false"
            :current-revision="revision ?? 0"
        />
    </fieldset>
</template>

<style scoped>
.library {
    border: 0;
    padding: 0;
    margin: 0;
    min-width: 0;
    display: grid;
    gap: 14px;
}
.library :is(h2, p) {
    margin: 0;
}
.library label {
    display: grid;
    gap: 6px;
    min-width: 0;
}
.line {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
}
.line label {
    flex: 1 1 310px;
}
.name {
    max-width: 34rem;
}
.library :is(select, input) {
    width: 100%;
    min-width: 0;
}
.library .row-actions {
    flex-wrap: wrap;
}
</style>
