<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import type { AdminArtifact } from "../api/adminPackages";
import { getSpkDiff, type SpkDiff, type SpkEntry } from "../api/artifactDiff";
import { stateLabel } from "../api/artifactState";
import {
    changeLabels,
    changeType,
    comparable,
    countChanges,
    defaultBase,
    filterChanges,
    groupLabels,
    permissionsChanged,
} from "../utils/artifactDiff";

const props = defineProps<{
    artifact: AdminArtifact;
    versions: AdminArtifact[];
}>();
const options = computed(() =>
    props.versions.filter(
        (item) => item.id !== props.artifact.id && comparable(item),
    ),
);
const baseId = ref(defaultBase(props.versions, props.artifact)?.id ?? "");
const base = computed(() =>
    options.value.find((item) => item.id === baseId.value),
);
const comparison = shallowRef<SpkDiff | null>(null);
const busy = ref(false);
const error = ref("");
const type = ref("");
const group = ref("");
const keyword = ref("");
const page = ref(1);
const pageSize = 15;
const counts = computed(() => countChanges(comparison.value?.changes ?? []));
const matches = computed(() =>
    filterChanges(
        comparison.value?.changes ?? [],
        type.value,
        group.value,
        keyword.value,
    ),
);
const pages = computed(() =>
    Math.max(1, Math.ceil(matches.value.length / pageSize)),
);
const rows = computed(() =>
    matches.value.slice((page.value - 1) * pageSize, page.value * pageSize),
);
const sides = { before: "基准", after: "当前" } as const;
let controller: AbortController | undefined;

onBeforeUnmount(() => controller?.abort());
watch([keyword, group, type], () => {
    page.value = 1;
});
watch(baseId, reset);

function reset() {
    error.value = "";
    comparison.value = null;
    type.value = "";
    group.value = "";
    keyword.value = "";
    page.value = 1;
}

async function compare() {
    if (!base.value || busy.value) return;
    reset();
    controller = new AbortController();
    busy.value = true;
    try {
        const data = await getSpkDiff(
            base.value.id,
            props.artifact.id,
            controller.signal,
        );
        if (
            data.baseSha256 !== base.value.sha256 ||
            data.currentSha256 !== props.artifact.sha256
        )
            throw new Error("文件摘要已变动，请重新打开版本详情。");
        comparison.value = data;
    } catch (failure) {
        if (!controller.signal.aborted)
            error.value =
                failure instanceof Error
                    ? failure.message
                    : "安装包对比失败，请重试。";
    } finally {
        busy.value = false;
    }
}

function entryText(entry: SpkEntry | null) {
    if (!entry) return "无此条目";
    const kinds = {
        DIRECTORY: "目录",
        FILE: "文件",
        SYMLINK: "符号链接",
        HARDLINK: "硬链接",
    };
    return (
        kinds[entry.type] +
        " · 权限 " +
        entry.mode +
        " · UID/GID " +
        entry.uid +
        "/" +
        entry.gid +
        " · " +
        entry.size.toLocaleString() +
        " B"
    );
}
</script>
<template>
    <section class="version-section diff" aria-labelledby="spk-diff-heading">
        <h3 id="spk-diff-heading">安装包对比</h3>
        <p v-if="!comparable(artifact)">当前文件已归档或正在清理，无法对比。</p>
        <p v-else-if="!options.length">该套件暂无其他可对比的版本。</p>
        <template v-else>
            <div class="diff-controls">
                <label
                    >基准版本<select v-model="baseId" :disabled="busy">
                        <option
                            v-for="option in options"
                            :key="option.id"
                            :value="option.id"
                        >
                            {{ option.version }} · {{ option.arch }} ·
                            {{ stateLabel(option.state) }}
                        </option>
                    </select></label
                >
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy || !base"
                    @click="compare"
                >
                    {{ busy ? "正在对比…" : "与当前版本对比" }}
                </button>
            </div>
            <p v-if="base && base.arch !== artifact.arch">
                两个包声明的架构不同，应用文件差异可能来自编译目标。
            </p>
            <p v-if="busy" role="status">
                正在校验两个安装包并读取文件摘要，大包需要更长时间。
            </p>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
        </template>
        <template v-if="comparison">
            <p role="status">
                从 {{ base?.version }} 到 {{ artifact.version }}，共
                {{ comparison.changes.length }} 项变化。
            </p>
            <p v-if="comparison.changedInfoFields.length">
                INFO 变更字段　<code>{{
                    comparison.changedInfoFields.join("、")
                }}</code>
            </p>
            <p v-if="comparison.addedDependencies.length">
                新增依赖　{{ comparison.addedDependencies.join("、") }}
            </p>
            <p v-if="comparison.removedDependencies.length">
                移除依赖　{{ comparison.removedDependencies.join("、") }}
            </p>
            <p v-if="!comparison.dependencyNamesComplete">
                部分依赖声明无法识别，请核对原始依赖配置。
            </p>
            <details>
                <summary>查看安装包 SHA-256</summary>
                <p>
                    基准　<code>{{ comparison.baseSha256 }}</code>
                </p>
                <p>
                    当前　<code>{{ comparison.currentSha256 }}</code>
                </p>
            </details>
            <template v-if="comparison.changes.length">
                <div class="diff-controls">
                    <label
                        >类型<select v-model="type">
                            <option value="">所有变化</option>
                            <option
                                v-for="(label, key) in changeLabels"
                                :key="key"
                                :value="key"
                            >
                                {{ label }}（{{ counts[key] }}）
                            </option>
                        </select></label
                    >
                    <label
                        >范围<select v-model="group">
                            <option value="">全部条目</option>
                            <option
                                v-for="(label, key) in groupLabels"
                                :key="key"
                                :value="key"
                            >
                                {{ label }}
                            </option>
                        </select></label
                    >
                    <label
                        >文件路径<input
                            v-model="keyword"
                            type="search"
                            placeholder="筛选路径"
                    /></label>
                </div>
                <p class="counts">
                    新增 {{ counts.added }} · 移除 {{ counts.removed }} · 修改
                    {{ counts.modified }}，其中权限变化
                    {{ counts.permissions }} 项
                </p>
                <p v-if="!matches.length">没有符合条件的条目。</p>
                <details v-for="item in rows" :key="item.path" class="entry">
                    <summary>
                        <strong
                            >{{ changeLabels[changeType(item)] }} ·
                            {{ groupLabels[item.group] }}</strong
                        >
                        <span v-if="permissionsChanged(item)" class="permission"
                            >权限变化</span
                        >
                        <code>{{ item.path }}</code>
                    </summary>
                    <p v-for="(name, side) in sides" :key="side">
                        {{ name }}　{{ entryText(item[side]) }}
                        <code v-if="item[side]?.sha256"
                            >SHA-256 {{ item[side]?.sha256 }}</code
                        >
                    </p>
                </details>
                <div v-if="pages > 1" class="diff-controls">
                    <button
                        type="button"
                        class="secondary"
                        :disabled="page === 1"
                        @click="page--"
                    >
                        上一页
                    </button>
                    <span
                        >第 {{ page }} / {{ pages }} 页 · 共
                        {{ matches.length }} 项</span
                    >
                    <button
                        type="button"
                        class="secondary"
                        :disabled="page === pages"
                        @click="page++"
                    >
                        下一页
                    </button>
                </div>
            </template>
        </template>
    </section>
</template>
<style scoped>
.diff {
    min-width: 0;
    overflow-wrap: anywhere;
}
.diff p {
    margin: 8px 0;
    line-height: 1.55;
}
.diff-controls {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    gap: 10px;
    margin: 12px 0;
}
.diff-controls label {
    display: grid;
    gap: 4px;
    min-width: 0;
    flex: 1 1 9rem;
}
.diff-controls input,
.diff-controls select {
    min-width: 0;
    width: 100%;
    box-sizing: border-box;
}
.diff-controls span {
    align-self: center;
}
.diff summary {
    cursor: pointer;
    line-height: 1.6;
    color: #145d5b;
}
.diff code {
    overflow-wrap: anywhere;
    white-space: normal;
}
.entry {
    border-top: 1px solid var(--admin-border);
    padding: 8px 0;
}
.entry code {
    display: block;
    color: #233f46;
}
.counts {
    color: #395966;
}
.permission {
    color: #8e461a;
    margin-inline-start: 8px;
}
</style>
