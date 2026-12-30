<script setup>
import { computed, onMounted, ref } from "vue";
import { readSourcePolicy } from "../api/spkSources";
import { uploadSpk } from "../api/adminPackages";
import { stateLabel } from "../api/artifactState";
import SpkUploadFailureHistory from "../components/SpkUploadFailureHistory.vue";
import AdminPackagesPage from "./AdminPackagesPage.vue";

const emit = defineEmits(["open-build", "open-packages"]);
const refreshKey = ref(0);
const failureRefreshKey = ref(0);

const selected = ref([]);
const uploadResults = ref([]);
const fileInput = ref(null);
const busy = ref(false);

const policy = ref(null);
const draftOnly = computed(
    () =>
        policy.value?.requireWorkflowBuild === true &&
        policy.value.allowManualDraftUpload === true,
);
const uploadEnabled = computed(
    () =>
        draftOnly.value ||
        (policy.value?.requireWorkflowBuild === false &&
            policy.value.allowManualUpload === true),
);
const policyError = ref("");

async function loadPolicy() {
    policyError.value = "";
    try {
        policy.value = await readSourcePolicy();
        if (!policy.value) throw new Error("未读取到来源策略");
    } catch (failure) {
        policy.value = null;
        policyError.value =
            failure instanceof Error ? failure.message : "读取来源策略失败";
    }
}
onMounted(loadPolicy);

async function run(work) {
    if (busy.value) return;
    busy.value = true;
    try {
        await work();
    } finally {
        busy.value = false;
    }
}

function choose(event) {
    selected.value = Array.from(event.target.files);
    uploadResults.value = [];
}

function upload() {
    return run(async () => {
        const batch = selected.value;
        if (!uploadEnabled.value || !batch.length) return;

        uploadResults.value = [];
        const retry = [];
        for (const file of batch) {
            try {
                const artifact = await uploadSpk(file);
                if (!artifact) throw new Error("平台未返回安装包记录");
                uploadResults.value.push({
                    name: file.name,
                    outcome:
                        draftOnly.value && artifact.state === "DRAFT"
                            ? "受限草稿"
                            : stateLabel(artifact.state),
                    success: true,
                });
            } catch (failure) {
                retry.push(file);
                uploadResults.value.push({
                    name: file.name,
                    outcome:
                        failure instanceof Error ? failure.message : "上传失败",
                    success: false,
                });
            }
        }
        if (uploadResults.value.some((result) => result.success))
            refreshKey.value++;
        if (retry.length) failureRefreshKey.value++;
        selected.value = retry;
        if (fileInput.value) fileInput.value.value = "";
    });
}
</script>

<template>
    <section class="card uploader">
        <div>
            <h2>上传安装包</h2>
            <p v-if="policyError" role="alert" class="error">
                {{ policyError }}
                <button class="secondary" type="button" @click="loadPolicy">
                    重试
                </button>
            </p>
            <p v-else-if="!policy" role="status">正在读取来源策略…</p>
            <p v-else-if="!uploadEnabled">
                手动上传已关闭。可在「安装包列表」展开「安装包来源策略」查看设置。
            </p>
            <p v-else-if="draftOnly">
                仅保存为受限草稿，同一套件和架构不能重传已有版本。白名单保护的套件不接受直传。
                <template v-if="policy.allowTrustedImports === true"
                    >需要发布成品包时，在下方「上传记录 → 版本详情 →
                    可信导入」提交独立摘要和来源，核验后申请逐包授权。</template
                >
                <template v-else
                    >草稿不能直接签发、审批或发布。可通过允许的流水线构建新版本。<template
                        v-if="policy.allowTrustedImports === false"
                        >如需逐包核验，请先在「安装包来源策略」开启可信导入。</template
                    ></template
                >
            </p>
            <p v-else>读取版本和架构，校验通过后保存为草稿。</p>
        </div>
        <button
            v-if="policy && !uploadEnabled"
            type="button"
            class="secondary"
            @click="emit('open-packages')"
        >
            前往安装包列表
        </button>
        <input
            v-if="uploadEnabled"
            ref="fileInput"
            type="file"
            accept=".spk"
            multiple
            aria-label="选择一个或多个 SPK 文件"
            :disabled="busy"
            @change="choose"
        />
        <button
            type="button"
            v-if="uploadEnabled"
            @click="upload"
            :disabled="busy || !selected.length"
        >
            {{
                busy
                    ? "处理中…"
                    : (draftOnly ? "上传为受限草稿" : "上传并检查") +
                      `（${selected.length}）`
            }}
        </button>
    </section>
    <section
        v-if="uploadResults.length"
        class="card"
        aria-labelledby="upload-results"
    >
        <h2 id="upload-results">本批上传结果</h2>
        <ul aria-live="polite">
            <li v-for="(result, index) in uploadResults" :key="index">
                {{ result.name }} · {{ result.success ? "通过" : "失败" }} ·
                {{ result.outcome }}
            </li>
        </ul>
        <p v-if="!busy && selected.length">
            可重新提交失败的文件，或选择其他 SPK。
        </p>
    </section>
    <AdminPackagesPage
        section="upload"
        :refresh-key="refreshKey"
        @open-build="emit('open-build', $event)"
    />
    <SpkUploadFailureHistory :refresh-key="failureRefreshKey" />
</template>

<style scoped>
.uploader {
    flex-wrap: wrap;
}
.uploader > div {
    flex-basis: 20rem;
}
@media (max-width: 800px) {
    .uploader > div {
        flex-basis: auto;
    }
}
</style>
