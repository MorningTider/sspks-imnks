<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { readAutomation, type Environment } from "../api/automation";
import {
    latestBuildCandidate,
    stageLimits,
    type PipelineDraft,
    type PipelineStage,
    type ReleaseAsset,
    type UpstreamProject,
} from "../api/buildTasks";
import {
    readWorkflow,
    initializeWorkflow,
    type ReleaseSetup,
} from "../api/upstreamWorkflow";
import { calendarLabel } from "../utils/workflowCalendar";
import { readTargetProfile } from "../utils/targetProfile";
import {
    analyzeCandidate,
    type RecipeCandidate,
} from "../utils/recipeCandidates";
import { chooseRecipe, recoveryPlan } from "../utils/recipeSelection";
import {
    composeService,
    parseInputs,
    revisionTagVersion,
    suggestInfo,
    withRuntimeDependency,
} from "../utils/containerRecipes";
import { nativeServiceScript } from "../utils/nativeServiceScript";
import StageLimitsEditor from "./StageLimitsEditor.vue";
import RecipeInputFields from "./RecipeInputFields.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import ReleaseSpkSetup from "./ReleaseSpkSetup.vue";

const props = withDefaults(
    defineProps<{
        quick?: boolean;
        minute?: number;
        mode?: "auto" | "source" | "release";
        project: UpstreamProject;
    }>(),
    { mode: "auto" },
);
const emit = defineEmits<{ close: []; saved: []; configure: [] }>();
const open = ref(true);
const busy = ref(false);
const error = ref("");
const executable = ref("");
const parameters = ref("");
const files = ref("");
const commit = ref("");
const adapt = ref("");
const version = ref("");
const tagged = ["RELEASE", "TAG", "LATEST_TAG"].includes(props.project.source);
const revisionVersion = computed(() =>
    tagged ? revisionTagVersion(version.value) : "",
);
const blocked = ref(false);
const expectedRevision = ref<string>();
const confirmed = ref(false);
const schedule = ref("");
const spks = ref<ReleaseAsset[]>([]);
const releaseMode = ref(false);
const canSwitchSource = computed(
    () =>
        props.mode === "auto" &&
        spks.value.length > 0 &&
        !props.project.releaseAssetSuffix,
);
const prefix = computed(() =>
    props.project.source === "RELEASE"
        ? props.project.releaseTagPrefix
        : props.project.source === "LATEST_TAG"
          ? props.project.refName
          : "",
);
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
    confirmed.value = false;
    error.value = "";
});
watch(preset, () => {
    if (preset.value === fallback.value) fallback.value = "";
});
watch(
    [preset, fallback, recoverCold, start, localEnvironment],
    () => {
        confirmed.value = false;
    },
    { deep: true },
);

async function load(quick = false) {
    if (busy.value) return;
    busy.value = true;
    blocked.value = false;
    error.value = "";
    item.value = undefined;
    confirmed.value = false;
    expectedRevision.value = undefined;
    commit.value = "";
    releaseMode.value = false;
    spks.value = [];
    try {
        const { id, source, releaseAssetSuffix } = props.project;
        const workflow = await readWorkflow(id);
        if (!workflow) throw new Error("无法读取项目流水线。");
        if (workflow.revision && !workflow.monitorOnly) {
            blocked.value = true;
            return;
        }
        if (workflow.monitorOnly) {
            if (!workflow.revision)
                throw new Error("请重新读取现有流水线的修订。");
            expectedRevision.value = workflow.revision;
            schedule.value = calendarLabel(
                workflow.calendar,
                workflow.intervalMinutes,
            );
        } else {
            schedule.value = props.minute
                ? "每小时第 " + props.minute + " 分"
                : "每小时整点";
        }
        if (props.mode === "source" && releaseAssetSuffix)
            throw new Error(
                "项目已绑定成品 SPK 附件规则。请先编辑项目，清除附件规则并保存，再从源码构建。",
            );
        if (
            (props.mode === "release" || releaseAssetSuffix) &&
            source !== "RELEASE"
        )
            throw new Error(
                "获取成品 SPK 需要以正式 Release 为版本来源，请编辑项目或编排流水线。",
            );
        const candidate = await latestBuildCandidate(id, true);
        if (!candidate?.commitSha)
            throw new Error("未发现符合项目条件的上游版本。");
        if (
            props.mode !== "source" &&
            source === "RELEASE" &&
            candidate.source === "RELEASE"
        ) {
            spks.value = candidate.assets.filter((asset) =>
                /\.spk$/i.test(asset.name),
            );
        }
        if (releaseAssetSuffix && !spks.value.length)
            throw new Error("未发现符合项目规则的 SPK，请核对项目附件规则。");
        if (props.mode === "release" && !spks.value.length)
            throw new Error(
                "正式 Release 中未发现成品 SPK 附件。可改选「从源码构建 SPK」。",
            );
        if (spks.value.length && !candidate.ref)
            throw new Error("无法获取 Release 标签。");
        commit.value = candidate.commitSha;
        version.value = candidate.ref ?? "";
        releaseMode.value = spks.value.length > 0;
    } catch (e) {
        error.value =
            e instanceof Error ? e.message : "读取项目配置或版本失败。";
    } finally {
        busy.value = false;
    }
    if (commit.value && !releaseMode.value)
        await analyze(quick && !expectedRevision.value);
}

function switchSource() {
    if (!canSwitchSource.value) return;
    if (releaseMode.value) return analyze();
    item.value = undefined;
    error.value = "";
    releaseMode.value = true;
}

async function analyze(quick = false) {
    if (
        busy.value ||
        !commit.value ||
        props.mode === "release" ||
        props.project.releaseAssetSuffix
    )
        return;
    releaseMode.value = false;
    confirmed.value = false;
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
        const [policy, target] = await Promise.all([
            readAutomation(),
            readTargetProfile(),
        ]);
        if (!policy || !target) throw new Error("未取得目标 DSM 或平台设置。");
        const result = await analyzeCandidate(
            props.project.id,
            commit.value,
            input,
        );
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
                  commit.value +
                  ":" +
                  manifest.adaptationDigest
                : "";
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
        const base = suggestInfo(
            "",
            props.project.repository,
            tagged
                ? revisionVersion.value ||
                      version.value.match(/[0-9]+(?:[._-][0-9]+)+$/)?.[0] ||
                      ""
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
        }
    } catch (e) {
        item.value = undefined;
        error.value = e instanceof Error ? e.message : "分析失败。";
    } finally {
        busy.value = false;
    }
    if (quick && item.value && !localEnvironment.value) await initialize();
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
async function initialize(release?: ReleaseSetup) {
    if (
        busy.value ||
        blocked.value ||
        !commit.value ||
        releaseMode.value !== !!release
    )
        return;
    if (
        !release &&
        (!item.value || (expectedRevision.value && !confirmed.value))
    )
        return;
    busy.value = true;
    error.value = "";
    try {
        const base = {
            commitSha: commit.value,
            startNow: true,
            expectedRevision: expectedRevision.value,
            minute: expectedRevision.value ? undefined : props.minute,
        };
        const setup = release
            ? { ...base, release }
            : {
                  ...base,
                  recipe: draft(preset.value),
                  fallback: recovery.value
                      ? draft(
                            recovery.value.environment,
                            recovery.value.command,
                        )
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
onMounted(() => load(props.quick));
</script>
<template>
    <AdminFormDialog
        v-model="open"
        :title="project.name + ' · 自动接入'"
        :busy="busy"
    >
        <div class="automation">
            <p v-if="busy" role="status">正在处理，请稍候…</p>
            <p v-if="blocked" role="status">
                项目已有流水线，自动接入不会覆盖现有配置。请在编排中调整触发时间和发布步骤。
            </p>
            <template v-if="!blocked && commit">
                <p>
                    <code>{{ project.repository }}</code>
                    <span v-if="prefix">
                        · 标签前缀 <code>{{ prefix }}</code></span
                    >
                </p>
                <p v-if="expectedRevision">
                    当前项目只检查版本。确认后将沿用原检查时间（{{
                        schedule
                    }}），启用自动发布，并将首次运行立即加入队列。
                </p>
                <p v-else>{{ schedule }}检查上游，发现新版本时运行流水线。</p>
                <button
                    v-if="canSwitchSource"
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="switchSource"
                >
                    {{ releaseMode ? "改从源码构建" : "改用 Release 中的 SPK" }}
                </button>
            </template>
            <template
                v-if="!blocked && !releaseMode && (commit || mode === 'source')"
            >
                <strong
                    >获取源码 → 构建应用 → 生成 SPK → 校验套件 → 审批 →
                    发布</strong
                >
                <p>
                    如果自动配方不适用，可在平台手动编排流水线，设置构建命令、产物路径和套件信息。
                </p>
            </template>
            <ReleaseSpkSetup
                v-if="releaseMode"
                :assets="spks"
                :tag="version"
                :saved-pattern="project.releaseAssetSuffix"
                :busy="busy"
                @enable="initialize"
            />
            <form
                v-else-if="commit"
                class="setup"
                @submit.prevent="initialize()"
            >
                <fieldset :disabled="busy">
                    <RecipeInputFields
                        v-model:executable="executable"
                        v-model:parameters="parameters"
                        v-model:files="files"
                    />
                    <button type="button" class="secondary" @click="analyze()">
                        重新分析
                    </button>
                    <template v-if="item">
                        <strong
                            >{{ version }} · {{ commit.slice(0, 8) }} ·
                            {{ item.template }}</strong
                        >
                        <p v-if="revisionVersion">
                            INFO 建议版本 <code>{{ revisionVersion }}</code>。
                            以上游修订号为起点，已占用的修订号会自动跳过。
                        </p>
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
                            v-if="
                                item.command.startsWith('# sspks-cache=project')
                            "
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
                            首次运行立即入队。流水线依次执行构建、组包、静态校验、自动审批和发布。发布保护仍生效。
                        </p>
                        <label v-if="expectedRevision">
                            <input
                                v-model="confirmed"
                                type="checkbox"
                                required
                            />
                            我已核对配方和再分发权限，确认将当前版本检查升级为自动发布流水线。
                        </label>
                        <button
                            type="submit"
                            :disabled="
                                !preset ||
                                (!!expectedRevision && !confirmed) ||
                                (!!localEnvironment &&
                                    !fixedImage.test(localEnvironment.image))
                            "
                        >
                            启用自动发布并立即构建
                        </button>
                    </template>
                </fieldset>
            </form>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <div v-if="!busy" class="config-row-actions">
                <button
                    v-if="error"
                    type="button"
                    class="secondary"
                    @click="load()"
                >
                    重新检测版本
                </button>
                <button
                    type="button"
                    class="secondary"
                    @click="emit('configure')"
                >
                    编排流水线
                </button>
            </div>
        </div>
    </AdminFormDialog>
</template>
<style scoped>
.automation,
.setup fieldset {
    display: grid;
    gap: 12px;
    min-width: 0;
    padding: 0;
    border: 0;
}
.automation p {
    margin: 0;
    overflow-wrap: anywhere;
}
.setup pre {
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
.automation button {
    justify-self: start;
}
.setup select,
.setup input:not([type="checkbox"]) {
    width: 100%;
    min-width: 0;
}
</style>
