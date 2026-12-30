<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { listBuildImages, type BuildImage } from "../api/buildImages";
import { authorizationDenied, revisionConflict } from "../api/request";
import {
    readEnvironmentPolicy,
    saveEnvironmentPolicy,
    type EnvironmentPolicy,
} from "../api/toolchainResolution";
import { confirmAdmin } from "../utils/adminConfirmation";

const props = defineProps<{ projectId: string; projectName: string }>();
const saved = ref<EnvironmentPolicy>();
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
    };
    const configured =
        catalog.allowUpgrade ||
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
        (before.enabled !== after.enabled ||
            before.baseImage !== after.baseImage ||
            before.candidates.join("\n") !== after.candidates.join("\n") ||
            before.generate !== after.generate ||
            !!before.catalog?.allowUpgrade !== allowUpgrade.value ||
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
    conflict.value = false;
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
    if (loading.value || saving.value) return;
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
    if (
        (policy.enabled && !policy.candidates.length) ||
        policy.candidates.length > maxCandidates ||
        !policy.candidates.every((id) => imageId.test(id))
    )
        return "请逐行填写 1 至 32 个完整的镜像 ID。";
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
            ? "授权按顺序使用 " +
              policy.candidates.length +
              " 个候选镜像。" +
              (Object.keys(policy.catalog?.sources ?? {}).length
                  ? "缺少镜像时允许按所填来源和摘要下载。"
                  : "") +
              (policy.catalog?.allowUpgrade
                  ? "当项目提高版本要求时，允许用已批准的候选环境升级编译器或解释器。"
                  : "") +
              (policy.generate ? "允许组合工具环境和隔离试构建。" : "")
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
    <details :aria-busy="loading || saving">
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
                仅适用于已有工具锁的 Shell 脚本和 BuildKit 客户端。Worker
                先检查当前镜像，再按顺序验证已批准的候选镜像。 Dockerfile
                保持不变，已排队任务和历史重放沿用原配置。
            </p>
            <fieldset v-if="saved" :disabled="loading || saving">
                <label class="check"
                    ><input
                        v-model="enabled"
                        type="checkbox"
                    />允许此项目自动适配执行环境</label
                >
                <label
                    >当前固定的执行镜像 ID
                    <textarea
                        v-model="baseImage"
                        rows="2"
                        spellcheck="false"
                        placeholder="sha256: 后接 64 位小写十六进制字符"
                    />
                </label>
                <label
                    >已批准的候选镜像 ID（每行一个，最多 32 个）
                    <textarea
                        v-model="candidates"
                        rows="4"
                        spellcheck="false"
                        placeholder="按使用顺序填写完整 ID，也可从下方预热目录添加"
                    />
                </label>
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
                    <span
                        >已填 {{ candidateIds.length }} /
                        {{ maxCandidates }} 个</span
                    >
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
                <label class="check">
                    <input
                        v-model="allowUpgrade"
                        type="checkbox"
                        :disabled="!enabled"
                    />
                    仅当项目提高版本要求时，允许用已批准的候选镜像升级编译器或解释器。平台工具仍须符合原版本锁。
                </label>
                <label class="check"
                    ><input
                        v-model="generate"
                        type="checkbox"
                        :disabled="!enabled"
                    />没有兼容镜像时，允许从已授权的镜像组合专属工具环境并隔离试构建</label
                >
            </fieldset>
            <p v-if="error" role="alert">{{ error }}</p>
            <p v-else-if="message && !changed" role="status">{{ message }}</p>
            <div class="actions">
                <button
                    v-if="saved"
                    type="submit"
                    :disabled="!changed || loading || saving || conflict"
                >
                    {{ saving ? "确认中…" : "保存授权" }}
                </button>
                <button
                    class="secondary"
                    type="button"
                    @click="load"
                    :disabled="loading || saving"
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
    .prepared li,
    .requirement {
        grid-template-columns: minmax(0, 1fr);
    }
    .prepared button,
    .requirement button {
        justify-self: start;
    }
}
textarea {
    font-family: monospace;
    min-width: 0;
    width: 100%;
    resize: vertical;
    overflow-wrap: anywhere;
}
</style>
