<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    readToolchains,
    resolveToolchain,
    type ToolchainOverview,
    type ToolchainPlatform,
    type ToolchainResolution,
} from "../api/toolchainResolution";
import { compactLock, toolsByTemplate } from "../utils/toolVersions";

const emit = defineEmits<{
    openSettings: [panel: "presets" | "images" | "dependencies"];
    openStorage: [];
}>();
const overview = ref<ToolchainOverview>();
const template = ref("");
const platform = ref<ToolchainPlatform>("linux/amd64");
const constraints = ref<Record<string, string>>({});
const text = ref("");
const error = ref("");
const previewError = ref("");
const loading = ref(false);
const matching = ref(false);
const result = ref<ToolchainResolution>();
const tools = computed(() => toolsByTemplate[template.value] ?? []);
const locks = computed(() => {
    const keyword = text.value.trim().toLowerCase();
    return (overview.value?.locks ?? []).filter((entry) =>
        [
            entry.revisionId,
            entry.name,
            entry.image,
            entry.template,
            entry.lock,
        ].some((value) => value.toLowerCase().includes(keyword)),
    );
});

watch(
    template,
    () => {
        constraints.value = {};
    },
    { flush: "sync" },
);
watch(
    [template, platform, constraints],
    () => {
        result.value = undefined;
        previewError.value = "";
    },
    { deep: true, flush: "sync" },
);

async function load() {
    if (loading.value || matching.value) return;
    loading.value = true;
    error.value = previewError.value = "";
    result.value = undefined;
    try {
        const value = await readToolchains();
        if (!value) throw new Error("未取得可用工具目录。");
        overview.value = value;
        if (!value.templates.includes(template.value)) template.value = "";
    } catch (failure) {
        overview.value = undefined;
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法读取工具目录，请重试。";
    } finally {
        loading.value = false;
    }
}

async function preview() {
    if (loading.value || matching.value || !tools.value.length) return;
    matching.value = true;
    result.value = undefined;
    previewError.value = "";
    try {
        const rules = tools.value
            .filter((tool) => constraints.value[tool]?.trim())
            .map((tool) => ({
                tool,
                constraint: constraints.value[tool].trim(),
                evidence: "preview",
            }));
        result.value = await resolveToolchain(
            template.value,
            platform.value,
            rules,
        );
    } catch (failure) {
        previewError.value =
            failure instanceof Error
                ? failure.message
                : "无法匹配当前要求，请检查版本或配置预设。";
    } finally {
        matching.value = false;
    }
}
onMounted(load);
</script>
<template>
    <section class="card catalog">
        <header class="bar">
            <h2>工具目录</h2>
            <div class="links">
                <button
                    class="secondary"
                    type="button"
                    @click="emit('openSettings', 'presets')"
                >
                    环境预设
                </button>
                <button
                    class="secondary"
                    type="button"
                    @click="emit('openSettings', 'images')"
                >
                    镜像缓存
                </button>
                <button
                    class="secondary"
                    type="button"
                    @click="emit('openSettings', 'dependencies')"
                >
                    依赖归档
                </button>
                <button
                    class="secondary"
                    type="button"
                    @click="emit('openStorage')"
                >
                    资源与存储
                </button>
            </div>
        </header>
        <p v-if="loading" role="status">正在读取工具目录和版本锁…</p>
        <p v-else-if="error" class="error" role="alert">
            {{ error }}
            <button type="button" class="secondary" @click="load">重试</button>
        </p>
        <template v-else-if="overview">
            <p class="muted">
                先匹配架构和工具版本一致的预设。{{
                    overview.registries.length
                        ? "没有匹配的预设时，查询 " +
                          overview.registries.join("、") +
                          " 支持的镜像。"
                        : "公共目录未启用。"
                }}
                预览不会启动构建或修改流水线。
            </p>
            <form @submit.prevent="preview">
                <fieldset :disabled="matching">
                    <label
                        >构建模板
                        <select required v-model="template">
                            <option value="">请选择模板</option>
                            <option
                                v-for="item in overview.templates"
                                :key="item"
                                :value="item"
                            >
                                {{ item
                                }}{{
                                    overview.automaticTemplates.includes(item)
                                        ? ""
                                        : " · 仅预设"
                                }}
                            </option>
                        </select>
                    </label>
                    <label
                        >目标架构
                        <select v-model="platform">
                            <option value="linux/amd64">
                                x86_64 · linux/amd64
                            </option>
                            <option value="linux/arm64">
                                ARM64 · linux/arm64
                            </option>
                        </select>
                    </label>
                    <label v-for="name in tools" :key="name"
                        >{{ name }} 版本要求
                        <input
                            type="text"
                            v-model="constraints[name]"
                            maxlength="180"
                            spellcheck="false"
                            placeholder="留空不限版本"
                        />
                    </label>
                    <button type="submit" :disabled="!tools.length">
                        {{ matching ? "正在查询…" : "预览匹配" }}
                    </button>
                </fieldset>
                <small v-if="tools.length" class="muted"
                    >可填版本号、通配符或版本范围。多个条件用空格分隔，任选其一用
                    <code>||</code> 分隔。</small
                >
            </form>
            <p v-if="previewError" role="alert" class="error">
                {{ previewError }}
            </p>
            <div v-if="result" role="status" class="resolved">
                <strong
                    >{{
                        result.environment
                            ? "环境预设 · " + result.environment.name
                            : "公共目录 · " + result.tag
                    }}
                    · {{ result.platform }}</strong
                >
                <div class="versions">
                    <code v-for="(version, name) in result.versions" :key="name"
                        >{{ name }} {{ version }}</code
                    >
                </div>
                <code>{{ result.image }}</code>
            </div>
        </template>
    </section>
    <section class="card catalog" v-if="overview">
        <header class="bar">
            <h2>近期自动版本锁 · {{ locks.length }}</h2>
            <div class="links">
                <input
                    v-model="text"
                    type="search"
                    aria-label="筛选版本锁"
                    placeholder="步骤、架构、工具或摘要"
                />
                <button
                    type="button"
                    class="secondary"
                    @click="load"
                    :disabled="matching || loading"
                >
                    刷新
                </button>
            </div>
        </header>
        <p class="muted">
            已保存的构建步骤按镜像摘要固定。新提交仍符合要求时沿用原版本，手动指定的镜像不参与自动更新。
        </p>
        <p v-if="!locks.length" role="status">
            {{
                text.trim() ? "没有匹配的版本锁。" : "暂无自动锁定的构建步骤。"
            }}
        </p>
        <div v-else class="recent">
            <table>
                <thead>
                    <tr>
                        <th scope="col">步骤 / 修订</th>
                        <th scope="col">模板 / 架构</th>
                        <th scope="col">锁定工具</th>
                        <th scope="col">目标镜像摘要</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="entry in locks"
                        :key="entry.revisionId + '/' + entry.position"
                    >
                        <th scope="row">
                            {{ entry.name
                            }}<small :title="entry.revisionId">{{
                                entry.revisionId.slice(0, 12)
                            }}</small>
                        </th>
                        <td>
                            {{ entry.template
                            }}<small>{{ entry.lock.split(";")[0] }}</small>
                        </td>
                        <td>
                            <div class="versions">
                                <code
                                    v-for="version in compactLock(entry.lock)
                                        .split(';')
                                        .slice(1)"
                                    :key="version"
                                    >{{ version.replace("=", " ") }}</code
                                >
                            </div>
                        </td>
                        <td>
                            <code>{{ entry.image }}</code>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
</template>
<style scoped>
.catalog {
    min-width: 0;
    display: grid;
    gap: 16px;
    overflow-wrap: anywhere;
}
.catalog h2,
.catalog p {
    margin: 0;
}
.bar,
.links,
.versions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
}
.bar {
    justify-content: space-between;
}
.links input {
    max-width: 100%;
    min-width: 0;
}
fieldset {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 175px), 1fr));
    align-items: end;
    gap: 12px;
    margin: 0 0 6px;
    border: 0;
    padding: 0;
    min-width: 0;
}
label,
.resolved {
    display: grid;
    gap: 8px;
    min-width: 0;
}
fieldset input,
fieldset select {
    width: 100%;
    min-width: 0;
}
.resolved {
    padding: 14px 16px;
    background: #f1f8f7;
    border-left: 3px solid #08766e;
}
.recent {
    overflow: auto;
    max-height: 56vh;
}
.recent table {
    width: 100%;
    min-width: 680px;
    table-layout: fixed;
}
.recent th:last-child {
    width: 40%;
}
.recent thead {
    position: sticky;
    top: 0;
}
.recent small {
    display: block;
    font-weight: 400;
    margin-top: 4px;
}
.versions code {
    color: #145d58;
    background: #e1f1ef;
    padding: 3px 6px;
    border-radius: 4px;
}
</style>
