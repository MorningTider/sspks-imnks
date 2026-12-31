<script setup lang="ts">
import { computed, ref, watch } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import {
    readDependencyTimeout,
    saveDependencyTimeout,
    type DependencyTimeout,
} from "../api/dependencySources";
import { revisionConflict } from "../api/request";
import { confirmAdmin } from "../utils/adminConfirmation";

const emit = defineEmits<{
    dirty: [value: boolean];
    saved: [label: string, settings: DependencyTimeout];
}>();
const visible = ref(false);
const target = ref({ id: "", label: "" });
const busy = ref(false);
const current = ref<DependencyTimeout>();
const draft = ref<DependencyTimeout>();
const error = ref("");
const conflict = ref(false);
const dirty = computed(
    () =>
        !!draft.value &&
        (draft.value.connectSeconds !== current.value?.connectSeconds ||
            draft.value.fileSeconds !== current.value?.fileSeconds),
);
watch(dirty, (value) => emit("dirty", value));
const valid = computed(() => {
    const c = draft.value?.connectSeconds;
    const f = draft.value?.fileSeconds;
    return (
        c != null &&
        f != null &&
        Number.isInteger(c) &&
        Number.isInteger(f) &&
        c >= 1 &&
        c <= 30 &&
        f >= Math.max(c, 5) &&
        f <= 300
    );
});

async function discard() {
    return (
        !dirty.value ||
        (await confirmAdmin({
            title: "放弃检测时限修改？",
            message: "关闭或重新加载将丢失本次未保存的时限。",
            confirmLabel: "放弃修改",
        }))
    );
}

async function close() {
    if (busy.value || !(await discard())) return;
    draft.value = undefined;
    visible.value = false;
}

async function open(ecosystem: { id: string; label: string }) {
    if (visible.value) return;
    target.value = ecosystem;
    visible.value = true;
    current.value = draft.value = undefined;
    await reload();
}

async function reload() {
    if (busy.value || !(await discard())) return;
    busy.value = true;
    error.value = "";
    try {
        const value = await readDependencyTimeout(target.value.id);
        if (!value) throw new Error("未读取到当前检测时限。");
        current.value = value;
        draft.value = { ...value };
        conflict.value = false;
    } catch (e) {
        error.value = e instanceof Error ? e.message : "读取失败，请重新加载。";
    } finally {
        busy.value = false;
    }
}

async function save() {
    if (
        busy.value ||
        !draft.value ||
        !valid.value ||
        conflict.value ||
        !dirty.value
    )
        return;
    busy.value = true;
    error.value = "";
    try {
        const value = await saveDependencyTimeout(target.value.id, draft.value);
        if (!value) throw new Error("未收到保存结果。");
        draft.value = undefined;
        visible.value = false;
        emit("saved", target.value.label, value);
    } catch (e) {
        conflict.value = revisionConflict(e);
        error.value = conflict.value
            ? "其他管理员已更新该项时限。请核对草稿并重新加载。"
            : e instanceof Error
              ? e.message
              : "保存时限失败。";
    } finally {
        busy.value = false;
    }
}
defineExpose({ open });
</script>
<template>
    <AdminFormDialog
        :model-value="visible"
        title="检测超时"
        :busy="busy"
        compact
        @update:model-value="close"
    >
        <form class="timeout-form" @submit.prevent="save">
            <strong>{{ target.label }}</strong>
            <p class="muted">
                仅影响这一项的「检测出口」和「验证文件」，不修改代理、下载顺序或
                Worker 构建时限。
            </p>
            <template v-if="draft">
                <label
                    >连接超时（秒）<input
                        type="number"
                        required
                        min="1"
                        max="30"
                        step="1"
                        v-model.number="draft.connectSeconds"
                        :disabled="busy"
                /></label>
                <label
                    >文件验证总时限（秒）<input
                        type="number"
                        required
                        min="5"
                        max="300"
                        step="1"
                        v-model.number="draft.fileSeconds"
                        :disabled="busy"
                /></label>
                <p :class="valid ? 'muted' : 'error'">
                    连接时限为 1 至 30 秒。每个出口的文件验证共用 5 至 300
                    秒，包含连接和下载时间，不能小于连接时限。请输入整数。
                </p>
            </template>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <p v-if="busy" role="status">正在处理…</p>
            <div class="actions">
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="reload"
                >
                    重新加载
                </button>
                <button
                    type="submit"
                    :disabled="busy || !dirty || !valid || conflict"
                >
                    保存时限
                </button>
            </div>
        </form>
    </AdminFormDialog>
</template>
<style scoped>
.timeout-form,
.timeout-form label {
    display: grid;
    gap: 0.6rem;
    min-width: 0;
}
.timeout-form p {
    margin: 0;
    overflow-wrap: anywhere;
}
.timeout-form input {
    width: 100%;
    min-width: 0;
}
.actions {
    display: flex;
    flex-wrap: wrap;
    gap: 0.5rem;
    justify-content: flex-end;
}
</style>
