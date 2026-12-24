<script setup lang="ts">
import { computed, ref } from "vue";
import type {
    ScriptBackup,
    UpgradePolicy,
    UpgradeRules,
} from "../api/buildTasks";

import { parseUpgradePolicy } from "../utils/upgradePolicy";

const policy = defineModel<UpgradePolicy | null>();
const cleanup = defineModel<boolean | null>("cleanup");
const rules = computed(() => policy.value?.rules ?? {});
const backup = computed(() => rules.value.scriptBackup);
const importError = ref("");

function toggle(event: Event) {
    if ((event.target as HTMLInputElement).checked) {
        policy.value = { paths: [] };
        cleanup.value ??= true;
    } else clearPolicy();
}

function clearPolicy() {
    policy.value = null;
    cleanup.value = null;
    importError.value = "";
}

function text(event: Event) {
    return (event.target as HTMLInputElement).value.trim();
}

function list(event: Event) {
    return text(event)
        .split(/[\s,，]+/)
        .filter(Boolean);
}

function update(changes: Partial<UpgradePolicy>) {
    if (policy.value) policy.value = { ...policy.value, ...changes };
}

function setRules(changes: Partial<UpgradeRules>) {
    update({ rules: { ...rules.value, ...changes } });
}

function setPort(event: Event) {
    if (!policy.value) return;
    if (text(event)) {
        update({
            healthPort: Number(text(event)),
            healthPath: policy.value.healthPath || "/",
        });
        return;
    }
    const {
        usePackagePort,
        healthStatuses,
        versionField,
        versionMode,
        ...other
    } = rules.value;
    update({ healthPort: null, healthPath: null, rules: other });
}

function setVersion(event: Event) {
    const versionField = text(event) || undefined;
    setRules({
        versionField,
        versionMode: versionField
            ? (rules.value.versionMode ?? "PACKAGE")
            : undefined,
    });
}

function setConflicts(event: Event) {
    const conflictPackages = list(event);
    setRules({
        conflictPackages,
        migrationMarker: conflictPackages.length
            ? rules.value.migrationMarker
            : undefined,
    });
}

function setBackupType(event: Event) {
    const kind = text(event);
    const entries = { requiredEntries: [] };
    const scriptBackup =
        kind === "archive"
            ? { ...entries, archive: "" }
            : kind === "pointer"
              ? { ...entries, pointer: "" }
              : undefined;
    setRules({ scriptBackup });
}

function editBackup(changes: Partial<ScriptBackup>) {
    if (backup.value)
        setRules({ scriptBackup: { ...backup.value, ...changes } });
}

async function loadPolicy(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = "";
    if (!file) return;
    importError.value = "";
    try {
        if (file.size > 65536) throw new Error();
        policy.value = parseUpgradePolicy(await file.text());
        cleanup.value ??= true;
    } catch {
        importError.value =
            "请选择包含 paths 数组的升级策略 JSON 文件，最大 64 KiB。";
    }
}
function exportPolicy() {
    const blob = new Blob([JSON.stringify(policy.value, null, 2)], {
        type: "application/json",
    });
    const link = document.createElement("a");
    link.href = URL.createObjectURL(blob);
    link.download = "upgrade-policy.json";
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}
</script>

<template>
    <section class="upgrade-policy">
        <strong>安装预检和升级保护</strong>
        <label class="switch-line">
            <input type="checkbox" :checked="!!policy" @change="toggle" />
            <span>为当前组包修订配置规则</span>
        </label>
        <div v-if="!policy && cleanup != null" class="migration" role="alert">
            此修订只有清理开关，缺少具体规则。请补充策略或明确选择仅用原有脚本，再保存新修订。
            <button type="button" class="secondary" @click="clearPolicy">
                仅用原有脚本
            </button>
        </div>
        <small v-else-if="!policy"
            >未启用时沿用套件原有脚本。平台不会根据套件名称推断升级操作。</small
        >
        <template v-if="policy">
            <label
                >导入策略（可选）<input
                    type="file"
                    accept=".json,application/json"
                    @change="loadPolicy"
            /></label>
            <button type="button" class="secondary" @click="exportPolicy">
                导出当前策略
            </button>
            <small v-if="importError" role="alert">{{ importError }}</small>
            <small
                >至少填写一项预检、备份或 HTTP
                检查。多项用逗号或换行分隔。</small
            >
            <details>
                <summary>安装和升级前检查</summary>
                <label
                    >必须空闲的 TCP 端口<input
                        :value="rules.checkPorts?.join(', ')"
                        @change="
                            setRules({ checkPorts: list($event).map(Number) })
                        "
                /></label>
                <label
                    >冲突套件 ID<input
                        :value="rules.conflictPackages?.join(', ')"
                        @change="setConflicts"
                /></label>
                <label v-if="rules.conflictPackages?.length"
                    >迁移完成标记（可选）<input
                        :value="rules.migrationMarker"
                        @input="
                            setRules({
                                migrationMarker: text($event) || undefined,
                            })
                        "
                /></label>
                <small
                    >若有冲突套件，仅当本套件数据目录中存在指定的迁移标记文件时允许继续。端口仍须空闲。</small
                >
            </details>
            <label
                >升级前备份的必选路径<textarea
                    rows="2"
                    :value="policy.paths.join('\n')"
                    placeholder="相对于套件数据目录，每行一个"
                    @change="update({ paths: list($event) })"
                />
            </label>
            <label
                >可选路径<input
                    :value="rules.optionalPaths?.join(', ')"
                    placeholder="不存在时跳过"
                    @change="setRules({ optionalPaths: list($event) })"
            /></label>
            <small
                >路径可填文件、目录或末级通配符。必选路径缺失时停止升级。只做预检或管理原脚本副本时可留空。</small
            >
            <details :open="!!backup">
                <summary>原升级脚本生成的副本</summary>
                <label
                    >副本类型
                    <select
                        :value="
                            !backup
                                ? ''
                                : backup.archive != null
                                  ? 'archive'
                                  : 'pointer'
                        "
                        @change="setBackupType"
                    >
                        <option value="">不管理</option>
                        <option value="archive">归档文件</option>
                        <option value="pointer">由标记文件指向的目录</option>
                    </select>
                </label>
                <template v-if="backup">
                    <label v-if="backup.archive != null"
                        >归档文件名<input
                            required
                            :value="backup.archive"
                            @input="editBackup({ archive: text($event) })"
                    /></label>
                    <template v-else>
                        <label
                            >标记文件名<input
                                required
                                :value="backup.pointer"
                                @input="editBackup({ pointer: text($event) })"
                        /></label>
                        <label
                            >JSON 字段<input
                                :value="backup.pointerField"
                                placeholder="纯文本标记留空"
                                @input="
                                    editBackup({
                                        pointerField: text($event) || undefined,
                                    })
                                "
                        /></label>
                        <label
                            >父目录名<input
                                :value="backup.parent"
                                placeholder="留空表示套件数据目录"
                                @input="
                                    editBackup({
                                        parent: text($event) || undefined,
                                    })
                                "
                        /></label>
                    </template>
                    <label
                        >副本必含的顶层文件或目录<input
                            required
                            :value="backup.requiredEntries?.join(', ')"
                            @change="
                                editBackup({ requiredEntries: list($event) })
                            "
                    /></label>
                    <label
                        >允许的额外顶层项<input
                            :value="backup.optionalEntries?.join(', ')"
                            @change="
                                editBackup({ optionalEntries: list($event) })
                            "
                    /></label>
                    <small
                        >只清理由原 preupgrade
                        脚本在本次升级中生成且内容符合声明的副本。</small
                    >
                </template>
            </details>
            <details :open="!!policy.healthPort">
                <summary>启动检查</summary>
                <label
                    >最多尝试次数<input
                        type="number"
                        min="1"
                        max="300"
                        placeholder="30"
                        :value="rules.attempts"
                        @change="
                            setRules({
                                attempts: text($event)
                                    ? Number(text($event))
                                    : undefined,
                            })
                        "
                /></label>
                <label
                    >本机 HTTP 端口<input
                        type="number"
                        min="1"
                        max="65535"
                        :value="policy.healthPort"
                        placeholder="留空仅检查服务状态"
                        @change="setPort"
                /></label>
                <template v-if="policy.healthPort != null">
                    <label class="switch-line"
                        ><input
                            type="checkbox"
                            :checked="rules.usePackagePort"
                            @change="
                                setRules({
                                    usePackagePort: !rules.usePackagePort,
                                })
                            "
                        />优先使用 DSM 分配的端口</label
                    >
                    <label
                        >检查路径<input
                            required
                            maxlength="200"
                            :value="policy.healthPath"
                            @input="update({ healthPath: text($event) })"
                    /></label>
                    <label
                        >接受的 HTTP 状态码<input
                            placeholder="200-299"
                            :value="rules.healthStatuses"
                            @change="
                                setRules({
                                    healthStatuses:
                                        list($event).join(',') || undefined,
                                })
                            "
                    /></label>
                    <label
                        >版本字段（可选）<input
                            :value="rules.versionField"
                            placeholder="JSON 字段，用点分隔"
                            @input="setVersion"
                    /></label>
                    <label v-if="rules.versionField"
                        >比较版本
                        <select
                            :value="rules.versionMode ?? 'PACKAGE'"
                            @change="
                                setRules({
                                    versionMode:
                                        text($event) === 'PACKAGE'
                                            ? 'PACKAGE'
                                            : 'APPLICATION',
                                })
                            "
                        >
                            <option value="PACKAGE">完整套件版本</option>
                            <option value="APPLICATION">
                                去除连字符后的修订号
                            </option>
                        </select>
                    </label>
                </template>
            </details>
            <label class="switch-line"
                ><input
                    type="checkbox"
                    :checked="cleanup !== false"
                    @change="cleanup = cleanup === false"
                /><span>启动检查通过后清理升级备份</span></label
            >
            <small
                >仅处理本规则管理的升级副本，启动失败时保留。关闭后保留副本，跳过清理前的就绪检查。</small
            >
        </template>
    </section>
</template>
<style scoped>
.upgrade-policy,
.upgrade-policy details[open],
.migration {
    display: grid;
    gap: 10px;
    min-width: 0;
}
.upgrade-policy {
    padding-block: 12px;
    border-top: 1px solid #dce7e9;
}
.upgrade-policy details {
    padding: 10px;
    border: 1px solid #dce7e9;
    border-radius: 6px;
    min-width: 0;
}
.upgrade-policy summary {
    cursor: pointer;
    font-weight: 600;
}
.upgrade-policy details[open] summary {
    margin-bottom: 8px;
}
.upgrade-policy details label {
    margin-block: 8px;
}
.upgrade-policy label:not(.switch-line) {
    display: grid;
    gap: 5px;
    min-width: 0;
}
.upgrade-policy input:not([type="checkbox"]),
.upgrade-policy select,
.upgrade-policy textarea {
    width: 100%;
    min-width: 0;
    box-sizing: border-box;
}
.upgrade-policy .switch-line {
    display: flex;
    align-items: flex-start;
    gap: 8px;
    line-height: 22px;
    cursor: pointer;
}
.upgrade-policy .switch-line input[type="checkbox"] {
    flex: 0 0 16px;
    width: 16px;
    height: 16px;
    margin: 3px 0;
}
.upgrade-policy button {
    justify-self: start;
}
.upgrade-policy small {
    line-height: 1.55;
    color: #506979;
}
.upgrade-policy [role="alert"] {
    color: #91421c;
}
</style>
