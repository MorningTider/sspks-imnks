<script setup lang="ts">
import { onMounted, ref } from "vue";
import { listPipelines, type PipelineRevision } from "../api/buildTasks";
import {
    readBuildAutomation,
    saveBuildAutomation,
} from "../api/buildAutomation";

const props = defineProps<{ projectId: string }>();
const emit = defineEmits<{
    saved: [
        settings: NonNullable<Awaited<ReturnType<typeof readBuildAutomation>>>,
    ];
}>();
const revisions = ref<PipelineRevision[]>([]);
const mode = ref<"DISCOVER" | "DRAFT" | "PUBLISH">("DISCOVER");
const publishFirmware = ref("");
const redistributionConfirmed = ref(false);
const pipeline = ref("");
const versionBase = ref("");
const nextRevision = ref<number | "">(1);
const buildFirstCandidate = ref(true);
const keepLatestQueued = ref(false);
const busy = ref(false);
const loaded = ref(false);
const error = ref("");
const notice = ref("");

onMounted(async () => {
    busy.value = true;
    try {
        const [settings, options] = await Promise.all([
            readBuildAutomation(props.projectId),
            listPipelines(props.projectId),
        ]);
        revisions.value = (options ?? []).filter(
            (item) =>
                item.approvedBy &&
                item.template !== "package" &&
                item.packageInfo,
        );
        if (settings) {
            mode.value = settings.enabled
                ? settings.publishFirmware
                    ? "PUBLISH"
                    : "DRAFT"
                : "DISCOVER";
            publishFirmware.value = settings.publishFirmware ?? "";
            pipeline.value = settings.pipelineRevisionId ?? "";
            versionBase.value = settings.versionBase ?? "";
            nextRevision.value = settings.nextRevision;
            buildFirstCandidate.value = settings.buildFirstCandidate ?? true;
            keepLatestQueued.value = settings.keepLatestQueued ?? false;
            loaded.value = true;
        }
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取构建策略。";
    } finally {
        busy.value = false;
    }
});

async function save() {
    if (
        busy.value ||
        !loaded.value ||
        (mode.value !== "DISCOVER" && nextRevision.value === "")
    )
        return;
    busy.value = true;
    error.value = "";
    notice.value = "";
    try {
        const saved = await saveBuildAutomation(props.projectId, {
            enabled: mode.value !== "DISCOVER",
            publishFirmware:
                mode.value === "PUBLISH" ? publishFirmware.value : null,
            redistributionConfirmed:
                mode.value === "PUBLISH" && redistributionConfirmed.value,
            pipelineRevisionId: pipeline.value || null,
            versionBase: versionBase.value || null,
            nextRevision: nextRevision.value || 0,
            buildFirstCandidate: buildFirstCandidate.value,
            keepLatestQueued: keepLatestQueued.value,
        });
        if (saved) {
            nextRevision.value = saved.nextRevision;
            redistributionConfirmed.value = false;
            notice.value = "构建策略已保存。";
            emit("saved", saved);
        }
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法保存构建策略。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <details class="build-automation">
        <summary>上游处理策略</summary>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <form @submit.prevent="save">
            <label>
                发现新候选时
                <select v-model="mode" :disabled="busy || !loaded">
                    <option value="DISCOVER">仅记录事件</option>
                    <option value="DRAFT">构建并保存为待审草稿</option>
                    <option value="PUBLISH">通过 DS920+ 实机验证后发布</option>
                </select>
            </label>
            <template v-if="mode !== 'DISCOVER'">
                <label>
                    已审批流水线
                    <select v-model="pipeline" required :disabled="busy">
                        <option value="" disabled>选择流水线修订</option>
                        <option
                            v-for="revision in revisions"
                            :key="revision.id"
                            :value="revision.id"
                        >
                            {{ revision.template }} ·
                            {{ revision.id.slice(0, 8) }}
                        </option>
                    </select>
                </label>
                <label>
                    SPK 基础版本
                    <input
                        v-model.trim="versionBase"
                        placeholder="例如 1.5"
                        required
                        :disabled="busy"
                    />
                </label>
                <label>
                    下一个修订号
                    <input
                        v-model.number="nextRevision"
                        type="number"
                        min="1"
                        max="999999999"
                        required
                        :disabled="busy"
                    />
                </label>
                <label>
                    首次检测
                    <select v-model="buildFirstCandidate" :disabled="busy">
                        <option :value="true">构建当前候选</option>
                        <option :value="false">记录为基准，等待后续变更</option>
                    </select>
                </label>
                <label>
                    自动排队策略
                    <select v-model="keepLatestQueued" :disabled="busy">
                        <option :value="false">保留全部候选</option>
                        <option :value="true">只保留最新待构建候选</option>
                    </select>
                </label>
                <p>
                    仓库、版本来源、关联凭证或部署策略变更时，平台会暂停自动构建和发布，取消尚未开始的自动任务。已开始的任务完成后交人工审核。
                </p>
            </template>
            <template v-if="mode === 'PUBLISH'">
                <p>
                    自动发布要求同一次构建通过已配置的项目测试和 SPK
                    静态校验，并且该安装包在指定 DSM 构建号的最新实机验证通过。
                </p>
                <label>
                    必须通过验证的 DSM 构建号
                    <input
                        v-model.trim="publishFirmware"
                        placeholder="7.4-90080"
                        required
                        pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                        :disabled="busy"
                    />
                </label>
                <label class="redistribution-confirmation">
                    <input
                        v-model="redistributionConfirmed"
                        type="checkbox"
                        required
                        :disabled="busy"
                    />
                    我确认拥有该项目构建产物的再分发权限
                </label>
            </template>
            <button type="submit" class="secondary" :disabled="busy || !loaded">
                保存处理策略
            </button>
        </form>
        <p v-if="notice" role="status">{{ notice }}</p>
    </details>
</template>

<style scoped>
.build-automation {
    margin-block: 12px;
}
.build-automation summary {
    cursor: pointer;
    font-weight: 650;
}
.build-automation form,
.build-automation label {
    display: grid;
    gap: 8px;
    max-width: 28rem;
}
.build-automation .redistribution-confirmation {
    display: flex;
    align-items: center;
}
.build-automation button {
    justify-self: start;
}
</style>
