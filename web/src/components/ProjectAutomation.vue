<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { readAutomation, type Environment } from "../api/automation";
import {
    latestBuildCandidate,
    stageLimits,
    type PipelineDraft,
    type PipelineStage,
} from "../api/buildTasks";
import { readWorkflow, initializeWorkflow } from "../api/upstreamWorkflow";
import { readTargetProfile } from "../utils/targetProfile";
import {
    analyzeCandidate,
    type RecipeCandidate,
} from "../utils/recipeCandidates";
import { chooseRecipe, recoveryPlan } from "../utils/recipeSelection";
import {
    composeService,
    parseInputs,
    suggestInfo,
    withRuntimeDependency,
} from "../utils/containerRecipes";
import { nativeServiceScript } from "../utils/nativeServiceScript";
import StageLimitsEditor from "./StageLimitsEditor.vue";
import RecipeInputFields from "./RecipeInputFields.vue";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{
    quick?: boolean;
    project: { id: string; name: string; repository: string; source: string };
}>();
const emit = defineEmits<{ close: []; saved: [] }>();
const open = ref(true);
const busy = ref(false);
const error = ref("");
const executable = ref("");
const parameters = ref("");
const files = ref("");
const commit = ref("");
const adapt = ref("");
const version = ref("");
const item = ref<RecipeCandidate>();
const reason = ref("");
const presets = ref<Environment[]>([]);
const localEnvironment = ref<Environment>();
const fixedImage = /^(?:[a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}$/;
const preset = ref("");
const fallback = ref("");
const recoverCold = ref(true);
const recovery = computed(() => {
    if (!item.value || !preset.value) return;
    if (!recoverCold.value)
        return fallback.value
            ? {
                  environment: fallback.value,
                  command: item.value.command,
                  cold: false,
              }
            : undefined;
    return recoveryPlan(item.value.command, preset.value, fallback.value);
});
const start = ref("");
const info = ref("");
const options = computed(() =>
    presets.value.filter(
        (env) => env.executor === item.value?.executor && !env.dependency,
    ),
);
watch(open, (value) => {
    if (!value) emit("close");
});
watch([executable, parameters, files], () => {
    item.value = undefined;
    error.value = "";
});
watch(preset, () => {
    if (preset.value === fallback.value) fallback.value = "";
});

async function analyze(quick = false) {
    busy.value = true;
    error.value = "";
    item.value = undefined;
    fallback.value = "";
    localEnvironment.value = undefined;
    try {
        const input = parseInputs(
            executable.value,
            parameters.value,
            files.value,
        );
        const id = props.project.id;
        if ((await readWorkflow(id))?.revision)
            throw new Error("项目已有流水线，请在流水线编排中修改。");
        const [candidate, policy, target] = await Promise.all([
            latestBuildCandidate(id, true),
            readAutomation(),
            readTargetProfile(),
        ]);
        if (!candidate?.commitSha || !policy || !target)
            throw new Error("未取得上游提交、目标 DSM 或平台设置。");
        const result = await analyzeCandidate(id, candidate.commitSha, input);
        const selected = chooseRecipe(
            result.items,
            result.composeFiles,
            result.truncated,
        );
        const entry = result.items.find((i) => i.runtime && !i.launch);
        if (
            entry &&
            !result.composeFiles.length &&
            !selected.item?.launch &&
            !selected.item?.compose
        )
            throw new Error(entry.hint);
        const recipe = selected.item;
        if (!recipe)
            throw new Error(
                [
                    selected.reason,
                    ...result.notes,
                    ...result.containers.flatMap((row) => row.checks),
                ].join(" "),
            );
        commit.value = candidate.commitSha;
        const manifest = result.containers.find(
            (row) =>
                recipe.command.includes(" " + row.digest + " ") ||
                recipe.command.endsWith(" " + row.digest),
        );
        adapt.value =
            manifest?.adaptationDigest &&
            /^[a-f0-9]{64}$/.test(manifest.adaptationDigest) &&
            (recipe.manifest ||
                (recipe.launch?.includes("./sspks-run") && !recipe.dependency))
                ? "# sspks-adapt=" +
                  candidate.commitSha +
                  ":" +
                  manifest.adaptationDigest
                : "";
        version.value = candidate.ref ?? "";
        presets.value = policy.environments;
        item.value = recipe;
        reason.value = selected.reason;
        preset.value =
            options.value.length === 1 || quick
                ? (options.value[0]?.name ?? "")
                : "";
        if (quick)
            fallback.value =
                options.value.find((o) => o.image !== options.value[0]?.image)
                    ?.name ?? "";
        start.value =
            recipe.launch ?? (recipe.template === "go" ? "./dist/app" : "");
        const tagged = ["RELEASE", "TAG", "LATEST_TAG"].includes(
            props.project.source,
        );
        const base = suggestInfo(
            "",
            props.project.repository,
            tagged
                ? version.value.replace(/^[^0-9]+(?=[0-9]+[.])/, "")
                : "1.0-1",
            target.firmware,
            recipe.port ?? "",
            !!recipe.compose,
        );
        if (!/^version=/m.test(base))
            throw new Error(
                "上游版本不是可用的数字版本，请在编排中设置版本规则。",
            );
        info.value = withRuntimeDependency(base, recipe.dependency);
        if (
            policy.protectedIds.some((name) =>
                info.value.includes('package="' + name + '"'),
            )
        )
            throw new Error(
                "此套件已启用发布保护，请在编排中配置对应的审批策略。",
            );
        if (!options.value.length) {
            localEnvironment.value = {
                name: "项目构建环境",
                executor: recipe.executor,
                image: "",
                dependency: null,
            };
            preset.value = localEnvironment.value.name;
        } else if (quick) await initialize();
    } catch (e) {
        item.value = undefined;
        error.value = e instanceof Error ? e.message : "分析失败。";
    } finally {
        busy.value = false;
    }
}
function draft(name: string, override?: string): PipelineDraft {
    const selected = item.value!;
    const env =
        options.value.find((option) => option.name === name) ??
        localEnvironment.value;
    if (!env || !fixedImage.test(env.image))
        throw new Error("请填写固定镜像摘要或包含摘要的镜像地址。");
    const main: PipelineStage = {
        stepKey: "app",
        name: "构建应用",
        executor: selected.executor,
        command:
            (override ?? selected.command) +
            (adapt.value &&
            (selected.compose || start.value === selected.launch)
                ? "\n" + adapt.value
                : ""),
        image: env.image,
        workDirectory: selected.workDirectory,
        artifactPath: selected.artifactPath,
        inputSteps: [],
    };
    for (const [key] of stageLimits) main[key] = env[key] ?? null;
    const stages = [main];
    let serviceScript = "";
    if (selected.compose) {
        stages.push({
            stepKey: "compose",
            name: "归档服务",
            executor: "compose",
            command: "",
            image: env.image,
            workDirectory: ".",
            artifactPath: "input:app/sspks-bundle/compose.yaml",
            inputSteps: ["app"],
        });
        serviceScript = composeService(selected.port ?? "");
        if (!serviceScript)
            throw new Error(
                "没有唯一的 HTTP 端口，请在编排中单独配置状态检查。",
            );
    } else
        serviceScript = nativeServiceScript(
            start.value,
            "data",
            "",
            180,
            selected.artifactPath === "sspks-native" ? "sspks-native" : ".",
        );
    return {
        packageStep: stages[stages.length - 1].stepKey,
        stages,
        packageInfo: info.value,
        serviceScript,
    };
}
async function initialize() {
    busy.value = true;
    error.value = "";
    try {
        const setup = {
            commitSha: commit.value,
            startNow: props.quick,
            recipe: draft(preset.value),
            fallback: recovery.value
                ? draft(recovery.value.environment, recovery.value.command)
                : null,
        };
        const result = await initializeWorkflow(props.project.id, setup);
        if (!result?.scheduled || !result.revision)
            throw new Error("没有收到调度启用结果，请刷新后核对。");
        emit("saved");
    } catch (e) {
        error.value = e instanceof Error ? e.message : "创建失败。";
    } finally {
        busy.value = false;
    }
}
onMounted(() => analyze(props.quick));
</script>
<template>
    <AdminFormDialog
        v-model="open"
        :title="project.name + ' · 自动接入'"
        :busy="busy"
    >
        <form class="setup" @submit.prevent="initialize">
            <fieldset :disabled="busy">
                <RecipeInputFields
                    v-model:executable="executable"
                    v-model:parameters="parameters"
                    v-model:files="files"
                />
                <button type="button" class="secondary" @click="analyze()">
                    重新分析
                </button>
                <p v-if="busy" role="status">正在处理，请稍候…</p>
                <p v-if="error" role="alert" class="error">{{ error }}</p>
                <template v-if="item">
                    <strong
                        >{{ version }} · {{ commit.slice(0, 8) }} ·
                        {{ item.template }}</strong
                    >
                    <p v-if="item.compose">
                        <strong>安装后由 Container Manager 运行容器</strong
                        >。群晖需要安装 Container Manager
                        并支持容器。即使镜像已随包分发，也需要它来启动服务。
                    </p>
                    <p v-else>
                        <strong>安装后在 DSM 原生运行</strong>。群晖无需安装
                        Container Manager。<span v-if="item.dependency"
                            >需要运行时套件 {{ item.dependency }}。</span
                        >
                    </p>
                    <p>{{ reason }} {{ item.hint }}</p>
                    <p v-if="adapt">
                        新提交会重新分析入口、端口和挂载目标。权限或数据来源变化时停止自动适配。
                    </p>
                    <p v-if="item.convert">
                        指定的只读文件和持久目录初始内容会随包分发。未指定的相对目录须为空，将转成命名卷。
                    </p>
                    <template v-if="localEnvironment">
                        <p>
                            没有匹配的
                            {{ item.executor }}
                            环境。填写的镜像和额度仅保存在本项目配方中，不修改全局预设。
                        </p>
                        <label
                            >项目构建镜像 · {{ item.executor }}
                            <input
                                v-model.trim="localEnvironment.image"
                                required
                                placeholder="镜像地址@sha256:… 或已导入的 sha256:…"
                                :aria-invalid="
                                    !!localEnvironment.image &&
                                    !fixedImage.test(localEnvironment.image)
                                "
                                title="请填写镜像 SHA-256 摘要，共 64 位小写十六进制字符"
                            />
                        </label>
                        <small
                            v-if="
                                localEnvironment.image &&
                                !fixedImage.test(localEnvironment.image)
                            "
                            class="error"
                        >
                            请使用 sha256: 加 64
                            位小写十六进制摘要，不能只填标签。
                        </small>
                        <StageLimitsEditor :value="localEnvironment" />
                    </template>
                    <label v-else
                        >主构建环境 · {{ item.executor }}
                        <select v-model="preset" required>
                            <option value="">选择固定镜像环境</option>
                            <option
                                v-for="option in options"
                                :key="option.name"
                                :value="option.name"
                            >
                                {{ option.name }} · {{ option.image }}
                            </option>
                        </select>
                    </label>
                    <label v-if="options.length > 1"
                        >备用构建环境
                        <select v-model="fallback">
                            <option value="">沿用主环境</option>
                            <option
                                v-for="option in options.filter(
                                    (o) => o.name !== preset,
                                )"
                                :key="option.name"
                                :value="option.name"
                            >
                                {{ option.name }}
                            </option>
                        </select>
                    </label>
                    <label
                        v-if="item.command.startsWith('# sspks-cache=project')"
                    >
                        <input type="checkbox" v-model="recoverCold" />
                        构建失败时跳过层缓存重建一次
                    </label>
                    <small v-if="recovery?.cold"
                        >备用环境 {{ recovery.environment }} ·
                        使用相同提交和打包配置，不读写项目层缓存。</small
                    >
                    <label v-if="!item.compose"
                        >前台启动命令<input
                            v-model.trim="start"
                            required
                            maxlength="2048"
                    /></label>
                    <details>
                        <summary>查看构建命令与套件属性</summary>
                        <pre>{{ item.command || item.executor }}</pre>
                        <pre>{{ info }}</pre>
                    </details>
                    <p>
                        每小时整点按北京时间检查上游。新版本依次执行构建、组包、静态校验、自动审批和发布。发布保护仍生效。
                    </p>
                    <button
                        type="submit"
                        :disabled="
                            !preset ||
                            (!!localEnvironment &&
                                !fixedImage.test(localEnvironment.image))
                        "
                    >
                        {{
                            quick ? "启用并立即构建" : "批准配方并启用自动发布"
                        }}
                    </button>
                </template>
            </fieldset>
        </form>
    </AdminFormDialog>
</template>
<style scoped>
.setup fieldset {
    display: grid;
    gap: 12px;
    min-width: 0;
    padding: 0;
    border: 0;
}
.setup p {
    margin: 0;
}
.setup pre {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
.setup button {
    justify-self: start;
}
.setup select,
.setup input {
    width: 100%;
    min-width: 0;
}
</style>
