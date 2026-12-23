<script setup lang="ts">
import { computed } from "vue";
import type { UpgradePolicy } from "../api/buildTasks";
import { readInfoField, upgradeBackupScope } from "../utils/packageInfo";

const props = defineProps<{ info: string }>();
const policy = defineModel<UpgradePolicy | null>();
const cleanup = defineModel<boolean | null>("cleanup");
const legacy = computed(() =>
    upgradeBackupScope(readInfoField(props.info, "package")),
);
function toggle(event: Event) {
    policy.value = (event.target as HTMLInputElement).checked
        ? { paths: ["config"] }
        : null;
    if (cleanup.value == null) cleanup.value = true;
}
function setCleanup(event: Event) {
    cleanup.value = (event.target as HTMLInputElement).checked;
}
function editPath(index: number, event?: Event) {
    if (!policy.value) return;
    const paths = [...policy.value.paths];
    if (event) paths[index] = (event.target as HTMLInputElement).value;
    else paths.splice(index, 1);
    policy.value = { ...policy.value, paths };
}
function addPath() {
    if (policy.value)
        policy.value = { ...policy.value, paths: [...policy.value.paths, ""] };
}
function setPort(event: Event) {
    if (!policy.value) return;
    const port = (event.target as HTMLInputElement).valueAsNumber;
    policy.value = {
        ...policy.value,
        healthPort: Number.isNaN(port) ? null : port,
        healthPath: Number.isNaN(port) ? null : policy.value.healthPath || "/",
    };
}
function setEndpoint(event: Event) {
    if (policy.value)
        policy.value = {
            ...policy.value,
            healthPath: (event.target as HTMLInputElement).value,
        };
}
</script>
<template>
    <section class="upgrade-policy">
        <strong>升级备份</strong>
        <label class="switch-line"
            ><input type="checkbox" :checked="!!policy" @change="toggle" />
            <span>自定义备份路径和启动检查</span></label
        >
        <template v-if="policy">
            <small
                >相对于套件数据目录。可填文件、目录或
                data/*.db。任一规则无匹配时停止升级。请确保应用已停止写入。</small
            >
            <div v-for="(path, i) in policy.paths" :key="i" class="path-line">
                <input
                    required
                    maxlength="240"
                    :aria-label="'备份路径 ' + (i + 1)"
                    :value="path"
                    @input="editPath(i, $event)"
                    placeholder="config"
                />
                <button
                    v-if="policy.paths.length > 1"
                    type="button"
                    class="secondary"
                    @click="editPath(i)"
                >
                    移除
                </button>
            </div>
            <button
                type="button"
                class="secondary"
                :disabled="policy.paths.length >= 32"
                @click="addPath"
            >
                添加路径
            </button>
            <label
                >本机 HTTP 端口（可选）<input
                    type="number"
                    min="1"
                    max="65535"
                    :value="policy.healthPort"
                    @input="setPort"
                    placeholder="留空仅检查服务状态"
            /></label>
            <label v-if="policy.healthPort != null"
                >就绪检查路径<input
                    required
                    maxlength="200"
                    :value="policy.healthPath"
                    @input="setEndpoint"
                    placeholder="/health"
            /></label>
            <small v-if="policy.healthPort != null"
                >服务状态正常且接口返回 2xx 后才清理。</small
            >
            <small v-if="legacy"
                >自定义规则取代内置清理。原脚本另建的备份不会被删除。</small
            >
        </template>
        <small v-else-if="legacy"
            >当前使用内置规则，管理{{ legacy }}的升级副本。</small
        >
        <small v-else>未启用时保留套件原有的升级脚本。</small>
        <template v-if="policy || legacy">
            <label class="switch-line"
                ><input
                    type="checkbox"
                    :checked="cleanup !== false"
                    @change="setCleanup"
                />
                <span>启动检查通过后清理升级备份</span></label
            >
            <small
                >仅清理本规则管理的副本。启动失败时保留。不会删除手动备份或平台历史
                SPK。</small
            >
        </template>
    </section>
</template>
<style scoped>
.upgrade-policy {
    display: grid;
    gap: 10px;
    min-width: 0;
    padding-block: 12px;
    border-top: 1px solid #dce7e9;
}
.upgrade-policy .switch-line,
.path-line {
    display: flex;
    align-items: flex-start;
    gap: 8px;
    line-height: 22px;
}
.upgrade-policy .switch-line {
    cursor: pointer;
}
.upgrade-policy .switch-line input[type="checkbox"] {
    flex: 0 0 16px;
    width: 16px;
    height: 16px;
    margin: 3px 0;
}
.path-line input {
    min-width: 0;
    flex: 1;
}
.upgrade-policy button {
    justify-self: start;
}
.upgrade-policy small {
    line-height: 1.55;
    color: #506979;
}
</style>
