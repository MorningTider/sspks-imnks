<script setup lang="ts">
import { ref } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import {
    removeMirrorEntry,
    saveMirrorEntry,
    type ManagedMirror,
} from "../api/toolchainResolution";

const emit = defineEmits<{ saved: [id?: string] }>();
const visible = ref(false);
const busy = ref(false);
const removing = ref(false);
const id = ref("");
const revision = ref(0);
const url = ref("");
const cdn = ref("");
const error = ref("");

function start(entry?: ManagedMirror, remove = false) {
    if (busy.value) return;
    // 编辑期间固定最初看到的修订。后台刷新不能将旧草稿绑定到新修订。
    id.value = entry?.id ?? "";
    revision.value = entry?.revision ?? 0;
    url.value = entry ? "https://" + entry.host : "";
    cdn.value = entry?.cdn ?? "";
    removing.value = remove;
    error.value = "";
    visible.value = true;
}
async function submit() {
    if (!visible.value || busy.value) return;
    error.value = "";
    busy.value = true;
    try {
        if (removing.value) {
            await removeMirrorEntry(id.value, revision.value);
        } else {
            if (!/^[a-zA-Z0-9_-]{1,64}$/.test(id.value))
                throw new Error(
                    "标识可用英文字母、数字、下划线和短横线，最多 64 个字符。",
                );
            if (!/^https:\/\/[a-z0-9.-]+\.[a-z]+$/.test(url.value))
                throw new Error(
                    "请填写 https:// 加小写域名，去掉端口、路径和末尾的斜线。",
                );
            if (cdn.value && !/^[a-z0-9.-]+\.[a-z]+$/.test(cdn.value))
                throw new Error("CDN 只需填写小写域名，例如 cdn.example.org。");
            await saveMirrorEntry({
                id: id.value,
                url: url.value,
                cdn: cdn.value || null,
                revision: revision.value,
            });
        }
        visible.value = false;
        emit("saved", removing.value ? undefined : id.value);
    } catch (e) {
        error.value = e instanceof Error ? e.message : "镜像站配置提交失败。";
    } finally {
        busy.value = false;
    }
}
defineExpose({ start, visible });
</script>

<template>
    <AdminFormDialog
        v-model="visible"
        :title="
            removing ? '删除镜像站' : revision ? '编辑镜像站' : '新增镜像站'
        "
        :busy="busy"
        compact
    >
        <form class="form-stack" @submit.prevent="submit">
            <p v-if="removing">
                确认删除镜像站 <strong>{{ id }}</strong>（{{
                    url
                }}）？已保存的流水线和镜像版本锁保持不变。
            </p>
            <template v-else>
                <label
                    >镜像站标识
                    <input
                        required
                        maxlength="64"
                        placeholder="例如 edge"
                        v-model.trim="id"
                        :readonly="revision > 0"
                        :disabled="busy"
                        spellcheck="false"
                    />
                    <small class="muted">{{
                        revision
                            ? "保存后标识固定。"
                            : "用英文字母、数字、下划线或短横线命名。保存后标识固定。"
                    }}</small>
                </label>
                <label
                    >镜像站地址
                    <input
                        required
                        type="url"
                        maxlength="261"
                        v-model.trim="url"
                        :disabled="busy"
                        spellcheck="false"
                        placeholder="https://registry.example.org"
                    />
                    <small class="muted"
                        >请填写可信的公网 HTTPS
                        地址，使用小写域名，不含端口、路径和凭据。</small
                    >
                </label>
                <label
                    >下载 CDN 域名（可选）
                    <input
                        maxlength="253"
                        placeholder="cdn.example.org"
                        v-model.trim="cdn"
                        :disabled="busy"
                        spellcheck="false"
                    />
                    <small class="muted"
                        >仅在下载跳转到其他主机时填写，省略 https://。</small
                    >
                </label>
                <p>
                    保存后即可直连检测，无需重启。核验并启用后，平台才会从该站查询版本和镜像摘要。
                </p>
            </template>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <div class="mirror-actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="visible = false"
                >
                    取消
                </button>
                <button
                    type="submit"
                    :class="{ 'secondary danger-action': removing }"
                    :disabled="busy"
                >
                    {{
                        busy ? "提交中…" : removing ? "确认删除" : "保存镜像站"
                    }}
                </button>
            </div>
        </form>
    </AdminFormDialog>
</template>

<style scoped>
.mirror-actions {
    display: flex;
    justify-content: flex-end;
    gap: 10px;
    flex-wrap: wrap;
}
input[readonly] {
    color: var(--muted);
}
</style>
