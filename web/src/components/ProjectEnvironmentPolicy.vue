<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { listBuildImages, type BuildImage } from "../api/buildImages";
import { authorizationDenied, revisionConflict } from "../api/request";
import {
    readEnvironmentPolicy,
    readToolchains,
    saveEnvironmentPolicy,
    type EnvironmentPolicy,
    type ToolchainPin,
} from "../api/toolchainResolution";
import { confirmAdmin } from "../utils/adminConfirmation";
import LineListField from "./LineListField.vue";
import { versionLockLabel } from "../utils/toolVersions";
import ProjectEnvironmentDirectory from "./ProjectEnvironmentDirectory.vue";

const props = defineProps<{ projectId: string; projectName: string }>();
const saved = ref<EnvironmentPolicy>();
const expanded = ref(false);
function toggle(event: Event) {
    expanded.value = (event.currentTarget as HTMLDetailsElement).open;
}
const loading = ref(false);
const saving = ref(false);
const conflict = ref(false);
const error = ref("");
const message = ref("");
const enabled = ref(false);
const baseImage = ref("");
const candidates = ref("");
const generate = ref(false);
const sources = ref<Record<string, string>>({});
const requirements = ref<{ key: string; version: string }[]>([]);
const allowUpgrade = ref(false);
const autoResolve = ref(false);
const adaptDockerfile = ref(false);
const trialBuild = ref(false);
const readingPins = ref(false);
const pinError = ref("");
const pins = ref<ToolchainPin[]>();
const pinnedImages = computed(() => {
    const groups = new Map<string, ToolchainPin[]>();
    for (const pin of pins.value ?? []) {
        const entries = groups.get(pin.image) ?? [];
        entries.push(pin);
        groups.set(pin.image, entries);
    }
    return Array.from(groups, ([image, steps]) => ({ image, steps }));
});
type PreparedImage = BuildImage & { actualImageId: string };
const prepared = ref<PreparedImage[]>();
const listing = ref(false);
const listError = ref("");
const maxCandidates = 32;
const imageId = /^sha256:[0-9a-f]{64}$/;
const imageSource =
    /^(?:localhost|[a-z0-9-]+(?:[.][a-z0-9-]+)+)(?::[1-9][0-9]{0,4})?(?:\/[a-z0-9]+(?:[._-]+[a-z0-9]+)*)+@sha256:[0-9a-f]{64}$/;
const candidateIds = computed(() =>
    candidates.value
        .split("\n")
        .map((id) => id.trim())
        .filter(Boolean),
);
const sourceIds = computed(() =>
    Array.from(
        new Set(candidateIds.value.filter((id) => imageId.test(id))),
    ).slice(0, maxCandidates),
);

function configuredSources() {
    return Object.fromEntries(
        sourceIds.value
            .filter((id) => sources.value[id]?.trim())
            .map((id) => [id, sources.value[id].trim()]),
    );
}
const draft = computed<EnvironmentPolicy>(() => {
    const catalog = {
        sources: configuredSources(),
        requirements: Object.fromEntries(
            requirements.value.map((item) => [
                item.key.trim(),
                item.version.trim(),
            ]),
        ),
        allowUpgrade: allowUpgrade.value,
        ...(autoResolve.value && { autoResolve: true }),
        ...(adaptDockerfile.value && { adaptDockerfile: true }),
        ...(trialBuild.value && { trialBuild: true }),
    };
    const configured =
        catalog.allowUpgrade ||
        catalog.autoResolve ||
        catalog.adaptDockerfile ||
        catalog.trialBuild ||
        requirements.value.length ||
        Object.keys(catalog.sources).length;
    return {
        revision: saved.value?.revision ?? 0,
        enabled: enabled.value,
        baseImage: baseImage.value.trim(),
        candidates: candidateIds.value,
        generate: generate.value,
        ...(configured ? { catalog } : {}),
    };
});
function sameSwitches(left: EnvironmentPolicy, right: EnvironmentPolicy) {
    return (
        left.enabled === right.enabled &&
        left.generate === right.generate &&
        !!left.catalog?.allowUpgrade === !!right.catalog?.allowUpgrade &&
        !!left.catalog?.autoResolve === !!right.catalog?.autoResolve &&
        !!left.catalog?.adaptDockerfile === !!right.catalog?.adaptDockerfile &&
        !!left.catalog?.trialBuild === !!right.catalog?.trialBuild
    );
}
function sameEntries(
    left: Record<string, string> = {},
    right: Record<string, string> = {},
) {
    return (
        Object.keys(left).length === Object.keys(right).length &&
        Object.entries(left).every(([key, value]) => right[key] === value)
    );
}
const changed = computed(() => {
    const before = saved.value;
    const after = draft.value;
    return (
        !!before &&
        (!sameSwitches(before, after) ||
            before.baseImage !== after.baseImage ||
            before.candidates.join("\n") !== after.candidates.join("\n") ||
            !sameEntries(before.catalog?.sources, after.catalog?.sources) ||
            !sameEntries(
                before.catalog?.requirements,
                after.catalog?.requirements,
            ) ||
            requirements.value.length !==
                Object.keys(before.catalog?.requirements ?? {}).length)
    );
});
function apply(policy: EnvironmentPolicy) {
    saved.value = policy;
    enabled.value = policy.enabled;
    baseImage.value = policy.baseImage;
    candidates.value = policy.candidates.join("\n");
    generate.value = policy.generate;
    sources.value = { ...policy.catalog?.sources };
    requirements.value = Object.entries(policy.catalog?.requirements ?? {}).map(
        ([key, version]) => ({ key, version }),
    );
    allowUpgrade.value = !!policy.catalog?.allowUpgrade;
    autoResolve.value = !!policy.catalog?.autoResolve;
    adaptDockerfile.value = !!policy.catalog?.adaptDockerfile;
    trialBuild.value = !!policy.catalog?.trialBuild;
    conflict.value = false;
}
async function readPins() {
    if (loading.value || saving.value || readingPins.value) return;
    readingPins.value = true;
    pinError.value = "";
    pins.value = undefined;
    try {
        const overview = await readToolchains();
        if (!overview) throw new Error("未取得当前流水线的工具锁。");
        pins.value = overview.locks.filter(
            (pin) =>
                pin.projectId === props.projectId &&
                pin.status === "CURRENT" &&
                (pin.template === "script" || pin.template === "buildkit") &&
                pin.lock &&
                imageId.test(pin.image),
        );
    } catch (reason) {
        pinError.value =
            reason instanceof Error ? reason.message : "无法读取工具锁。";
    } finally {
        readingPins.value = false;
    }
}
function selectBase(image: string) {
    baseImage.value = image;
    error.value = "";
}
async function recommend() {
    if (!saved.value || loading.value || saving.value || readingPins.value)
        return;
    if (!baseImage.value.trim()) {
        await readPins();
        if (closed || pinError.value) return;
        if (pinnedImages.value.length === 1 && !baseImage.value.trim()) {
            selectBase(pinnedImages.value[0].image);
        }
    }
    enabled.value = true;
    autoResolve.value = true;
    allowUpgrade.value = true;
    generate.value = true;
    trialBuild.value = true;
    adaptDockerfile.value = true;
    error.value = "";
}
function addRequirement() {
    if (requirements.value.length < 32)
        requirements.value.push({ key: "", version: "*" });
}
function removeRequirement(index: number) {
    requirements.value.splice(index, 1);
}
async function loadPrepared() {
    if (listing.value || loading.value || saving.value) return;
    listing.value = true;
    listError.value = "";
    prepared.value = undefined;
    try {
        const settings = await listBuildImages();
        if (!settings) throw new Error("未取得预热镜像目录。");
        prepared.value = settings.images.filter(
            (item): item is PreparedImage =>
                item.state === "SUCCEEDED" &&
                !!item.actualImageId &&
                imageId.test(item.actualImageId) &&
                (item.image === item.actualImageId ||
                    (imageSource.test(item.image) &&
                        settings.registries.includes(
                            item.image.split("/")[0],
                        ))),
        );
    } catch (reason) {
        listError.value =
            reason instanceof Error ? reason.message : "无法读取预热镜像目录。";
    } finally {
        listing.value = false;
    }
}
function canAdd(image: PreparedImage) {
    return (
        candidateIds.value.length < maxCandidates &&
        image.actualImageId !== baseImage.value.trim() &&
        !candidateIds.value.includes(image.actualImageId)
    );
}
function addCandidate(image: PreparedImage) {
    if (!canAdd(image) || !prepared.value?.includes(image)) return;
    const id = image.actualImageId;
    candidates.value = [...candidateIds.value, id].join("\n");
    sources.value[id] = image.image === id ? "" : image.image;
    error.value = "";
}
let closed = false;
async function load() {
    if (loading.value || saving.value || readingPins.value) return;
    loading.value = true;
    try {
        if (
            changed.value &&
            !(await confirmAdmin({
                title: "重新读取环境授权？",
                message:
                    "将丢弃「" +
                    props.projectName +
                    "」尚未保存的修改，读取服务端最新修订。",
                confirmLabel: "重新读取",
            }))
        )
            return;
        if (closed) return;
        error.value = "";
        message.value = "";
        const result = await readEnvironmentPolicy(props.projectId);
        if (!result) throw new Error("未取得项目环境授权。");
        pins.value = undefined;
        pinError.value = "";
        apply(result);
    } catch (reason) {
        if (authorizationDenied(reason)) saved.value = undefined;
        error.value =
            reason instanceof Error ? reason.message : "无法读取项目环境授权。";
    } finally {
        loading.value = false;
    }
}
const knownTools = new Set(
    "bash buildx bun cargo cc clang clangxx cmake composer cxx dart deno docker dotnet gcc git go gradle gxx java jdk kotlin lua make maven node npm npx perl php pip pip3 pnpm poetry python python_cmd ruby rust scala swift swiftc uv yarn zig python3 nodejs golang rustc javac g++ clang++ c++ mvn kotlinc scalac".split(
        " ",
    ),
);
function validate(policy: EnvironmentPolicy) {
    if ((policy.enabled || policy.baseImage) && !imageId.test(policy.baseImage))
        return "当前镜像请填写 sha256: 和 64 位小写十六进制镜像 ID。";
    const catalog = policy.catalog;
    if (catalog?.autoResolve && !catalog.trialBuild)
        return "自动匹配可信目录需要启用真实项目试构建。";
    if (
        catalog?.adaptDockerfile &&
        (!catalog.autoResolve || !catalog.allowUpgrade || !catalog.trialBuild)
    )
        return "适配 Dockerfile 需要同时允许自动匹配可信目录、升级工具版本和真实项目试构建。";
    if (policy.enabled && !catalog?.autoResolve && !policy.candidates.length)
        return "请启用自动匹配可信目录，或在候选镜像中添加至少一个镜像。";
    if (
        policy.candidates.length > maxCandidates ||
        !policy.candidates.every((id) => imageId.test(id))
    )
        return "每项需填写完整的镜像 ID，最多 32 项。";
    if (
        new Set(policy.candidates).size !== policy.candidates.length ||
        policy.candidates.includes(policy.baseImage)
    )
        return "候选镜像不能重复，也不能与当前镜像相同。";
    for (const source of Object.values(policy.catalog?.sources ?? {})) {
        if (source.length > 512 || !imageSource.test(source))
            return "镜像来源需要包含仓库域名、路径和完整的 @sha256 摘要，不能使用标签或网址。";
    }
    const keys = new Set<string>();
    for (const item of requirements.value) {
        const key = item.key.trim();
        if (!/^(?:(?:lib|tool):)?[a-z][a-z0-9_.+-]{0,47}$/.test(key))
            return "请填写小写工具名、lib:库名或 tool:命令名，名称最多 48 个字符。";
        if (!key.includes(":") && !knownTools.has(key))
            return "未识别该工具。可用 tool:命令名 检查其他编译器或解释器。";
        if (keys.has(key)) return "同一项工具或系统库只能填写一次。";
        keys.add(key);
        if (!/^[0-9vV<>=.,|~^*xX +!-]{1,160}$/.test(item.version.trim()))
            return "请填写版本范围，任意版本可填 *。";
    }
    return "";
}

async function save() {
    if (
        !saved.value ||
        saving.value ||
        loading.value ||
        readingPins.value ||
        conflict.value ||
        !changed.value
    )
        return;
    const policy = draft.value;
    message.value = "";
    error.value = validate(policy);
    if (error.value) return;
    saving.value = true;
    try {
        const summary = policy.enabled
            ? "仅适用于执行镜像 " +
              policy.baseImage +
              "。" +
              (policy.candidates.length
                  ? "授权按顺序使用 " +
                    policy.candidates.length +
                    " 个候选镜像。"
                  : "") +
              (policy.catalog?.autoResolve
                  ? "允许从可信目录自动匹配并按摘要下载镜像。"
                  : "") +
              (Object.keys(policy.catalog?.sources ?? {}).length
                  ? "缺少镜像时允许按所填来源和摘要下载。"
                  : "") +
              (policy.catalog?.allowUpgrade
                  ? "当项目提高版本要求时，允许用已批准的候选环境升级编译器或解释器。"
                  : "") +
              (policy.generate ? "允许组合专属工具环境。" : "") +
              (policy.catalog?.adaptDockerfile
                  ? "允许适配构建副本中的 Dockerfile。"
                  : "") +
              (policy.catalog?.trialBuild
                  ? "切换环境前运行真实项目试构建。"
                  : "")
            : "关闭自动适配，后续任务按原工具锁执行。";
        const approved = await confirmAdmin({
            title: "保存项目环境授权？",
            message:
                "「" +
                props.projectName +
                "」" +
                summary +
                "只影响之后创建的新任务。",
            confirmLabel: "保存授权",
        });
        if (!approved || closed) return;
        const result = await saveEnvironmentPolicy(props.projectId, policy);
        if (!result) throw new Error("未取得保存结果，请重新读取确认。");
        if (!sameSwitches(result, policy)) {
            conflict.value = true;
            error.value =
                "服务端返回的授权开关与提交内容不一致。已保留草稿，请重新读取并核对平台版本。";
            return;
        }
        apply(result);
        message.value = "已保存环境授权。";
    } catch (reason) {
        if (authorizationDenied(reason)) saved.value = undefined;
        conflict.value = revisionConflict(reason);
        error.value = conflict.value
            ? "环境授权已被修改。已保留你的草稿，请先核对并重新读取最新修订。"
            : reason instanceof Error
              ? reason.message
              : "保存环境授权失败。";
    } finally {
        saving.value = false;
    }
}

onMounted(load);
onBeforeUnmount(() => {
    closed = true;
});
</script>
<template>
    <details :aria-busy="loading || saving || readingPins" @toggle="toggle">
        <summary>
            项目环境适配 · {{ projectName }}
            <span v-if="loading"> · 读取中…</span>
            <span v-else-if="saved">
                · {{ saved.enabled ? "已启用" : "未启用" }} · 修订
                {{ saved.revision }}</span
            >
            <span v-else-if="error"> · 读取失败</span>
            <span v-if="changed"> · 有未保存修改</span>
        </summary>
        <form @submit.prevent="save">
            <p>
                此设置绑定本项目中使用同一固定镜像的 Shell 和 BuildKit
                步骤。只影响保存后新建的任务，已排队任务和历史重放沿用原配置。
            </p>
            <details class="example">
                <summary>
                    配置示例 · Tag 1 用 Python 3.12，Tag 2 需要 3.13
                </summary>
                <p>
                    <strong>已有固定脚本</strong>　例如脚本直接调用
                    <code>python3 build.py</code
                    >。点「填入推荐配置」，核对当前镜像后保存授权。项目已有版本声明时，可留空附加要求。
                </p>
                <p>
                    <strong>新建或重新生成步骤</strong
                    >　可让平台按语言规则选择预设。
                </p>
                <ol>
                    <li>
                        在「镜像缓存」按版本标签或摘要准备两个镜像，或分别导入离线镜像。到「环境预设」添加两项，执行器选
                        <code>python</code>，架构选实际目标，例如
                        <code>linux/amd64</code>。分别填入完整镜像 ID
                        和实测版本，例如
                        <code>python=3.12.16</code
                        >、<code>python=3.13.2</code>。离线依赖留空。
                    </li>
                    <li>
                        在「语言与工具规则」沿用内置 python 模板，按
                        <code>pyproject.toml</code>
                        识别。避免把规则限定到单个版本或单个预设。
                    </li>
                    <li>
                        新项目用「自动接入」。已有流水线打开「构建与测试 →
                        从固定提交生成步骤」，点「自动选型并生成草稿」。核对配方、审批并应用到节点，再保存流水线。
                    </li>
                </ol>
                <p>
                    以 <code>requires-python</code> 为例，Tag 1 声明
                    <code>&gt;=3.12,&lt;3.13</code> 时保留 3.12.16。Tag 2 改为
                    <code>&gt;=3.13,&lt;3.14</code> 时需要匹配 3.13，只有 3.14
                    仍会停止构建。
                </p>
            </details>
            <fieldset v-if="saved" :disabled="loading || saving || readingPins">
                <div class="actions">
                    <button type="button" class="secondary" @click="recommend">
                        填入推荐配置
                    </button>
                    <span>勾选全部适配选项，核对后点「保存授权」才生效。</span>
                </div>
                <label class="check"
                    ><input
                        v-model="enabled"
                        type="checkbox"
                    />允许此项目自动适配执行环境</label
                >
                <div class="actions section-heading">
                    <strong>1. 选择流水线当前使用的镜像</strong>
                    <button type="button" class="secondary" @click="readPins">
                        {{ readingPins ? "正在读取…" : "读取当前流水线镜像" }}
                    </button>
                </div>
                <p v-if="pinError" role="alert">{{ pinError }}</p>
                <p v-else-if="pins && !pinnedImages.length" role="status">
                    最近 50 条记录中没有本项目正在使用的 Shell 或 BuildKit
                    工具锁。可核对流水线修订后手填固定镜像 ID。
                </p>
                <template v-else-if="pins">
                    <p>
                        以下镜像来自最近 50
                        条工具锁中的当前修订。一次只能授权一个原始镜像。
                    </p>
                    <ul class="prepared" aria-label="当前流水线镜像">
                        <li v-for="group in pinnedImages" :key="group.image">
                            <div>
                                <div
                                    v-for="pin in group.steps"
                                    :key="pin.revisionId + '/' + pin.position"
                                >
                                    <strong>{{ pin.name }}</strong>
                                    <template
                                        v-if="
                                            pin.workDirectory &&
                                            pin.workDirectory !== '.'
                                        "
                                    >
                                        · {{ pin.workDirectory }}
                                    </template>
                                    · {{ versionLockLabel(pin.lock) }}
                                </div>
                                <code>{{ group.image }}</code>
                            </div>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="baseImage.trim() === group.image"
                                @click="selectBase(group.image)"
                            >
                                {{
                                    baseImage.trim() === group.image
                                        ? "已选用"
                                        : "选用此镜像"
                                }}
                            </button>
                        </li>
                    </ul>
                </template>
                <label
                    >当前固定的执行镜像 ID
                    <textarea
                        v-model="baseImage"
                        class="fixed-image"
                        rows="2"
                        spellcheck="false"
                        placeholder="sha256: 后接 64 位小写十六进制字符"
                    />
                </label>
                <strong class="section-heading"
                    >2. 指定环境变化时允许执行的操作</strong
                >
                <div class="options">
                    <label class="check">
                        <input
                            v-model="autoResolve"
                            type="checkbox"
                            :disabled="!enabled"
                        />
                        <span
                            ><strong>自动匹配可信目录</strong>
                            按目标架构和项目要求查找工具，缺少时按摘要下载。首次使用需等待目录同步，并启用真实项目试构建。
                        </span>
                    </label>
                    <label class="check">
                        <input
                            v-model="allowUpgrade"
                            type="checkbox"
                            :disabled="!enabled"
                        />
                        <span
                            ><strong>允许升级编译器或解释器</strong>
                            仅当项目提高版本要求且原版本不再满足时生效。Bash、Git、Docker
                            和 Buildx 仍按原版本锁校验。
                        </span>
                    </label>
                    <label class="check">
                        <input
                            v-model="generate"
                            type="checkbox"
                            :disabled="!enabled"
                        />
                        <span
                            ><strong>组合专属工具环境</strong>
                            单一镜像无法满足要求时，从已授权镜像组合工具并隔离验证，保留公共镜像。
                        </span>
                    </label>
                    <label class="check">
                        <input
                            v-model="trialBuild"
                            type="checkbox"
                            :disabled="!enabled"
                        />
                        <span
                            ><strong>真实项目试构建</strong>
                            用项目源码和已审批步骤检验新环境，试构建通过后才使用。
                        </span>
                    </label>
                    <label class="check">
                        <input
                            v-model="adaptDockerfile"
                            type="checkbox"
                            :disabled="!enabled"
                        />
                        <span
                            ><strong>适配 Dockerfile 构建阶段</strong>
                            只调整构建副本中可识别的基础镜像。需同时允许可信目录匹配、版本升级和真实项目试构建。
                        </span>
                    </label>
                </div>
                <ProjectEnvironmentDirectory
                    v-if="enabled && autoResolve && expanded"
                    :key="projectId + '/' + saved.revision"
                    :project-id="projectId"
                />
                <p v-if="!enabled">
                    当前草稿未开启适配。原环境不满足要求时，构建将在预检阶段停止。
                </p>
                <p v-else-if="!allowUpgrade">
                    当前草稿允许换镜像，但保留锁定的工具版本。若源码要求从 3.12
                    升到 3.13，请勾选「允许升级编译器或解释器」。
                </p>
                <strong class="section-heading">3. 候选镜像与附加要求</strong>
                <p>
                    {{
                        autoResolve
                            ? "已选自动匹配，可不填候选。"
                            : "手动选择时，请添加至少一个兼容镜像。"
                    }}
                    可在「镜像缓存 →
                    导入离线镜像」选择目标架构，上传未压缩的单镜像 Docker tar
                    并填写完整 ID。该入口需部署端启用离线归档。
                </p>
                <LineListField
                    v-model="candidates"
                    class="candidates"
                    label="已批准的候选镜像 ID"
                    :max-rows="maxCandidates"
                    :disabled="loading || saving"
                    placeholder="按使用顺序填写完整 ID，也可从下方预热目录添加"
                />
                <div class="actions">
                    <button
                        type="button"
                        class="secondary"
                        :disabled="listing"
                        @click="loadPrepared"
                    >
                        {{
                            listing
                                ? "正在读取…"
                                : prepared
                                  ? "刷新预热目录"
                                  : "查看预热镜像"
                        }}
                    </button>
                </div>
                <p v-if="listError" role="alert">{{ listError }}</p>
                <p v-else-if="prepared && !prepared.length" role="status">
                    暂无预热成功的可信镜像，可手动填写候选 ID。
                </p>
                <ul
                    v-else-if="prepared"
                    class="prepared"
                    aria-label="预热成功的可信镜像"
                >
                    <li v-for="image in prepared" :key="image.id">
                        <div>
                            <strong>{{ image.targetPlatform }}</strong>
                            <code>{{ image.image }}</code>
                            <code v-if="image.actualImageId !== image.image"
                                >ID {{ image.actualImageId }}</code
                            >
                        </div>
                        <button
                            type="button"
                            class="secondary"
                            :disabled="!canAdd(image)"
                            @click="addCandidate(image)"
                        >
                            {{
                                candidateIds.includes(image.actualImageId)
                                    ? "已添加"
                                    : image.actualImageId === baseImage.trim()
                                      ? "当前镜像"
                                      : "加入候选"
                            }}
                        </button>
                    </li>
                </ul>
                <p v-if="sourceIds.length">
                    来源留空时只用本地镜像。填写已批准仓库的完整摘要地址并允许访问公共工具源后，Worker
                    可在本地缺失时拉取并核对镜像 ID。
                </p>
                <label
                    v-for="(id, index) in sourceIds"
                    :key="id"
                    class="source"
                >
                    候选 {{ index + 1 }} 的镜像来源（可选）
                    <code>{{ id }}</code>
                    <textarea
                        v-model="sources[id]"
                        rows="2"
                        spellcheck="false"
                        placeholder="registry.example.com/team/builder@sha256:完整摘要"
                    />
                </label>
                <div class="actions">
                    <strong>附加版本要求</strong>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="requirements.length >= 32"
                        @click="addRequirement"
                    >
                        添加要求
                    </button>
                </div>
                <p>
                    例如 node 需要 &gt;=28，系统库可写 lib:openssl（通过
                    pkg-config 检查），其他命令可写 tool:foobar（通过 --version
                    检查）。只要求已安装时填 *。
                </p>
                <div
                    v-for="(item, index) in requirements"
                    :key="index"
                    class="requirement"
                >
                    <label
                        >工具或系统库 {{ index + 1 }}
                        <input
                            v-model="item.key"
                            type="text"
                            spellcheck="false"
                            placeholder="node 或 lib:openssl"
                        />
                    </label>
                    <label
                        >版本范围 {{ index + 1 }}
                        <input
                            v-model="item.version"
                            type="text"
                            spellcheck="false"
                            placeholder="例如 >=28 或 *"
                        />
                    </label>
                    <button
                        type="button"
                        class="secondary"
                        :aria-label="'移除要求 ' + (index + 1)"
                        @click="removeRequirement(index)"
                    >
                        移除
                    </button>
                </div>
            </fieldset>
            <p v-if="error" role="alert">{{ error }}</p>
            <p v-else-if="message && !changed" role="status">{{ message }}</p>
            <div class="actions">
                <button
                    v-if="saved"
                    type="submit"
                    :disabled="
                        !changed || loading || saving || readingPins || conflict
                    "
                >
                    {{ saving ? "确认中…" : "保存授权" }}
                </button>
                <button
                    class="secondary"
                    type="button"
                    @click="load"
                    :disabled="loading || saving || readingPins"
                >
                    重新读取
                </button>
            </div>
        </form>
    </details>
</template>
<style scoped>
details {
    min-width: 0;
    background: #f3f8f8;
    border: 1px solid #d9e7e6;
    border-radius: 10px;
    padding: 14px 16px;
}
summary {
    cursor: pointer;
    font-weight: 600;
    color: #145d58;
    overflow-wrap: anywhere;
}
form,
fieldset,
label {
    display: grid;
    min-width: 0;
    gap: 12px;
}
form {
    margin-top: 14px;
}
fieldset {
    margin: 0;
    padding: 0;
    border: 0;
}
.example,
.options {
    background: #fff;
    border: 1px solid #d9e7e6;
    border-radius: 8px;
}
.example p,
.example ol {
    margin: 10px 0 0;
}
.example ol {
    padding-inline-start: 1.3rem;
    line-height: 1.65;
}
.example li + li {
    margin-top: 6px;
}
.example code {
    display: inline;
    color: #145d58;
}
.section-heading {
    border-top: 1px solid #d9e7e6;
    padding-top: 16px;
    margin-top: 4px;
}
.options {
    display: flex;
    flex-wrap: wrap;
    gap: 1px;
    background: #d9e7e6;
    overflow: hidden;
}
.options label {
    flex: 1 1 20rem;
    align-items: flex-start;
    background: white;
    padding: 12px;
    line-height: 1.55;
    font-size: 0.875rem;
    color: #526a75;
    cursor: pointer;
}
.options strong {
    display: block;
    margin-bottom: 4px;
    color: #194249;
}
.options label:has(:checked) {
    background: #edfaf7;
}
.options label:has(:disabled) {
    background: #f6f8f8;
    cursor: default;
}
p {
    margin: 0;
    color: #526a75;
    line-height: 1.6;
}
[role="alert"] {
    color: #a13c2e;
}
[role="status"] {
    color: #145d58;
}
label {
    gap: 6px;
}
.actions,
.check {
    display: flex;
    align-items: center;
    gap: 8px;
}
.actions {
    flex-wrap: wrap;
}
.check input {
    flex-shrink: 0;
    align-self: start;
}
.prepared {
    list-style: none;
    padding: 0;
    margin: 0;
    max-height: 22rem;
    overflow: auto;
    border: 1px solid #d9e7e6;
    border-radius: 8px;
    background: white;
}
.prepared li,
.requirement {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 12px;
    align-items: center;
}
.prepared li {
    padding: 12px;
}
.prepared li + li {
    border-top: 1px solid #d9e7e6;
}
code {
    display: block;
    overflow-wrap: anywhere;
    font-size: 0.85rem;
}
.requirement {
    grid-template-columns: repeat(2, minmax(0, 1fr)) auto;
    align-items: end;
}
.requirement input {
    min-width: 0;
    width: 100%;
}
@media (max-width: 650px) {
    textarea.fixed-image {
        min-height: 6rem;
    }
    .prepared li,
    .requirement {
        grid-template-columns: minmax(0, 1fr);
    }
    .prepared button,
    .requirement button {
        justify-self: start;
    }
}
textarea,
.candidates :deep(input) {
    font-family: monospace;
}
textarea {
    min-width: 0;
    width: 100%;
    resize: vertical;
    overflow-wrap: anywhere;
}
</style>
