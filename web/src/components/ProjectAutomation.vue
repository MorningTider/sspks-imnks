<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import RecipeGrants from "./RecipeGrants.vue";
import type { RecipeReuse } from "../api/recipeGrants";
import { readAutomation, type Environment } from "../api/automation";
import {
    resolveToolchain,
    type ToolchainResolution,
} from "../api/toolchainResolution";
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
    workflowDiscovery,
    initializeWorkflow,
    type ReleaseSetup,
} from "../api/upstreamWorkflow";
import { calendarLabel } from "../utils/workflowCalendar";
import { readInfoField, writeInfoField } from "../utils/packageInfo";
import {
    managedTool,
    automaticPresetLock,
    fixedImage,
    platformForArchitecture,
} from "../utils/toolVersions";
import {
    readTargetProfile,
    type TargetArchitecture,
    type InventoryProfile,
} from "../utils/targetProfile";
import {
    analyzeCandidate,
    type RecipeCandidate,
} from "../utils/recipeCandidates";
import { webStage } from "../utils/sourcePlans";
import { chooseRecipe, recoveryPlan } from "../utils/recipeSelection";
import {
    composeService,
    parseInputs,
    revisionTagVersion,
    suggestInfo,
    withRuntimeDependency,
} from "../utils/containerRecipes";
import {
    nativeServiceScript,
    nativeUpgradePolicy,
} from "../utils/nativeServiceScript";
import StageLimitsEditor from "./StageLimitsEditor.vue";
import RecipeInputFields from "./RecipeInputFields.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import ReleaseSpkSetup from "./ReleaseSpkSetup.vue";
import OnboardingReview from "./OnboardingReview.vue";
import { onboardingReview, type ReviewSource } from "../utils/onboardingReview";

const props = withDefaults(
    defineProps<{
        quick?: boolean;
        minute?: number;
        mode?: "auto" | "source" | "release";
        architecture?: "auto" | TargetArchitecture;
        project: UpstreamProject;
    }>(),
    { mode: "auto", architecture: "auto" },
);
const emit = defineEmits<{
    close: [];
    saved: [manual: boolean];
    configure: [];
    acceptance: [];
}>();
const open = ref(true);
let disposed = false;
const busy = ref(false);
const pending = ref("");
const discovering = ref(false);
let continueQuick = false;
const lastAttempt = ref("");
const backgroundEnabled = ref(false);
let poll: ReturnType<typeof setTimeout> | undefined;

function stopPolling() {
    clearTimeout(poll);
    pending.value = "";
    discovering.value = false;
    continueQuick = false;
}

function followReceipt(id: string) {
    pending.value = id;
    clearTimeout(poll);
    if (!disposed && open.value) poll = setTimeout(checkOnboarding, 2000);
}

async function checkOnboarding() {
    const expected = pending.value;
    if (!expected || disposed || !open.value) return;
    clearTimeout(poll);
    try {
        if (discovering.value) {
            const progress = await workflowDiscovery(props.project.id);
            if (disposed || !open.value || expected !== pending.value) return;
            if (!progress || progress.id !== expected)
                throw new Error("后台识别记录已更新，请重新打开接入设置。");
            if (progress.state === "PENDING") {
                followReceipt(expected);
                return;
            }
            if (progress.state !== "READY" || !progress.commitSha)
                throw new Error(
                    progress.message || "后台识别未成功，请重新检查。",
                );
            const quick = continueQuick && progress.mode === props.mode;
            stopPolling();
            await load(quick, progress.commitSha);
            return;
        }
        const status = await readWorkflow(props.project.id);
        if (disposed || !open.value || expected !== pending.value) return;
        if (!status || status.onboarding?.id !== expected)
            throw new Error("后台接入记录已更新，请重新打开接入设置。");
        if (status.onboarding.state === "PENDING") {
            followReceipt(expected);
            return;
        }
        if (status.onboarding.state === "FAILED")
            throw new Error(
                status.onboarding.message ||
                    "后台接入未成功，请重新检查当前提交。",
            );
        if (!status.scheduled || !status.revision || status.monitorOnly)
            throw new Error("项目流水线已发生变化，请重新检查当前配置。");
        stopPolling();
        const mode = status.steps?.find((step) => step.kind === "APPROVAL")
            ?.settings?.approval?.mode;
        emit("saved", mode ? mode === "MANUAL" : manualApproval.value);
    } catch (failure) {
        if (expected !== pending.value || disposed || !open.value) return;
        stopPolling();
        error.value =
            failure instanceof Error
                ? failure.message
                : "接入状态查询失败，请重新检查。";
    }
}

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
const manualApproval = ref(false);
const flowName = computed(() =>
    manualApproval.value ? "人工审批流水线" : "自动发布流水线",
);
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
const analyzedSource = ref<ReviewSource>();
const review = computed(() =>
    analyzedSource.value
        ? onboardingReview(analyzedSource.value, item.value)
        : undefined,
);
const needsConfirmation = computed(
    () =>
        !!expectedRevision.value ||
        !!item.value?.node ||
        !!managedTool(item.value?.template ?? "") ||
        !!review.value?.issues.length,
);
const reason = ref("");
const alternatives = ref<RecipeCandidate[]>([]);
const matched = ref<ToolchainResolution>();
const webMatch = ref<ToolchainResolution>();
const matchError = ref("");
const presets = ref<Environment[]>([]);
const localEnvironment = ref<Environment>();
const preset = ref("");
const fallback = ref("");
const recoverCold = ref(true);
const recovery = computed(() => {
    if (
        !item.value ||
        !preset.value ||
        item.value.tools?.length ||
        item.value.node
    )
        return;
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
const dataDirectory = ref("data");
const architecture = ref(props.architecture);
const needsArchitecture = ref(false);
const profiles = ref<InventoryProfile[]>([]);
const profileKey = ref("");
const profile = computed(() =>
    profiles.value.find((p) => keyOf(p) === profileKey.value),
);
function keyOf(target: InventoryProfile) {
    return target.model + "@" + target.firmware;
}
function updateProfiles(list: InventoryProfile[]) {
    profiles.value = list;
    if (profile.value) return;
    profileKey.value =
        !profileKey.value && list.length === 1 ? keyOf(list[0]) : "";
}
async function selectProfile(event: Event) {
    if (busy.value || resolving.value) return;
    profileKey.value = (event.target as HTMLSelectElement).value;
    confirmed.value = false;
    if (releaseMode.value) return;
    architecture.value = profile.value?.buildArchitecture ?? props.architecture;
    await analyze();
}
const targetMissing = computed(
    () => !profile.value && (releaseMode.value || profiles.value.length > 0),
);
const suggestedInfo = ref("");
const info = computed(() =>
    item.value?.tools?.length || item.value?.compose
        ? writeInfoField(suggestedInfo.value, "arch", architecture.value)
        : suggestedInfo.value,
);
const targetPlatform = computed(() =>
    platformForArchitecture(readInfoField(info.value, "arch")),
);
const fixedTargetMismatch = computed(
    () =>
        !!item.value &&
        !item.value.tools?.length &&
        readInfoField(info.value, "arch") !== architecture.value,
);
const resolving = ref(false);
// 同一架构可被连续选中，用请求序号区分已过期的匹配结果。
let resolutionId = 0;
function clearEnvironment() {
    resolutionId++;
    resolving.value = false;
    preset.value = "";
    matched.value = undefined;
    webMatch.value = undefined;
    matchError.value = "";
    fallback.value = "";
    localEnvironment.value = undefined;
    confirmed.value = false;
}
const options = computed(() =>
    item.value?.tools?.length
        ? matched.value?.environment
            ? [matched.value.environment]
            : []
        : presets.value.filter(
              (env) =>
                  env.executor === item.value?.executor &&
                  !env.dependency &&
                  (!env.platform || env.platform === targetPlatform.value),
          ),
);
function pinImage() {
    if (!item.value) return;
    confirmed.value = false;
    fallback.value = "";
    localEnvironment.value = {
        name: "项目构建环境",
        executor: item.value.executor,
        image: matched.value?.image ?? "",
        dependency: null,
        platform: targetPlatform.value,
    };
    preset.value = localEnvironment.value.name;
}
function selectMatched() {
    if (!matched.value) return;
    confirmed.value = false;
    localEnvironment.value = undefined;
    preset.value = matched.value?.environment?.name ?? "平台自动匹配";
}
async function selectEnvironment(recipe: RecipeCandidate) {
    clearEnvironment();
    if (recipe.node) {
        const { script, onboarding } = recipe.node;
        localEnvironment.value = {
            name: recipe.template,
            executor: recipe.executor,
            image: script.image,
            dependency: onboarding.dependencyArchiveSha256 ?? null,
            platform: platformForArchitecture(onboarding.architecture),
        };
        preset.value = recipe.template;
        return;
    }
    if (!recipe.tools?.length) {
        if (!options.value.length) pinImage();
        else
            preset.value =
                options.value.length === 1 ? options.value[0].name : "";
        return;
    }
    const current = resolutionId;
    resolving.value = true;
    try {
        const match = await resolveToolchain(
            recipe.template,
            targetPlatform.value,
            recipe.tools,
        );
        if (current !== resolutionId) return;
        if (
            match.environment &&
            match.environment.executor !== recipe.executor
        ) {
            throw new Error("工具链与执行器或镜像摘要不一致。");
        }
        if (recipe.web) {
            const web = await resolveToolchain(
                recipe.web.template,
                targetPlatform.value,
                recipe.web.tools ?? [],
            );
            if (current !== resolutionId) return;
            webStage(recipe.web, web, targetPlatform.value);
            webMatch.value = web;
        }
        matched.value = match;
        selectMatched();
    } catch (e) {
        if (current !== resolutionId) return;
        matchError.value =
            e instanceof Error ? e.message : "未找到符合要求的构建环境。";
        if (!managedTool(recipe.template) && !recipe.web) pinImage();
    } finally {
        if (current === resolutionId) resolving.value = false;
    }
}
async function changeArchitecture(event: Event) {
    const target = (event.target as HTMLSelectElement).value;
    const recipe = item.value;
    if (
        busy.value ||
        !recipe?.tools?.length ||
        profile.value ||
        releaseMode.value ||
        localEnvironment.value?.image ||
        target === architecture.value ||
        (target !== "x86_64" && target !== "armv8")
    )
        return;
    architecture.value = target;
    error.value = "";
    if (alternatives.value.some((entry) => entry.node)) return analyze();
    await selectEnvironment(recipe);
}
async function chooseTarget(event: Event) {
    const target = (event.target as HTMLSelectElement).value;
    if (
        busy.value ||
        !needsArchitecture.value ||
        (target !== "x86_64" && target !== "armv8")
    )
        return;
    architecture.value = target;
    await analyze();
}
function acceptFixedTarget() {
    if (
        !fixedTargetMismatch.value ||
        busy.value ||
        releaseMode.value ||
        profile.value
    )
        return;
    architecture.value = "x86_64";
    confirmed.value = false;
}
async function chooseTemplate(event: Event) {
    const index = (event.target as HTMLSelectElement).value;
    if (index === "") return;
    const recipe = alternatives.value[Number(index)];
    if (recipe) await analyze(false, recipe);
}
watch(open, (value) => {
    if (!value) {
        stopPolling();
        clearEnvironment();
        emit("close");
    }
});
onBeforeUnmount(() => {
    disposed = true;
    stopPolling();
    clearEnvironment();
});
function resetRecipe() {
    confirmed.value = false;
    analyzedSource.value = undefined;
    clearEnvironment();
    if (item.value?.node) dataDirectory.value = "data";
    item.value = undefined;
    alternatives.value = [];
    reason.value = "";
    error.value = "";
}
watch([executable, parameters, files], resetRecipe);
watch(preset, () => {
    if (preset.value === fallback.value) fallback.value = "";
});
watch(
    [preset, fallback, recoverCold, start, dataDirectory, localEnvironment],
    () => {
        confirmed.value = false;
    },
    { deep: true },
);

async function load(quick = false, discoveredCommit = "", retry = false) {
    if (busy.value || pending.value) return;
    lastAttempt.value = "";
    backgroundEnabled.value = false;
    resetRecipe();
    busy.value = true;
    blocked.value = false;
    expectedRevision.value = undefined;
    profiles.value = [];
    profileKey.value = "";
    architecture.value = props.architecture;
    commit.value = "";
    releaseMode.value = false;
    spks.value = [];
    try {
        const { id, source, releaseAssetSuffix } = props.project;
        const workflow = await readWorkflow(id);
        if (!workflow) throw new Error("无法读取项目流水线。");
        if (workflow.onboarding?.state === "PENDING") {
            manualApproval.value = !!workflow.monitorOnly;
            followReceipt(workflow.onboarding.id);
            return;
        }
        if (workflow.onboarding?.state === "FAILED") {
            lastAttempt.value =
                workflow.onboarding.message || "配置未启用，请复核配方。";
            quick = false;
        }
        if (workflow.revision && !workflow.monitorOnly) {
            blocked.value = true;
            backgroundEnabled.value = workflow.onboarding?.state === "ENABLED";
            return;
        }
        manualApproval.value = !!workflow.monitorOnly;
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
        const detection = workflow.discovery;
        if (detection && !discoveredCommit) {
            if (detection.state === "PENDING" && detection.id) {
                discovering.value = true;
                followReceipt(detection.id);
                return;
            }
            if (!retry && !quick && detection.state === "FAILED")
                throw new Error(
                    detection.message || "上次识别未完成，请重新检测版本。",
                );
            if (
                !retry &&
                !quick &&
                detection.state === "READY" &&
                detection.commitSha &&
                detection.mode === props.mode
            ) {
                discoveredCommit = detection.commitSha;
            } else {
                const task = await workflowDiscovery(id, props.mode);
                if (!task?.id || task.state !== "PENDING")
                    throw new Error("后台识别未受理，请稍后重试。");
                discovering.value = true;
                continueQuick = quick;
                followReceipt(task.id);
                return;
            }
        }
        const candidate = await latestBuildCandidate(id, !discoveredCommit);
        if (discoveredCommit && candidate?.commitSha !== discoveredCommit)
            throw new Error("识别后当前版本发生变化，请重新检测。");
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
        if (spks.value.length) {
            const target = await readTargetProfile();
            if (!target) throw new Error("无法读取群晖校验目标。");
            updateProfiles(target.profiles ?? []);
        }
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
        await analyze(
            quick && !expectedRevision.value,
            undefined,
            !!discoveredCommit,
        );
}

function switchSource() {
    if (busy.value || !canSwitchSource.value) return;
    if (releaseMode.value) return analyze();
    resetRecipe();
    releaseMode.value = true;
}

async function analyze(
    quick = false,
    chosen?: RecipeCandidate,
    stored = false,
) {
    if (
        busy.value ||
        !commit.value ||
        props.mode === "release" ||
        props.project.releaseAssetSuffix
    )
        return;
    releaseMode.value = false;
    busy.value = true;
    needsArchitecture.value = false;
    resetRecipe();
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
        const previousTarget = profileKey.value;
        updateProfiles(target.profiles ?? []);
        if (previousTarget && !profile.value) {
            architecture.value = "auto";
            throw new Error(
                "已选机型或 DSM 版本发生变化，请核对清单并重新选择校验目标。",
            );
        }
        if (targetMissing.value) return;
        if (profile.value) {
            const family = profile.value.buildArchitecture;
            if (!family)
                throw new Error(
                    "该芯片暂不支持自动选择编译环境，请使用流水线编排。",
                );
            if (
                architecture.value !== "auto" &&
                architecture.value !== family
            ) {
                profileKey.value = "";
                throw new Error(
                    "所选构建架构与同步机型不一致，请重新选择校验目标。",
                );
            }
            architecture.value = family;
        }
        if (architecture.value === "auto") {
            if (
                target.profiles?.length === 0 ||
                (target.architecture !== "x86_64" &&
                    target.architecture !== "armv8")
            ) {
                needsArchitecture.value = true;
                return;
            }
            architecture.value = target.architecture;
        }
        const result = await analyzeCandidate(props.project.id, commit.value, {
            ...input,
            sourcePlans: true,
            stored,
        });
        analyzedSource.value = result.layout;
        const nodes = result.nodes.filter(
            (entry) =>
                entry.node?.onboarding.architecture === architecture.value,
        );
        let selected = chooseRecipe(
            result.items,
            result.composeFiles,
            result.truncated,
        );
        // 只提示独立的原生候选。不能将 Compose 中的服务、卷或外部依赖视作已满足。
        const reviewCompose =
            !selected.item &&
            !result.truncated &&
            result.composeFiles.length > 0 &&
            props.project.deploymentPolicy !== "CONTAINER_ALLOWED";
        if (reviewCompose) {
            const native = chooseRecipe(
                result.items.filter((entry) => !entry.compose),
                [],
                false,
            );
            if (native.item && native.item.workDirectory === ".") {
                selected = {
                    item: native.item,
                    reason: "存在 Compose 清单。此原生配方不包含清单中的服务、端口和挂载，请核对运行依赖后再启用。",
                };
            }
        }
        const entry = result.items.find((i) => i.runtime && !i.launch);
        if (
            entry &&
            !nodes.length &&
            !result.composeFiles.length &&
            !selected.item?.launch &&
            !selected.item?.compose
        )
            throw new Error(entry.hint);
        if (
            !selected.item &&
            !result.truncated &&
            !result.composeFiles.length
        ) {
            alternatives.value = result.items.filter(
                (entry) =>
                    !entry.incomplete &&
                    !entry.optional &&
                    !!entry.tools?.length,
            );
        }
        if (nodes.length) {
            quick = false;
            const builtins = selected.item
                ? [selected.item]
                : alternatives.value;
            alternatives.value = [...builtins, ...nodes];
            if (!chosen && alternatives.value.length > 1) {
                reason.value = "有多种构建方案，请选择一个并核对内容。";
                return;
            }
        }
        const recipe = chosen
            ? alternatives.value.find((entry) =>
                  chosen.node
                      ? entry.node?.id === chosen.node.id
                      : !entry.node &&
                        entry.workDirectory === chosen.workDirectory &&
                        entry.template === chosen.template,
              )
            : (selected.item ?? nodes[0]);
        if (chosen && !recipe)
            throw new Error("所选方案已变化或不再匹配，请重新分析并选择。");
        if (!recipe)
            throw new Error(
                [
                    selected.reason,
                    ...(result.nodes.length && !nodes.length
                        ? [
                              "节点库中匹配的脚本不支持目标架构 " +
                                  architecture.value +
                                  "。",
                          ]
                        : []),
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
            !recipe.node &&
            !reviewCompose &&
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
        reason.value = chosen ? "手动选择构建目录和模板。" : selected.reason;
        if (recipe.node) {
            dataDirectory.value = recipe.node.onboarding.dataDirectory;
            reason.value = result.composeFiles.length
                ? "此节点只构建原生服务，请另外核对 Compose 清单中的服务、端口和挂载。"
                : "仓库文件和架构与节点库规则相符。";
        }
        start.value = recipe.launch ?? "";
        const base = suggestInfo(
            "",
            props.project.repository,
            tagged
                ? revisionVersion.value ||
                      version.value.match(/[0-9]+(?:[._-][0-9]+)+$/)?.[0] ||
                      ""
                : "1.0-1",
            profile.value?.firmware ?? target.firmware,
            recipe.port ?? "",
            !!recipe.compose,
        );
        if (!/^version=/m.test(base))
            throw new Error(
                "上游版本不是可用的数字版本，请在编排中设置版本规则。",
            );
        suggestedInfo.value = recipe.node
            ? writeInfoField(base, "arch", recipe.node.onboarding.architecture)
            : withRuntimeDependency(base, recipe.dependency);
        if (
            policy.protectedIds.some((name) =>
                info.value.includes('package="' + name + '"'),
            )
        )
            throw new Error(
                "此套件已启用发布保护，请在编排中配置对应的审批策略。",
            );
        await selectEnvironment(recipe);
        if (reviewCompose) quick = false;
    } catch (e) {
        if (item.value?.node) dataDirectory.value = "data";
        item.value = undefined;
        error.value = e instanceof Error ? e.message : "分析失败。";
    } finally {
        busy.value = false;
    }
    if (
        quick &&
        !needsConfirmation.value &&
        !fixedTargetMismatch.value &&
        item.value &&
        preset.value &&
        !localEnvironment.value &&
        (item.value.compose || start.value.trim())
    )
        await initialize();
}
function draft(name: string, override?: string): PipelineDraft {
    const selected = item.value!;
    const automatic =
        !localEnvironment.value && matched.value && !matched.value.environment
            ? matched.value
            : undefined;
    const env: Environment | undefined =
        localEnvironment.value ??
        (automatic
            ? {
                  name,
                  executor: selected.executor,
                  image: automatic.image,
                  dependency: null,
              }
            : options.value.find((option) => option.name === name));
    if (!env || !fixedImage.test(env.image))
        throw new Error("请填写固定镜像摘要或包含摘要的镜像地址。");
    const platform = targetPlatform.value;
    if (
        resolving.value ||
        fixedTargetMismatch.value ||
        (env.platform && env.platform !== platform) ||
        (!localEnvironment.value &&
            matched.value &&
            (matched.value.platform !== platform ||
                matched.value.template !== selected.template)) ||
        (automatic && !automatic.lock?.startsWith(platform + ";"))
    )
        throw new Error("当前构建环境与套件架构不一致，请重新匹配。");
    if (
        managedTool(selected.template) &&
        (!matched.value?.environment ||
            matched.value.environment.name !== name ||
            localEnvironment.value ||
            !matched.value.lock ||
            !selected.command.trim() ||
            !selected.artifactPath.trim())
    )
        throw new Error("请匹配登记的工具预设，核对构建命令与输出目录。");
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
        ...(automatic
            ? {
                  autoToolchain: selected.template,
                  toolchainLock: automatic.lock,
              }
            : {}),
        ...(!localEnvironment.value && matched.value?.environment
            ? automaticPresetLock(
                  selected.template,
                  matched.value.lock,
                  env.dependency,
              )
            : undefined),
        ...(env.dependency ? { dependencyArchiveSha256: env.dependency } : {}),
        workDirectory: selected.workDirectory,
        artifactPath: selected.artifactPath,
        inputSteps: [],
    };
    for (const [key] of stageLimits) main[key] = env[key] ?? null;
    const stages = [main];
    if (selected.web) {
        const frontend = webStage(selected.web, webMatch.value, platform);
        main.inputSteps = ["web"];
        stages.unshift(frontend);
    }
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
            dataDirectory.value,
            selected.node?.onboarding.readyCommand ?? "",
            180,
            !selected.node && selected.artifactPath === "sspks-native"
                ? "sspks-native"
                : ".",
        );
    return {
        packageStep: stages[stages.length - 1].stepKey,
        stages,
        packageInfo: info.value,
        serviceScript:
            selected.nodeEntry && start.value === selected.launch
                ? serviceScript.replace(
                      "#!/bin/sh\n",
                      "#!/bin/sh\n# sspks-node=" + selected.nodeEntry + "\n",
                  )
                : serviceScript,
        ...(!selected.compose && {
            upgradePolicy: nativeUpgradePolicy(dataDirectory.value),
            cleanupAfterUpgrade: false,
        }),
    };
}
function applyRecipe(reuse: RecipeReuse, automatic = false) {
    return initialize(undefined, reuse, automatic);
}

async function initialize(
    release?: ReleaseSetup,
    reuse?: RecipeReuse,
    automatic = false,
) {
    if (
        disposed ||
        pending.value ||
        !open.value ||
        busy.value ||
        resolving.value ||
        blocked.value ||
        !commit.value ||
        targetMissing.value ||
        releaseMode.value !== !!release
    )
        return;
    if (
        !release &&
        !reuse &&
        (!item.value ||
            fixedTargetMismatch.value ||
            (needsConfirmation.value && !confirmed.value))
    )
        return;
    busy.value = true;
    error.value = "";
    try {
        const base = {
            target: profile.value
                ? {
                      model: profile.value.model,
                      arch: profile.value.arch,
                      firmware: profile.value.firmware,
                  }
                : undefined,
            commitSha: commit.value,
            startNow: true,
            approvalMode: manualApproval.value
                ? ("MANUAL" as const)
                : undefined,
            expectedRevision: expectedRevision.value,
            minute: expectedRevision.value ? undefined : props.minute,
        };
        const setup = reuse
            ? {
                  ...base,
                  reuse,
                  approvalMode: automatic
                      ? ("AUTO" as const)
                      : ("MANUAL" as const),
              }
            : release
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
        if (result?.onboarding?.state === "PENDING") {
            followReceipt(result.onboarding.id);
            return;
        }
        if (!result?.scheduled || !result.revision)
            throw new Error("没有收到调度启用结果，请刷新后核对。");
        emit("saved", reuse ? !automatic : manualApproval.value);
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
        :title="project.name + (quick ? ' · 自动接入' : ' · 接入设置')"
        :busy="busy"
    >
        <div v-if="pending" class="automation" role="status">
            <p v-if="discovering">
                服务器正在后台检测版本并识别仓库声明。可以关闭页面，稍后在「接入设置」查看结果。关页后只保存识别结果，待确认的配方不会自动启用。
            </p>
            <p v-else>
                服务器已接收本次配置，正在后台检查并启用流水线。现在可以关闭页面，稍后在项目的「接入设置」查看结果。
            </p>
            <button type="button" class="secondary" @click="open = false">
                关闭，后台继续
            </button>
        </div>
        <div v-else class="automation">
            <p v-if="lastAttempt" class="error" role="alert">
                上次后台接入未完成。{{ lastAttempt }}
            </p>
            <p v-if="busy" role="status">正在处理，请稍候…</p>
            <p v-if="backgroundEnabled" role="status">
                上次后台接入已完成。构建、验收和发布结果请查看运行记录。
            </p>
            <p v-if="blocked" role="status">
                项目已有流水线，自动接入不会覆盖现有配置。请在编排中调整触发时间和发布步骤。
            </p>
            <RecipeGrants
                v-if="blocked || (commit && !releaseMode && mode !== 'release')"
                :key="[project.id, commit, profileKey].join('/')"
                :project="project"
                :commit="commit"
                :version="tagged ? revisionVersion || version : '1.0-1'"
                :allow-receive="
                    !blocked &&
                    !!commit &&
                    !targetMissing &&
                    !releaseMode &&
                    !project.releaseAssetSuffix
                "
                :disabled="busy || resolving"
                @apply="applyRecipe"
            />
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
                    }}），并将首次运行立即加入队列。
                </p>
                <p v-else>{{ schedule }}检查上游，发现新版本时运行流水线。</p>
                <label>
                    发布审批
                    <select
                        v-model="manualApproval"
                        :disabled="busy"
                        @change="confirmed = false"
                    >
                        <option :value="true">人工审批</option>
                        <option :value="false">自动审批</option>
                    </select>
                    <small v-if="manualApproval"
                        >首次和后续版本通过校验后，都要由审批人确认才能发布到套件源。</small
                    >
                    <small v-else
                        >每次校验和自动审批通过后，立即发布到套件源。</small
                    >
                </label>
                <label v-if="profiles.length">
                    校验目标
                    <select
                        :value="profileKey"
                        :disabled="busy || resolving"
                        @change="selectProfile"
                    >
                        <option value="" disabled>
                            选择已同步的机型和 DSM 版本
                        </option>
                        <option
                            v-for="p in profiles"
                            :key="keyOf(p)"
                            :value="keyOf(p)"
                        >
                            {{ p.model }} · {{ p.arch }} · DSM {{ p.firmware }}
                        </option>
                    </select>
                    <small v-if="!profile"
                        >请明确选择目标，平台不会自动使用第一台设备。</small
                    >
                    <small v-else
                        >流水线保存当前机型、芯片和 DSM
                        版本。实机验收需在编排中另行配置。</small
                    >
                </label>
                <p v-else-if="!busy">
                    没有已同步的有效机型。请先在群晖服务器同步清单，或在流水线编排中手动指定目标。源码构建也可选择通用架构校验。
                </p>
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
                :key="profileKey + String(manualApproval)"
                :manual-approval="manualApproval"
                :assets="spks"
                :tag="version"
                :saved-pattern="project.releaseAssetSuffix"
                :busy="busy || targetMissing"
                @enable="initialize"
            />
            <form
                v-else-if="commit"
                class="setup"
                @submit.prevent="initialize()"
            >
                <fieldset :disabled="busy">
                    <label v-if="needsArchitecture">
                        已同步的群晖没有唯一可用的目标架构，请选择源码目标架构
                        <select @change="chooseTarget" required>
                            <option value="">选择目标架构</option>
                            <option value="x86_64">x86_64 · Intel / AMD</option>
                            <option value="armv8">armv8 · ARM64</option>
                        </select>
                    </label>
                    <RecipeInputFields
                        v-model:executable="executable"
                        v-model:parameters="parameters"
                        v-model:files="files"
                    />
                    <button type="button" class="secondary" @click="analyze()">
                        重新分析
                    </button>
                    <OnboardingReview
                        v-if="review"
                        :review="review"
                        @acceptance="emit('acceptance')"
                    />
                    <label
                        v-if="
                            alternatives.length &&
                            (!item || alternatives.length > 1)
                        "
                        >构建目录与模板
                        <select @change="chooseTemplate">
                            <option :selected="!item" disabled value="">
                                请选择构建入口
                            </option>
                            <option
                                v-for="(entry, index) in alternatives"
                                :key="
                                    entry.node?.id ??
                                    entry.workDirectory + entry.template
                                "
                                :selected="entry === item"
                                :value="index"
                            >
                                {{ entry.workDirectory }} · {{ entry.template }}
                                <template v-if="entry.node">
                                    ·
                                    {{
                                        entry.node.onboarding.matchFiles.join(
                                            "、",
                                        )
                                    }}</template
                                >
                                {{
                                    entry.tools
                                        ?.map(
                                            (tool) =>
                                                tool.tool +
                                                " " +
                                                tool.constraint,
                                        )
                                        .join("、")
                                }}
                            </option>
                        </select>
                    </label>
                    <p
                        v-if="!item && alternatives.length && !error"
                        role="status"
                    >
                        {{ reason }}
                    </p>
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
                        <div
                            v-if="fixedTargetMismatch"
                            class="error"
                            role="alert"
                        >
                            <p>
                                此配方固定使用 x86_64，无法按所选 armv8
                                构建。请更换配方或选择兼容的目标。
                            </p>
                            <button
                                type="button"
                                class="secondary"
                                v-if="!profile"
                                @click="acceptFixedTarget"
                            >
                                改用 x86_64
                            </button>
                        </div>
                        <p v-if="adapt">
                            新提交会重新分析入口、端口和挂载目标。权限或数据来源变化时停止自动适配。
                        </p>
                        <section v-if="item.web" class="tool-requirements">
                            <strong>先构建前端，再嵌入 Go 服务</strong>
                            <p>
                                在 {{ item.web.workDirectory }} 用
                                {{ item.web.template }} 构建
                                dist，再将只读产物复制到
                                {{ item.workDirectory }} 下的
                                {{ item.webOutput }}。目标已存在时停止。
                            </p>
                            <p v-if="webMatch">
                                {{ webMatch.platform }} ·
                                {{
                                    Object.entries(webMatch.versions)
                                        .map(
                                            ([key, value]) => key + " " + value,
                                        )
                                        .join("、")
                                }}
                            </p>
                            <code v-if="webMatch">{{ webMatch.image }}</code>
                        </section>
                        <p v-if="item.convert">
                            指定的只读文件和持久目录初始内容会随包分发。未指定的相对目录须为空，将转成命名卷。
                        </p>
                        <section
                            class="tool-requirements"
                            v-if="item.tools?.length"
                        >
                            <strong>构建工具 · {{ item.workDirectory }}</strong>
                            <label
                                >目标架构
                                <select
                                    :disabled="
                                        !!localEnvironment?.image || !!profile
                                    "
                                    @change="changeArchitecture"
                                >
                                    <option
                                        value="x86_64"
                                        :selected="architecture === 'x86_64'"
                                    >
                                        x86_64 · Intel / AMD
                                    </option>
                                    <option
                                        value="armv8"
                                        :selected="architecture === 'armv8'"
                                    >
                                        armv8 · ARM64
                                    </option>
                                </select>
                            </label>
                            <small v-if="localEnvironment?.image" class="muted"
                                >已固定镜像。请先恢复匹配结果或清空镜像地址，再切换架构。</small
                            >
                            <p v-if="resolving" role="status">
                                正在匹配 {{ architecture }} 构建环境…
                            </p>
                            <ul>
                                <li
                                    v-for="tool in item.tools"
                                    :key="
                                        tool.tool +
                                        tool.constraint +
                                        tool.evidence
                                    "
                                >
                                    <code
                                        >{{ tool.tool }}
                                        {{
                                            tool.constraint === "*"
                                                ? "未限制版本"
                                                : tool.constraint === "?"
                                                  ? "请核对声明"
                                                  : tool.constraint
                                        }}</code
                                    >
                                    <span class="muted">{{
                                        tool.evidence
                                    }}</span>
                                </li>
                            </ul>
                            <p v-if="matchError" role="alert" class="error">
                                {{ matchError }}
                            </p>
                            <template v-if="matched && !localEnvironment">
                                <strong
                                    >{{
                                        matched.environment
                                            ? "匹配预设 " +
                                              matched.environment.name
                                            : "自动匹配"
                                    }}
                                    · {{ matched.platform }}</strong
                                >
                                <p>
                                    {{
                                        Object.entries(matched.versions)
                                            .map(
                                                ([name, version]) =>
                                                    name + " " + version,
                                            )
                                            .join("、")
                                    }}
                                </p>
                                <p
                                    v-if="matched.environment && matched.lock"
                                    class="muted"
                                >
                                    新提交将复核工具版本。如有变化，仅可改用符合要求的唯一同架构预设。手动固定镜像可停止自动匹配。
                                </p>
                                <p>{{ matched.source }} {{ matched.tag }}</p>
                                <code>{{ matched.image }}</code>
                                <button
                                    class="secondary"
                                    type="button"
                                    @click="pinImage"
                                >
                                    手动固定镜像
                                </button>
                            </template>
                            <button
                                v-else-if="matched"
                                class="secondary"
                                type="button"
                                @click="selectMatched"
                            >
                                恢复匹配结果
                            </button>
                        </section>
                        <section v-if="item.node" class="tool-requirements">
                            <strong
                                >核对节点库脚本 ·
                                {{ item.node.onboarding.architecture }}</strong
                            >
                            <p>
                                工作目录 <code>{{ item.workDirectory }}</code> ·
                                匹配文件
                                {{ item.node.onboarding.matchFiles.join("、") }}
                            </p>
                            <p>
                                构建镜像
                                <code>{{ item.node.script.image }}</code>
                            </p>
                            <p
                                v-if="
                                    item.node.onboarding.dependencyArchiveSha256
                                "
                            >
                                依赖归档
                                <code>{{
                                    item.node.onboarding.dependencyArchiveSha256
                                }}</code>
                            </p>
                            <pre>{{ item.command }}</pre>
                            <p>
                                构建产物
                                <code>{{ item.artifactPath }}</code><span
                                    v-if="item.port"
                                >
                                    · 服务端口 {{ item.port }}</span
                                >
                            </p>
                            <template v-if="item.node.onboarding.readyCommand">
                                <strong>就绪检查</strong>
                                <pre>{{
                                    item.node.onboarding.readyCommand
                                }}</pre>
                            </template>
                            <p v-else>
                                节点未配置就绪命令，请另外核对应用功能。
                            </p>
                        </section>
                        <template v-else-if="localEnvironment">
                            <p>
                                手动固定镜像后，后续提交将沿用此摘要。请自行核对工具版本和目标架构。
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
                        <label v-else-if="!matched && !resolving"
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
                        <label
                            v-if="!item.node && !matched && options.length > 1"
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
                                !item.node &&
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
                        <template v-if="!item.compose">
                            <label
                                >持久化子目录
                                <input
                                    v-model.trim="dataDirectory"
                                    placeholder="data"
                                    maxlength="240"
                                />
                            </label>
                            <p>
                                升级前确认服务已停止，备份套件数据目录下的
                                <code>{{
                                    dataDirectory || "data"
                                }}</code>，再验证启动。快照保留供恢复。请确认应用使用
                                SPK_DATA_DIR，其他目录和外部数据库需要单独配置。
                            </p>
                        </template>
                        <p v-else>
                            容器卷和外部数据库不在套件目录快照内，请单独配置备份。
                        </p>
                        <details>
                            <summary>查看构建命令与套件属性</summary>
                            <pre>{{ item.command || item.executor }}</pre>
                            <pre>{{ info }}</pre>
                        </details>
                        <p>
                            首次运行立即入队。流水线依次执行构建、组包和自动验收，通过{{
                                manualApproval ? "人工" : "自动"
                            }}审批后发布。发布保护仍生效。
                        </p>
                        <template v-if="managedTool(item.template)">
                            <p>
                                扩展工具只探测版本。请根据上游构建说明核对命令、离线依赖和产物路径。
                            </p>
                            <label
                                >构建命令<textarea
                                    required
                                    v-model="item.command"
                                    @input="confirmed = false"
                                ></textarea>
                            </label>
                            <label
                                >构建产物路径<input
                                    required
                                    v-model.trim="item.artifactPath"
                                    @input="confirmed = false"
                            /></label>
                        </template>
                        <label v-if="needsConfirmation">
                            <input
                                v-model="confirmed"
                                type="checkbox"
                                required
                            />
                            <span v-if="item.node"
                                >我已核对构建镜像、脚本、启动与就绪命令和再分发权限，确认{{
                                    expectedRevision
                                        ? "将当前版本检查升级为"
                                        : "启用"
                                }}{{ flowName }}。</span
                            >
                            <span v-else-if="review?.issues.length"
                                >我已核对待确认项、配方、运行依赖和再分发权限，确认启用{{
                                    flowName
                                }}。</span
                            >
                            <span v-else
                                >我已核对配方和再分发权限，确认将当前版本检查升级为{{
                                    flowName
                                }}。</span
                            >
                        </label>
                        <button
                            type="submit"
                            :disabled="
                                !preset ||
                                targetMissing ||
                                resolving ||
                                fixedTargetMismatch ||
                                (needsConfirmation && !confirmed) ||
                                (!!managedTool(item.template) &&
                                    (!matched?.environment ||
                                        !!localEnvironment)) ||
                                (!!localEnvironment &&
                                    !fixedImage.test(localEnvironment.image))
                            "
                        >
                            {{
                                manualApproval
                                    ? "启用人工审批并立即构建"
                                    : "启用自动发布并立即构建"
                            }}
                        </button>
                    </template>
                </fieldset>
            </form>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <div v-if="!busy" class="config-row-actions">
                <button
                    v-if="error || (!blocked && commit)"
                    type="button"
                    class="secondary"
                    @click="load(false, '', true)"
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
.tool-requirements {
    display: grid;
    gap: 8px;
    border: 1px solid #d5e4e5;
    padding: 12px 14px;
    border-radius: 8px;
    overflow-wrap: anywhere;
}
.tool-requirements ul {
    list-style: none;
    padding: 0;
    margin: 0;
}
.tool-requirements li {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 12px;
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
