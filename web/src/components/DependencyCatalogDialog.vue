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
import { repositoryIssue } from "../utils/dependencyCatalog";
import { useDependencyChecks } from "../utils/useDependencyChecks";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{
    directory: DependencyDirectory;
    draft: DependencyGroup[];
}>();
const emit = defineEmits<{
    refresh: [add?: DependencyRepository];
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
const full = computed(
    () =>
        (value.value?.repositories.filter((item) => !item.builtin).length ??
            0) >= 128,
);
const routes = computed(
    () =>
        props.draft.find((item) => item.ecosystem === active.value)?.routes ??
        [],
);
const changed = computed(
    () => !!value.value && value.value.catalog !== props.directory.catalog,
);
const writable = computed(
    () => value.value?.managed && !conflicted.value && !loading.value,
);

function usage(item: DependencyRepository) {
    if (
        props.directory.groups.some((group) =>
            group.routes.some((row) => row.source === item.id),
        )
    )
        return "已在使用";
    if (routes.value.some((row) => row.source === item.id)) return "出口草稿";
    return "";
}
function inDraft(item: DependencyRepository) {
    return routes.value.some((row) => row.source === item.id);
}

function reset() {
    clearChecks();
    message.value = "";
    issue.value = "";
}
watch(active, reset);
watch(proxy, clearChecks);

async function open(id: string) {
    if (visible.value || loading.value) return;
    active.value = id;
    proxy.value = "@inherit";
    visible.value = true;
    value.value = undefined;
    conflicted.value = false;
    await reload();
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
async function close(add?: DependencyRepository) {
    if (loading.value || !(await discardEdit())) return;
    editing.value = undefined;
    reset();
    visible.value = false;
    if (changed.value || add || conflicted.value) emit("refresh", add);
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
    if (!writable.value || (item && (item.builtin || usage(item)))) return;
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
    nextTick(() => idInput.value?.focus());
}
function cancel() {
    editing.value = undefined;
    issue.value = "";
}
function changeKind() {
    if (editing.value) editing.value.credential = false;
}
async function persist(repositories: DependencyRepository[], success: string) {
    if (!value.value || !writable.value) return;
    reset();
    loading.value = true;
    try {
        const data = await saveDependencyCatalog({
            ...value.value,
            repositories,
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

async function save() {
    if (!editing.value || !value.value || !writable.value) return;
    const item = editing.value;
    const previous = value.value.repositories;
    issue.value = repositoryIssue(item, previous, original.value);
    if (issue.value) return;
    const rows = original.value
        ? previous.map((row) => (row.id === original.value ? item : row))
        : [...previous, item];
    await persist(
        rows,
        "已保存 " +
            item.id +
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
    if (!value.value || usage(item)) return;
    return persist(
        value.value.repositories.map((row) =>
            row.id === item.id ? { ...row, enabled: !row.enabled } : row,
        ),
        (item.enabled ? "已停用 " : "已启用 ") + item.id + "。",
    );
}
async function remove(item: DependencyRepository) {
    if (!value.value || item.builtin || usage(item)) return;
    if (
        !(await confirmAdmin({
            title: "删除依赖源？",
            message:
                "从 " +
                ecosystem.value?.label +
                " 中移除 " +
                item.id +
                "，保留 Worker 上的认证文件。",
            confirmLabel: "确认删除",
        }))
    )
        return;
    await persist(
        value.value.repositories.filter((row) => row.id !== item.id),
        "已删除 " + item.id + "。",
    );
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
                        value.managed
                            ? "保存后更新可用来源，首选和备用顺序在依赖源页面设置。"
                            : "当前部署未启用在线管理，目录只读。"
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
                <p class="muted" v-if="ecosystem">
                    官方源
                    <code
                        >https://{{ ecosystem.origin
                        }}{{ ecosystem.prefix }}</code
                    >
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
                                v-model.trim="editing.id"
                                maxlength="64"
                                placeholder="team-mirror"
                                required
                                spellcheck="false"
                            />
                        </label>
                        <label
                            >来源类型
                            <select v-model="editing.kind" @change="changeKind">
                                <option value="DOMESTIC">国内镜像</option>
                                <option value="PRIVATE">私有仓库</option>
                            </select>
                        </label>
                        <label class="wide"
                            >HTTPS 基础地址
                            <input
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
                        自定义依赖源已达 128 项上限。
                    </p>
                    <p v-if="rows.some(usage)" class="muted">
                        已在使用或在出口草稿中的源受保护。先返回依赖源页面移除对应出口，已生效的顺序还需点击「保存全部生态」。
                    </p>
                    <p v-if="message" role="status">{{ message }}</p>
                    <div v-for="item in rows" :key="item.id" class="entry">
                        <div class="heading">
                            <strong>{{ item.id }}</strong>
                            <span
                                class="state"
                                :class="{ enabled: item.enabled }"
                                >{{ item.enabled ? "已启用" : "已停用" }}</span
                            >
                            <span v-if="usage(item)">{{ usage(item) }}</span>
                        </div>
                        <p class="muted">
                            {{ item.builtin ? "内置" : "自定义" }} ·
                            {{
                                item.kind === "DOMESTIC"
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
                                    v-if="!item.builtin"
                                    type="button"
                                    class="secondary"
                                    :disabled="!writable || !!usage(item)"
                                    @click="begin(item)"
                                >
                                    编辑
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="!writable || !!usage(item)"
                                    @click="toggle(item)"
                                >
                                    {{ item.enabled ? "停用" : "启用" }}
                                </button>
                                <button
                                    v-if="!item.builtin"
                                    type="button"
                                    class="secondary danger-action"
                                    :disabled="!writable || !!usage(item)"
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
                    <p v-if="!rows.length">当前类型只提供官方源。</p>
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
        grid-template-columns: minmax(0, 1fr) auto;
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
