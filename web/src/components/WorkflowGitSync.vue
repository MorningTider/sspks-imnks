<script setup lang="ts">
import { computed, ref } from "vue";
import type { BuildProject } from "../api/buildTasks";
import {
    previewGitSync,
    pushGitSync,
    type GitFile,
    type GitSync,
} from "../api/workflowLibrary";
import WorkflowLibraryChanges from "./WorkflowLibraryChanges.vue";

const props = defineProps<{ project: BuildProject }>();
const emit = defineEmits<{
    read: [source: GitFile];
    pending: [busy: boolean];
}>();
const branch = ref("");
const path = ref(".sspks/pipeline.yaml");
const plan = ref<GitSync>();
const confirmed = ref(false);
const busy = ref("");
const error = ref("");
const notice = ref("");
const messages: Record<GitSync["state"], string> = {
    EMPTY: "项目尚无已保存修订，分支中也没有这个文件。",
    CREATE: "分支中没有这个文件，可以将项目的已保存修订写入新文件。",
    EQUAL: "两端内容一致。可读取该提交，关联已保存修订，无需推送。",
    PULL: "远程有新版本。可拉取成草稿，核对后再应用。",
    PUSH: "本地修订有变化，远程文件仍与上次关联的内容一致。",
    CONFLICT:
        "两端都已修改，已阻止推送。请拉取成草稿，核对双方差异并在仓库中合并，再关联一致的修订。",
    REMOVED: "远程已移除曾关联的文件。请在仓库中确认后恢复，或选择新路径。",
    UNLINKED:
        "现有文件与本地内容不同，尚无共同基线。请先拉取并核对，或选择新路径。",
};
const writable = computed(
    () => plan.value?.state === "CREATE" || plan.value?.state === "PUSH",
);

function reset() {
    plan.value = undefined;
    confirmed.value = false;
    notice.value = "";
    error.value = "";
}
async function run(message: string, operation: () => Promise<void>) {
    if (busy.value) return;
    reset();
    busy.value = message;
    emit("pending", true);
    try {
        await operation();
    } catch (cause) {
        error.value =
            cause instanceof Error
                ? cause.message
                : "Git 同步失败，请重新预览。";
    } finally {
        busy.value = "";
        emit("pending", false);
    }
}
function preview() {
    return run("正在读取分支和已保存修订", async () => {
        const result = await previewGitSync(
            props.project.id,
            branch.value,
            path.value,
        );
        if (
            !result ||
            result.projectId !== props.project.id ||
            result.repository !== props.project.repository ||
            result.branch !== branch.value ||
            result.path !== path.value ||
            !/^[a-f0-9]{40}$/.test(result.parent)
        )
            throw new Error("仓库或分支已变化，请刷新项目后重试。");
        plan.value = result;
    });
}
function pull() {
    const item = plan.value;
    if (!item?.remoteDigest || busy.value) return;
    emit("read", {
        sourceProjectId: item.projectId,
        commit: item.parent,
        path: item.path,
    });
}
function push() {
    const item = plan.value;
    const approved = confirmed.value;
    if (!item?.ticket || !approved || !writable.value) return;
    return run("正在复核分支并推送", async () => {
        const link = await pushGitSync(item, approved);
        if (
            !link ||
            link.projectId !== item.projectId ||
            link.sourceProjectId !== item.projectId ||
            link.path !== item.path ||
            link.digest !== item.digest ||
            link.projectRevision !== item.revision ||
            !/^[a-f0-9]{40}$/.test(link.commit)
        )
            throw new Error("未能确认写入结果，请重新预览远程分支。");
        notice.value = "已写入 " + item.branch + " 并关联提交 " + link.commit;
    });
}
</script>
<template>
    <form class="git-sync" @submit.prevent="preview">
        <p>{{ project.repository }}</p>
        <p>
            只同步本项目的工作流文件。拉取后先核对草稿，推送只使用已保存的修订。
        </p>
        <div class="destination">
            <label
                >现有分支<input
                    v-model.trim="branch"
                    required
                    maxlength="255"
                    @input="reset"
                    placeholder="例如 main"
            /></label>
            <label
                >工作流文件<input
                    v-model.trim="path"
                    required
                    maxlength="240"
                    @input="reset"
            /></label>
        </div>
        <small>支持 .sspks/ 目录下的 JSON 和 YAML 文件。</small>
        <button type="submit" :disabled="!!busy">预览同步</button>
        <p v-if="busy || notice" role="status">{{ busy || notice }}</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <template v-if="plan">
            <p>
                <strong>{{ messages[plan.state] }}</strong>
            </p>
            <div>
                远程提交 <code>{{ plan.parent }}</code>
            </div>
            <div v-if="plan.revision">
                本地修订 <code>{{ plan.revision }}</code>
            </div>
            <details v-if="plan.changeCount">
                <summary>
                    从远程版本到本地修订的 {{ plan.changeCount }} 项变化
                </summary>
                <WorkflowLibraryChanges
                    :changes="plan.changes"
                    :total="plan.changeCount"
                />
            </details>
            <button
                v-if="plan.remoteDigest"
                type="button"
                class="secondary"
                @click="pull"
            >
                读取此提交并核对
            </button>
            <template v-if="writable">
                <p v-if="!plan.ticket">
                    要推送请先为本项目绑定有仓库写权限的 HTTPS Git 凭证。
                </p>
                <template v-else>
                    <details>
                        <summary>查看待推送文件</summary>
                        <pre>{{ plan.content }}</pre>
                    </details>
                    <p>
                        请检查内容是否含敏感信息。写入会重新排版并移除注释，可能触发仓库的自动化任务。
                    </p>
                    <label class="approval"
                        ><input type="checkbox" v-model="confirmed" />
                        授权本次使用「{{ project.name }}」的凭证写入
                        {{ plan.branch }} 分支的 {{ plan.path }}，确认有效期为 5
                        分钟。
                    </label>
                    <button type="button" :disabled="!confirmed" @click="push">
                        提交并推送
                    </button>
                </template>
            </template>
        </template>
    </form>
</template>
<style scoped>
.git-sync {
    display: grid;
    gap: 12px;
    min-width: 0;
    grid-template-columns: minmax(0, 1fr);
}
.git-sync button {
    justify-self: start;
}
.git-sync p {
    margin: 0;
}
.destination {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(230px, 100%), 1fr));
    align-items: end;
    gap: 12px;
}
.destination label {
    display: grid;
    gap: 6px;
    min-width: 0;
}
.approval {
    display: flex;
    align-items: flex-start;
    gap: 8px;
    font-weight: normal;
    line-height: 1.5;
}
.approval input {
    flex: none;
    width: 16px;
    height: 16px;
    margin-top: 4px;
}
.git-sync pre {
    overflow: auto;
    max-height: 22rem;
    white-space: pre-wrap;
}
</style>
