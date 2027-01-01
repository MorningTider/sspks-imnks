<script setup lang="ts">
import { computed, nextTick, ref, watch } from "vue";
import {
    readDependencyCatalog,
    saveDependencyCatalog,
    type DependencyCatalog,
    type DependencyDirectory,
    type DependencyGroup,
    type DependencyRepository,
} from "../api/dependencySources";
import { requestErrorCode, revisionConflict } from "../api/request";
import { confirmAdmin } from "../utils/adminConfirmation";
import { protocolBase, repositoryIssue } from "../utils/dependencyCatalog";
import { useDependencyChecks } from "../utils/useDependencyChecks";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{
    directory: DependencyDirectory;
    draft: DependencyGroup[];
}>();
const emit = defineEmits<{
    refresh: [add?: DependencyRepository, order?: string];
}>();
const visible = ref(false);
const value = ref<DependencyCatalog>();
const active = ref("");
const proxy = ref("@inherit");
const loading = ref(false);
const issue = ref("");
const message = ref("");
const conflicted = ref(false);
const editing = ref<DependencyRepository>();
const original = ref<string>();
const idInput = ref<HTMLInputElement>();
const baseInput = ref<HTMLInputElement>();
const { checks, checking, clearChecks, runChecks } = useDependencyChecks();
const ecosystem = computed(() =>
    props.directory.ecosystems.find((e) => e.id === active.value),
);
const metadata = computed(() => active.value.startsWith("tool-"));
const rows = computed(
    () =>
        value.value?.repositories.filter(
            (item) => item.ecosystem === active.value,
        ) ?? [],
);
// 旧服务仅能启停预置项，且不支持目录与优先级在同一事务内变更。
const unified = computed(() => value.value?.format === 2);
const full = computed(() => {
    const entries = value.value?.repositories ?? [];
    return unified.value
        ? entries.filter((item) => item.id !== "@official").length >= 261
        : entries.filter((item) => !item.builtin).length >= 128;
});
const hasDefault = computed(() =>
    rows.value.some((row) => row.id === "@official"),
);
const draftDirty = computed(
    () =>
        JSON.stringify(props.draft) !== JSON.stringify(props.directory.groups),
);
const routes = computed(
    () =>
        (draftDirty.value
            ? props.draft
            : (value.value?.groups ?? props.draft)
        ).find((group) => group.ecosystem === active.value)?.routes ?? [],
);
const changed = computed(
    () =>
        !!value.value &&
        (value.value.catalog !== props.directory.catalog ||
            (unified.value &&
                value.value.policyRevision !== props.directory.revision)),
);
const writable = computed(
    () => value.value?.managed && !conflicted.value && !loading.value,
);
const editingDefault = computed(() => editing.value?.kind === "OFFICIAL");
const protectedId = computed(
    () =>
        editingDefault.value ||
        (!!original.value && !!editing.value && inUse(editing.value)),
);

function inUse(item: DependencyRepository) {
    const group = (value.value?.groups ?? props.directory.groups).find(
        (group) => group.ecosystem === item.ecosystem,
    );
    return group
        ? group.routes.some((route) => route.source === item.id)
        : item.id === "@official" && item.enabled;
}

function inDraft(item: DependencyRepository) {
    return routes.value.some((row) => row.source === item.id);
}

function protectedSource(item: DependencyRepository) {
    if (!unified.value) return inUse(item) || inDraft(item);
    return draftDirty.value && (inDraft(item) || inUse(item));
}

function usage(item: DependencyRepository) {
    const priorities = routes.value.flatMap((route, index) =>
        route.source === item.id
            ? [index === 0 ? "首选" : "备用 " + index]
            : [],
    );
    if (priorities.length)
        return (draftDirty.value ? "草稿 · " : "") + priorities.join("、");
    if (inUse(item)) return "已在使用";
    return "";
}
function isSource(item: DependencyRepository, id: string) {
    return item.ecosystem === active.value && item.id === id;
}
function displayName(item: DependencyRepository) {
    if (item.id !== "@official") return item.id;
    return ecosystem.value && item.base === protocolBase(ecosystem.value)
        ? "默认源（官方）"
        : "默认源";
}

function reset() {
    clearChecks();
    message.value = "";
    issue.value = "";
}
watch(active, reset);
watch(proxy, clearChecks);

async function open(id: string, source?: string) {
    if (visible.value || loading.value) return;
    active.value = id;
    proxy.value = "@inherit";
    visible.value = true;
    value.value = undefined;
    conflicted.value = false;
    await reload();
    if (!source || !writable.value) return;
    const target = rows.value.find((item) => item.id === source);
    if (!target || changed.value) {
        issue.value = "依赖源或出口已经变化，请核对最新目录后编辑。";
        return;
    }
    begin(target);
}

async function discardEdit() {
    return (
        !editing.value ||
        (await confirmAdmin({
            title: "放弃本次编辑？",
            message: "尚未保存的依赖源信息将丢失。",
            confirmLabel: "放弃编辑",
        }))
    );
}
async function close(add?: DependencyRepository, order?: string) {
    if (loading.value || !(await discardEdit())) return;
    editing.value = undefined;
    reset();
    visible.value = false;
    if (changed.value || add || order || conflicted.value)
        emit("refresh", add, order);
}
async function reload() {
    if (loading.value || !(await discardEdit())) return;
    reset();
    loading.value = true;
    try {
        const data = await readDependencyCatalog();
        if (!data) throw new Error("未收到依赖源目录。");
        value.value = data;
        editing.value = undefined;
        conflicted.value = false;
    } catch (e) {
        issue.value = e instanceof Error ? e.message : "读取依赖源目录失败。";
    } finally {
        loading.value = false;
    }
}

function begin(item?: DependencyRepository) {
    if (
        !writable.value ||
        (item && ((!unified.value && item.builtin) || protectedSource(item)))
    )
        return;
    reset();
    original.value = item?.id;
    editing.value = item
        ? { ...item }
        : {
              id: "",
              ecosystem: active.value,
              kind: "DOMESTIC",
              base: "",
              credential: false,
              builtin: false,
              enabled: true,
          };
    nextTick(() => (item ? baseInput : idInput).value?.focus());
}
function restoreDefault() {
    if (
        !writable.value ||
        !unified.value ||
        !ecosystem.value ||
        hasDefault.value
    )
        return;
    reset();
    original.value = undefined;
    editing.value = {
        id: "@official",
        ecosystem: active.value,
        kind: "OFFICIAL",
        base: protocolBase(ecosystem.value),
        credential: false,
        builtin: true,
        enabled: true,
    };
    nextTick(() => baseInput.value?.focus());
}
function cancel() {
    editing.value = undefined;
    issue.value = "";
}
function changeKind() {
    if (editing.value) editing.value.credential = false;
}
async function persist(
    repositories: DependencyRepository[],
    success: string,
    groups = value.value?.groups,
) {
    if (!value.value || !writable.value) return;
    reset();
    loading.value = true;
    try {
        const data = await saveDependencyCatalog({
            ...value.value,
            repositories,
            groups,
        });
        if (!data) throw new Error("未收到保存结果，请重新加载核对。");
        value.value = data;
        editing.value = undefined;
        message.value = success;
    } catch (e) {
        const code = requestErrorCode(e);
        conflicted.value = code === "0090192" || (!code && revisionConflict(e));
        issue.value = conflicted.value
            ? "其他管理员已更新目录。请复制未保存的改动，再重新加载。"
            : code === "0090195"
              ? "该源正在使用，请先在对应生态移除出口并保存。"
              : e instanceof Error
                ? e.message
                : "保存依赖源失败。";
    } finally {
        loading.value = false;
    }
}

// 删除或停用已引用的源时，仅更新当前生态的出口，并保留其他代理组合及其优先级。
async function applyChange(
    originalItem: DependencyRepository,
    replacement?: DependencyRepository,
) {
    if (!value.value || !writable.value || protectedSource(originalItem))
        return;
    const current = value.value;
    const name = displayName(originalItem);
    const used = inUse(originalItem);
    const removing = !replacement;
    const action = removing
        ? "删除"
        : replacement.enabled === originalItem.enabled
          ? "修改"
          : replacement.enabled
            ? "启用"
            : "停用";
    let groups = current.groups;
    let impact = "";
    if (used && !replacement?.enabled) {
        const remaining = routes.value.filter(
            (route) => route.source !== originalItem.id,
        );
        if (!remaining.length) {
            issue.value =
                "请先在依赖源页面添加备用出口并保存，至少保留一个可用出口。";
            return;
        }
        groups = groups?.map((group) =>
            group.ecosystem === originalItem.ecosystem
                ? { ...group, routes: remaining }
                : group,
        );
        impact = "将同步移除此源的全部出口，保留其余出口及代理顺序。";
    } else if (used && replacement) {
        if (originalItem.base !== replacement.base)
            impact = `地址将从 ${originalItem.base} 改为 ${replacement.base}。请确认新地址可信。`;
        if (originalItem.kind !== replacement.kind)
            impact +=
                replacement.kind === "PRIVATE"
                    ? "类型将改为私有仓库。"
                    : "类型将改为国内镜像。";
        if (originalItem.credential !== replacement.credential)
            impact += replacement.credential
                ? "将启用 Worker 认证。"
                : "将停用 Worker 认证。";
        impact += "保留原有优先级和代理。";
    }
    if (used || removing) {
        const result = await confirmAdmin({
            title: action + "依赖源？",
            message:
                ecosystem.value?.label +
                " · " +
                name +
                "。" +
                impact +
                (originalItem.credential ? "Worker 上的认证文件会保留。" : ""),
            confirmLabel: "确认" + action,
        });
        if (!result || value.value !== current) return;
    }
    const entries = replacement
        ? current.repositories.map((row) =>
              isSource(row, originalItem.id) ? replacement : row,
          )
        : current.repositories.filter((row) => !isSource(row, originalItem.id));
    await persist(
        entries,
        "已" +
            action +
            " " +
            (replacement ? displayName(replacement) : name) +
            "。" +
            (used && !replacement?.enabled ? "已同步更新出口顺序。" : ""),
        groups,
    );
}

async function save() {
    if (!editing.value || !value.value || !writable.value) return;
    const item = editing.value;
    const previous = value.value.repositories;
    issue.value = repositoryIssue(item, previous, original.value);
    if (issue.value) return;
    const id = original.value;
    if (id) {
        const before = previous.find((row) => isSource(row, id));
        if (before) await applyChange(before, item);
        return;
    }
    await persist(
        [...previous, item],
        "已保存 " +
            displayName(item) +
            "。" +
            (item.enabled
                ? "添加到出口并保存顺序后才会使用。"
                : "当前已停用。"),
    );
}
function confirmCatalog() {
    if (value.value)
        return persist(
            value.value.repositories,
            "已保存当前目录。请回到依赖源页面核对各生态的顺序。",
        );
}
function toggle(item: DependencyRepository) {
    return applyChange(item, { ...item, enabled: !item.enabled });
}
function remove(item: DependencyRepository) {
    if (!unified.value && item.builtin) return;
    return applyChange(item);
}
function verify(item: DependencyRepository) {
    if (value.value)
        return runChecks(
            value.value.catalog,
            active.value,
            [{ source: item.id, proxy: proxy.value }],
            true,
        );
}
defineExpose({ open });
</script>
<template>
    <AdminFormDialog
        title="管理依赖源"
        :model-value="visible"
        @update:model-value="close()"
        :busy="loading"
        wide
    >
        <div class="source-catalog">
            <div class="heading">
                <p v-if="value" class="muted">
                    目录修订 {{ value.revision }} ·
                    {{
                        !value.managed
                            ? "当前部署未启用在线管理，目录只读。"
                            : unified
                              ? "预置源、默认源与自定义源均可管理。修改在用源会影响新任务。"
                              : "当前服务仅支持启停预置源。"
                    }}
                </p>
                <button
                    type="button"
                    v-if="
                        value?.managed &&
                        !editing &&
                        (!value.revision ||
                            (directory.requiresReview && !changed))
                    "
                    :disabled="!writable"
                    @click="confirmCatalog"
                >
                    保存当前目录
                </button>
                <button
                    type="button"
                    class="secondary"
                    v-if="!value || conflicted"
                    :disabled="loading"
                    @click="reload"
                >
                    重新加载
                </button>
            </div>
            <p role="status" v-if="loading">
                {{ value ? "正在更新目录…" : "正在读取目录…" }}
            </p>
            <template v-if="value">
                <div class="filters">
                    <label
                        >语言与依赖类型
                        <select
                            v-model="active"
                            :disabled="loading || !!editing"
                        >
                            <option
                                v-for="entry in directory.ecosystems"
                                :key="entry.id"
                                :value="entry.id"
                            >
                                {{ entry.label }} ·
                                {{
                                    value.repositories.filter(
                                        (row) => row.ecosystem === entry.id,
                                    ).length
                                }}
                                个源
                            </option>
                        </select>
                    </label>
                    <label v-if="!editing"
                        >验证时使用的代理
                        <select v-model="proxy">
                            <option value="@inherit">
                                {{
                                    metadata
                                        ? "继承工具目录代理"
                                        : "继承依赖代理"
                                }}
                            </option>
                            <option value="@direct">直连</option>
                            <option
                                v-for="alias in directory.proxies"
                                :key="alias"
                                :value="alias"
                            >
                                {{ alias }}
                            </option>
                        </select>
                    </label>
                    <button
                        type="button"
                        v-if="value.managed && !editing"
                        :disabled="!writable || full"
                        @click="begin()"
                    >
                        新增依赖源
                    </button>
                </div>
                <div class="actions" v-if="unified && !editing">
                    <button
                        type="button"
                        class="secondary"
                        :disabled="loading || conflicted"
                        @click="close(undefined, active)"
                    >
                        调整优先级
                    </button>
                    <button
                        type="button"
                        class="secondary"
                        v-if="value.managed && !hasDefault"
                        :disabled="!writable"
                        @click="restoreDefault"
                    >
                        重新添加默认源
                    </button>
                    <span class="muted"
                        >返回出口列表上移、下移，保存后生效。</span
                    >
                </div>
                <p
                    class="muted"
                    v-if="ecosystem && (!unified || editingDefault)"
                >
                    原始官方地址 <code>{{ protocolBase(ecosystem) }}</code>
                </p>
                <form v-if="editing" autocomplete="off" @submit.prevent="save">
                    <fieldset :disabled="loading">
                        <legend>
                            {{ original ? "编辑依赖源" : "新增依赖源" }}
                        </legend>
                        <label
                            >来源标识
                            <input
                                ref="idInput"
                                :readonly="protectedId"
                                v-model.trim="editing.id"
                                maxlength="64"
                                placeholder="team-mirror"
                                required
                                spellcheck="false"
                            />
                        </label>
                        <label
                            >来源类型
                            <select v-if="editingDefault" disabled>
                                <option>默认源</option>
                            </select>
                            <select
                                v-else
                                v-model="editing.kind"
                                @change="changeKind"
                            >
                                <option value="DOMESTIC">国内镜像</option>
                                <option value="PRIVATE">私有仓库</option>
                            </select>
                        </label>
                        <label class="wide"
                            >HTTPS 基础地址
                            <input
                                ref="baseInput"
                                v-model.trim="editing.base"
                                maxlength="512"
                                type="url"
                                placeholder="https://packages.example.org/repository"
                                required
                                spellcheck="false"
                            />
                        </label>
                        <p class="wide muted">
                            使用与官方源相同的资源路径。只填仓库基址，不要包含账号、密码、查询参数或末尾斜线。
                        </p>
                        <div class="actions wide">
                            <label
                                ><input
                                    type="checkbox"
                                    v-model="editing.enabled"
                                />启用此源</label
                            >
                            <label
                                v-if="editing.kind === 'PRIVATE' && !metadata"
                            >
                                <input
                                    type="checkbox"
                                    v-model="editing.credential"
                                />使用 Worker 认证
                            </label>
                        </div>
                        <p v-if="editing.credential" class="wide muted">
                            认证文件保存在 Worker 的
                            <code>SPK_DEPENDENCY_AUTH_DIRECTORY</code>
                            中，文件名为
                            <code>{{ editing.id || "来源标识" }}.json</code
                            >。请确认文件中的仓库基址与上方完全一致。
                        </p>
                        <p v-if="metadata" class="wide muted">
                            平台查询仅支持无需认证的元数据接口。
                        </p>
                    </fieldset>
                    <div class="actions">
                        <button type="submit" :disabled="!writable">
                            保存依赖源
                        </button>
                        <button
                            type="button"
                            class="secondary"
                            @click="cancel"
                            :disabled="loading"
                        >
                            取消
                        </button>
                    </div>
                </form>
                <template v-else>
                    <p v-if="full" class="muted">
                        已达 {{ unified ? 261 : 128 }} 个镜像和私有仓库上限。
                    </p>
                    <p v-if="rows.some(protectedSource)" class="muted">
                        {{
                            unified
                                ? "有未保存的出口草稿。请先保存或放弃草稿，再修改关联来源。"
                                : "在用源受保护。请先从出口顺序移除并保存。"
                        }}
                    </p>
                    <p v-else-if="rows.some(inUse)" class="muted">
                        修改在用地址会保留优先级。停用或删除时同步移除该源的出口，至少需保留一个可用出口。
                    </p>
                    <p v-if="message" role="status">{{ message }}</p>
                    <div v-for="item in rows" :key="item.id" class="entry">
                        <div class="heading">
                            <strong>{{ displayName(item) }}</strong>
                            <span
                                class="state"
                                :class="{ enabled: item.enabled }"
                                >{{ item.enabled ? "已启用" : "已停用" }}</span
                            >
                            <span v-if="usage(item)">{{ usage(item) }}</span>
                        </div>
                        <p class="muted">
                            {{ item.builtin ? "预置" : "自定义" }} ·
                            {{
                                item.kind === "OFFICIAL"
                                    ? "默认出口"
                                    : item.kind === "DOMESTIC"
                                      ? "国内镜像"
                                      : "私有仓库"
                            }}{{ item.credential ? " · Worker 认证" : "" }}
                        </p>
                        <code>{{ item.base }}</code>
                        <div class="actions">
                            <button
                                type="button"
                                class="secondary"
                                :disabled="checking || loading"
                                @click="verify(item)"
                            >
                                {{
                                    checking && checks[0]?.source === item.id
                                        ? "验证中…"
                                        : "验证文件"
                                }}
                            </button>
                            <button
                                v-if="item.enabled && !inDraft(item)"
                                type="button"
                                class="secondary"
                                :disabled="
                                    loading || routes.length >= 8 || conflicted
                                "
                                @click="close(item)"
                            >
                                添加到出口草稿
                            </button>
                            <template v-if="value.managed">
                                <button
                                    v-if="unified || !item.builtin"
                                    type="button"
                                    class="secondary"
                                    :disabled="
                                        !writable || protectedSource(item)
                                    "
                                    @click="begin(item)"
                                >
                                    编辑
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="
                                        !writable || protectedSource(item)
                                    "
                                    @click="toggle(item)"
                                >
                                    {{ item.enabled ? "停用" : "启用" }}
                                </button>
                                <button
                                    v-if="unified || !item.builtin"
                                    type="button"
                                    class="secondary danger-action"
                                    :disabled="
                                        !writable || protectedSource(item)
                                    "
                                    @click="remove(item)"
                                >
                                    删除
                                </button>
                            </template>
                        </div>
                        <p
                            v-if="checks[0]?.source === item.id"
                            role="status"
                            :class="{ error: checks[0].failed }"
                        >
                            {{ checks[0].message }}
                            <code v-if="checks[0].sha256">
                                SHA-256 {{ checks[0].sha256 }}</code
                            >
                        </p>
                    </div>
                    <p v-if="!rows.length">
                        {{
                            unified
                                ? "当前类型尚未登记依赖源。"
                                : "当前类型只提供官方源。"
                        }}
                    </p>
                    <p class="muted">
                        平台按所选代理下载固定测试样本。验证停用项不会启用此源，也不会使用
                        Worker 的认证文件。
                    </p>
                </template>
            </template>
            <p v-if="issue" class="error" role="alert">{{ issue }}</p>
        </div>
    </AdminFormDialog>
</template>
<style scoped>
.source-catalog,
.source-catalog label,
fieldset,
form,
.filters,
.entry {
    display: grid;
    min-width: 0;
    grid-template-columns: minmax(0, 1fr);
    gap: 0.8rem;
    overflow-wrap: anywhere;
}
.source-catalog p {
    margin: 0;
}
.heading,
.actions,
.source-catalog .actions label {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
    align-items: center;
}
.heading .muted,
.heading strong {
    margin-right: auto;
}
.source-catalog label {
    gap: 0.35rem;
}
fieldset {
    border: 0;
    padding: 0;
    margin: 0;
}
legend {
    font-weight: 700;
    padding: 0 0 0.5rem;
}
.entry,
form {
    background: #f5f9f9;
    padding: 1rem;
    border-radius: 8px;
    gap: 0.65rem;
}
.state {
    border-radius: 1rem;
    padding: 0.15rem 0.6rem;
    background: #e4e9eb;
    color: #475960;
}
.enabled {
    background: #dbf3ed;
    color: #04675a;
}
.wide {
    grid-column: 1/-1;
}
.source-catalog .error {
    position: sticky;
    bottom: 0;
    background-color: #ffebe6;
    padding: 0.75rem;
    border-radius: 6px;
}
@media (min-width: 780px) {
    .filters {
        grid-template-columns: minmax(0, 2fr) minmax(0, 1fr) auto;
        align-items: end;
    }
    fieldset {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .entry {
        grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
    }
    .entry .actions {
        grid-area: 1/2/4/3;
        align-self: center;
        justify-content: flex-end;
    }
    .entry p[role="status"] {
        grid-column: 1/-1;
    }
}
</style>
