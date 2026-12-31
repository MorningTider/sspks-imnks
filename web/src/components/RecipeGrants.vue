<script setup lang="ts">
import { computed, ref, watch } from "vue";
import {
    listBuildProjects,
    type UpstreamProject,
    type BuildProject,
    type PipelineRevision,
} from "../api/buildTasks";
import {
    recipeDirectory,
    grantRecipe,
    revokeRecipe,
    previewRecipe,
    type RecipeDirectory,
    type RecipeReuse,
} from "../api/recipeGrants";
import { readInfoField, writeInfoField } from "../utils/packageInfo";
import { suggestInfo } from "../utils/containerRecipes";

const props = defineProps<{
    project: UpstreamProject;
    commit: string;
    version: string;
    disabled: boolean;
    allowReceive: boolean;
}>();
const emit = defineEmits<{
    apply: [request: RecipeReuse, automatic: boolean];
}>();
const busy = ref(false);
const error = ref("");
const notice = ref("");
const directory = ref<RecipeDirectory>();
const targets = ref<BuildProject[]>([]);
const source = ref("");
const target = ref("");
const grant = ref("");
const reviewed = ref(false);
const approved = ref(false);
const automatic = ref(false);
const preview = ref<PipelineRevision>();
const packageInfo = ref("");
const selected = computed(() =>
    directory.value?.versions.find(
        (row) =>
            row.revisionId === source.value.split("/")[1] &&
            row.recipeKey === source.value.split("/")[0],
    ),
);
watch([target, source], () => {
    approved.value = false;
});
watch(grant, resetPreview);
watch(packageInfo, () => {
    reviewed.value = false;
});

function resetPreview() {
    automatic.value = false;
    preview.value = undefined;
    reviewed.value = false;
    packageInfo.value = "";
}

async function update(action: () => Promise<void>) {
    if (busy.value || props.disabled) return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        await action();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "处理配方授权失败。";
    } finally {
        busy.value = false;
    }
}

function load() {
    return update(async () => {
        resetPreview();
        grant.value = "";
        approved.value = false;
        const result = await recipeDirectory(props.project.id);
        if (!result) throw new Error("未能读取授权范围。");
        directory.value = result;
        targets.value = result.versions.length
            ? ((await listBuildProjects()) ?? []).filter(
                  (p) =>
                      p.id !== props.project.id &&
                      p.repository?.startsWith("https://"),
              )
            : [];
    });
}

function authorize() {
    return update(async () => {
        const version = selected.value;
        if (!approved.value || !version || !target.value) return;
        const result = await grantRecipe(
            props.project.id,
            version,
            target.value === "organization" ? null : target.value,
        );
        if (!result) throw new Error("未收到授权结果。");
        directory.value = result;
        approved.value = false;
        notice.value = "授权已保存，目标项目需复核后再接入。";
    });
}

function revoke(id: string) {
    return update(async () => {
        const result = await revokeRecipe(props.project.id, id);
        if (!result) throw new Error("未收到撤销结果。");
        directory.value = result;
        notice.value = "授权已撤销。已保存的独立配方继续生效。";
    });
}

function inspect() {
    return update(async () => {
        resetPreview();
        if (!grant.value) return;
        const result = await previewRecipe(props.project.id, grant.value);
        if (!result) throw new Error("授权已变化，请刷新后再试。");
        const origin = result.packageInfoSource || result.packageInfo;
        const info = suggestInfo(
            "",
            props.project.repository,
            props.version,
            "",
            "",
            result.stages.some((s) => s.executor === "compose"),
        );
        let next = origin;
        for (const field of [
            "package",
            "displayname",
            "description",
            "version",
        ])
            next = writeInfoField(next, field, readInfoField(info, field));
        packageInfo.value = next;
        preview.value = result;
    });
}

function apply() {
    if (
        !preview.value ||
        !reviewed.value ||
        !grant.value ||
        busy.value ||
        props.disabled ||
        !props.allowReceive
    )
        return;
    if (
        !readInfoField(packageInfo.value, "version") ||
        !readInfoField(packageInfo.value, "package") ||
        readInfoField(packageInfo.value, "package").toLowerCase() ===
            readInfoField(preview.value.packageInfo, "package").toLowerCase()
    ) {
        error.value = "请为目标项目单独填写套件 ID 和版本。";
        return;
    }
    emit(
        "apply",
        { grantId: grant.value, packageInfo: packageInfo.value },
        automatic.value,
    );
}
</script>
<template>
    <details class="reuse">
        <summary>完整配方复用与授权</summary>
        <p>
            先在源项目的「构建配方目录」发布已审批修订。此处可单独授权多步编译、服务脚本与升级策略，不转移项目凭据、验收设备和已有审批结果。
        </p>
        <fieldset :disabled="disabled || busy">
            <button type="button" class="secondary" @click="load">
                {{ busy ? "处理中…" : directory ? "刷新授权" : "加载授权" }}
            </button>
            <template v-if="directory">
                <section v-if="allowReceive">
                    <h3>用已授权配方接入</h3>
                    <p v-if="!directory.received.length">
                        当前仓库没有收到完整配方授权。
                    </p>
                    <template v-else>
                        <label
                            >来源与版本<select v-model="grant">
                                <option value="">选择一个版本</option>
                                <option
                                    v-for="item in directory.received"
                                    :key="item.id"
                                    :value="item.id"
                                >
                                    {{ item.recipeKey }} v{{ item.version }} ·
                                    {{ item.sourceRepository }}
                                </option>
                            </select></label
                        >
                        <button
                            type="button"
                            class="secondary"
                            :disabled="!grant"
                            @click="inspect"
                        >
                            查看完整配方
                        </button>
                        <template v-if="preview">
                            <p>
                                目标提交 <code>{{ commit }}</code>，组包步骤
                                {{
                                    preview.packageStep
                                }}。发布审批按下方选择单独设置。请核对运行时、脚本中的固定路径和依赖归档。
                            </p>
                            <pre>{{
                                JSON.stringify(
                                    {
                                        stages: preview.stages,
                                        serviceScript: preview.serviceScript,
                                        preUpgrade: preview.preUpgrade,
                                        postUpgrade: preview.postUpgrade,
                                        upgradePolicy: preview.upgradePolicy,
                                        cleanupAfterUpgrade:
                                            preview.cleanupAfterUpgrade,
                                    },
                                    null,
                                    2,
                                )
                            }}</pre>
                            <label
                                >目标套件 INFO<textarea
                                    rows="9"
                                    v-model="packageInfo"
                                />
                            </label>
                            <label
                                ><input
                                    type="checkbox"
                                    v-model="automatic"
                                />允许此项目通过校验和验收后自动审批发布，未选择时由人工审批</label
                            >
                            <label
                                ><input
                                    type="checkbox"
                                    v-model="reviewed"
                                />已核对配方、目标架构和套件标识，确认适用于此仓库</label
                            >
                            <button
                                type="button"
                                :disabled="!reviewed"
                                @click="apply"
                            >
                                {{
                                    automatic
                                        ? "启用自动发布并首跑"
                                        : "启用并首跑，发布前人工审批"
                                }}
                            </button>
                        </template>
                    </template>
                </section>
                <section v-if="directory.versions.length">
                    <h3>授权其他项目使用本项目的配方</h3>
                    <label
                        >已发布版本<select v-model="source">
                            <option value="">请选择</option>
                            <option
                                v-for="item in directory.versions"
                                :key="item.recipeKey + item.version"
                                :value="item.recipeKey + '/' + item.revisionId"
                            >
                                {{ item.recipeKey }} v{{ item.version }} ·
                                {{ item.revisionId.slice(0, 8) }}
                            </option>
                        </select></label
                    >
                    <label
                        >授权范围<select v-model="target">
                            <option value="">请选择目标项目</option>
                            <option
                                v-for="row in targets"
                                :key="row.id"
                                :value="row.id"
                            >
                                {{ row.name }} · {{ row.repository }}
                            </option>
                            <option value="organization">
                                相同 Git 组织下的所有仓库（含将来新增）
                            </option>
                        </select></label
                    >
                    <p v-if="target === 'organization'">
                        只匹配相同 HTTPS
                        站点和完整上级路径，不包括其他子组。请确认该路径由同一组织管理。
                    </p>
                    <label
                        ><input
                            v-model="approved"
                            type="checkbox"
                        />已确认该版本的脚本、挂载和归档可供所选范围使用</label
                    >
                    <button
                        type="button"
                        :disabled="!approved || !target || !selected"
                        @click="authorize"
                    >
                        保存授权
                    </button>
                </section>
                <p v-else>本项目还没有发布配方版本。</p>
                <p v-for="row in directory.issued" :key="row.id">
                    {{ row.recipeKey }} v{{ row.version }} ·
                    {{ row.targetId ? "项目" : "组织" }}
                    {{ row.targetRepository }}
                    <button
                        type="button"
                        class="secondary"
                        @click="revoke(row.id)"
                    >
                        撤销授权
                    </button>
                </p>
            </template>
        </fieldset>
        <p role="status" v-if="notice">{{ notice }}</p>
        <p role="alert" v-if="error" class="error">{{ error }}</p>
    </details>
</template>
<style scoped>
.reuse {
    min-width: 0;
    overflow-wrap: anywhere;
}
fieldset,
section {
    display: grid;
    min-width: 0;
    gap: 0.75rem;
    padding: 0.6rem 0;
    border: none;
}
select,
textarea {
    width: 100%;
    min-width: 0;
}
pre {
    max-height: 20rem;
    overflow: auto;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
