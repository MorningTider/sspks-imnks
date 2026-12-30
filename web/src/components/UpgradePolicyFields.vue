<script setup lang="ts">
import { computed, ref } from "vue";
import DatabasePolicyFields from "./DatabasePolicyFields.vue";
import LineListField from "./LineListField.vue";
import type {
    DatabasePolicy,
    LifecycleRules,
    ScriptBackup,
    UpgradePolicy,
    UpgradeRules,
} from "../api/buildTasks";

import {
    lifecyclePreview,
    parseUpgradePolicy,
    supportsFailureRecovery,
} from "../utils/upgradePolicy";

const policy = defineModel<UpgradePolicy | null>();
const cleanup = defineModel<boolean | null>("cleanup");
const rules = computed(() => policy.value?.rules ?? {});
const backup = computed(() => rules.value.scriptBackup);
const lifecycle = computed(() => rules.value.lifecycle ?? {});
const preview = computed(() =>
    policy.value
        ? lifecyclePreview(policy.value, cleanup.value !== false)
        : null,
);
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

function list(value: string) {
    return value.split(/[\s,，]+/).filter(Boolean);
}

function update(changes: Partial<UpgradePolicy>) {
    if (policy.value) policy.value = { ...policy.value, ...changes };
}

function setRules(changes: Partial<UpgradeRules>) {
    update({ rules: { ...rules.value, ...changes } });
}

function nextLifecycle(changes: Partial<LifecycleRules>) {
    const next = { ...lifecycle.value, ...changes };
    const active = Object.values(next).some((value) =>
        Array.isArray(value) ? value.length > 0 : Boolean(value),
    );
    return active ? next : undefined;
}

function setLifecycle(changes: Partial<LifecycleRules>) {
    setRules({ lifecycle: nextLifecycle(changes) });
}

function setDatabase(database?: DatabasePolicy) {
    if (!database && !policy.value?.paths.length)
        setRules({
            database,
            lifecycle: nextLifecycle({
                allowRestore: undefined,
                restoreOnStartFailure: undefined,
            }),
        });
    else setRules({ database });
}

function toggleRestore() {
    const allowRestore = !lifecycle.value.allowRestore;
    const database = rules.value.database;
    setRules({
        database:
            database && !allowRestore
                ? { ...database, restoreProfile: undefined }
                : database,
        lifecycle: nextLifecycle({
            allowRestore,
            restoreOnStartFailure: allowRestore
                ? lifecycle.value.restoreOnStartFailure
                : undefined,
        }),
    });
}

function toggleFailureRecovery(event: Event) {
    setLifecycle({
        restoreOnStartFailure:
            (event.target as HTMLInputElement).checked || undefined,
    });
}

function setPersistentPaths(value: string) {
    const persistentPaths = list(value);
    setLifecycle({
        persistentPaths,
        protectUninstall: persistentPaths.length
            ? lifecycle.value.protectUninstall
            : undefined,
    });
}

function setSnapshotPaths(value: string) {
    const paths = list(value);
    if (
        !paths.length &&
        lifecycle.value.allowRestore &&
        !rules.value.database
    ) {
        update({
            paths,
            rules: {
                ...rules.value,
                lifecycle: nextLifecycle({
                    allowRestore: undefined,
                    restoreOnStartFailure: undefined,
                }),
            },
        });
        return;
    }
    update({ paths });
}

function setOptionalPaths(value: string) {
    setRules({ optionalPaths: list(value) });
}

function setCheckPorts(value: string) {
    setRules({ checkPorts: list(value).map(Number) });
}

function setHealthStatuses(value: string) {
    setRules({ healthStatuses: list(value).join(",") || undefined });
}

function setSpace(event: Event) {
    setLifecycle({
        minimumFreeMiB: text(event) ? Number(text(event)) : undefined,
    });
}

function setMinimumVersion(event: Event) {
    setLifecycle({ minimumVersion: text(event) || undefined });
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

function setConflicts(value: string) {
    const conflictPackages = list(value);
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

function setRequiredEntries(value: string) {
    editBackup({ requiredEntries: list(value) });
}

function setOptionalEntries(value: string) {
    editBackup({ optionalEntries: list(value) });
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
            "导入失败。请检查 JSON 格式、paths 数组及规则字段，文件不能超过 64 KiB。";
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
        <strong>套件生命周期</strong>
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
                >至少配置一项规则。点「＋」添加一项，点「−」移除。保存和审批后用于后续组包。</small
            >
            <details>
                <summary>安装和升级前检查</summary>
                <label
                    >最低可用空间（MiB）
                    <input
                        type="number"
                        min="1"
                        max="2147483647"
                        :value="lifecycle.minimumFreeMiB"
                        @change="setSpace"
                    />
                </label>
                <label
                    >允许升级的最低已装版本
                    <input
                        maxlength="240"
                        pattern="[0-9]+([._\-][0-9]+)+"
                        placeholder="例如 1.0-3，仅升级时检查"
                        :value="lifecycle.minimumVersion"
                        @input="setMinimumVersion"
                    />
                </label>
                <LineListField
                    label="必须空闲的 TCP 端口"
                    placeholder="例如 8080"
                    :model-value="rules.checkPorts?.join('\n') ?? ''"
                    :max-rows="32"
                    @change="setCheckPorts"
                />
                <LineListField
                    label="冲突套件 ID"
                    :model-value="rules.conflictPackages?.join('\n') ?? ''"
                    :max-rows="32"
                    @change="setConflicts"
                />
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
            <details>
                <summary>持久化目录与卸载保护</summary>
                <LineListField
                    label="持久化目录"
                    placeholder="相对于套件数据目录"
                    :model-value="lifecycle.persistentPaths?.join('\n') ?? ''"
                    :max-rows="32"
                    @change="setPersistentPaths"
                />
                <small
                    >首次安装时创建缺失的目录。升级前后要求目录存在且可读写，禁止通配符、链接和挂载点。需要备份时请在下方单独填写路径。</small
                >
                <label class="switch-line">
                    <input
                        type="checkbox"
                        :disabled="!lifecycle.persistentPaths?.length"
                        :checked="lifecycle.protectUninstall"
                        @change="
                            setLifecycle({
                                protectUninstall: !lifecycle.protectUninstall,
                            })
                        "
                    />
                    <span>持久化目录中仍有数据时阻止卸载</span>
                </label>
            </details>
            <LineListField
                label="升级前备份的必选路径"
                :model-value="policy.paths.join('\n')"
                :max-rows="32"
                placeholder="相对于套件数据目录"
                @change="setSnapshotPaths"
            />
            <LineListField
                label="可选路径"
                :model-value="rules.optionalPaths?.join('\n') ?? ''"
                :max-rows="32"
                placeholder="不存在时跳过"
                @change="setOptionalPaths"
            />
            <small
                >必选和可选路径合计最多 32
                项，可填文件、目录或末级通配符。必选路径缺失时停止升级。只做预检或管理原脚本副本时可留空。</small
            >
            <label class="switch-line">
                <input
                    type="checkbox"
                    :disabled="!policy.paths.length && !rules.database"
                    :checked="lifecycle.allowRestore"
                    @change="toggleRestore"
                />
                <span>为平台快照生成隔离恢复工具</span>
            </label>
            <small v-if="lifecycle.allowRestore"
                >快照会附带 SHA-256 摘要。手动运行 scripts/sspks-restore
                可将保留的快照恢复到独立目录或隔离库，不覆盖运行数据。成功清理后无法恢复该快照。</small
            >
            <label class="switch-line">
                <input
                    type="checkbox"
                    :disabled="
                        !lifecycle.restoreOnStartFailure &&
                        !supportsFailureRecovery(policy)
                    "
                    :checked="lifecycle.restoreOnStartFailure"
                    @change="toggleFailureRecovery"
                />
                <span>升级后首次启动失败时自动恢复数据目录</span>
            </label>
            <small v-if="!supportsFailureRecovery(policy)">
                需启用隔离恢复和每次启动检查，且只备份一个顶层目录，不含可选路径、数据库策略或原脚本副本。
            </small>
            <small
                v-if="
                    lifecycle.restoreOnStartFailure &&
                    !supportsFailureRecovery(policy)
                "
                role="alert"
            >
                当前策略不满足自动恢复条件，请调整配置或关闭自动恢复后再保存。
            </small>
            <small v-else-if="lifecycle.restoreOnStartFailure">
                仅适用于服务独占的本地数据。确认服务已停止后才切换目录。保留失败数据和快照，复核后才能再次启动。不会降级
                SPK 或恢复外部数据库。
            </small>
            <DatabasePolicyFields
                :model-value="rules.database"
                :restore="lifecycle.allowRestore"
                @update:model-value="setDatabase"
            />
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
                    <LineListField
                        label="副本必含的顶层文件或目录"
                        required
                        :model-value="backup.requiredEntries?.join('\n') ?? ''"
                        :max-rows="32"
                        @change="setRequiredEntries"
                    />
                    <LineListField
                        label="允许的额外顶层项"
                        :model-value="backup.optionalEntries?.join('\n') ?? ''"
                        :max-rows="32"
                        @change="setOptionalEntries"
                    />
                    <small
                        >只清理由原 preupgrade
                        脚本在本次升级中生成且内容符合声明的副本。</small
                    >
                </template>
            </details>
            <details :open="!!policy.healthPort">
                <summary>启动和停止检查</summary>
                <label class="switch-line">
                    <input
                        type="checkbox"
                        :checked="!!rules.database || lifecycle.verifyStart"
                        :disabled="!!rules.database"
                        @change="
                            setLifecycle({
                                verifyStart: !lifecycle.verifyStart,
                            })
                        "
                    />
                    <span>每次启动后检查就绪状态，未通过时向 DSM 报告失败</span>
                </label>
                <label class="switch-line">
                    <input
                        type="checkbox"
                        :checked="lifecycle.verifyStop"
                        @change="
                            setLifecycle({ verifyStop: !lifecycle.verifyStop })
                        "
                    />
                    <span>每次停止后验证原脚本 status 的退出码为 3</span>
                </label>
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
                    <LineListField
                        label="接受的 HTTP 状态码"
                        placeholder="200-299"
                        :model-value="
                            list(rules.healthStatuses ?? '').join('\n')
                        "
                        :max-rows="32"
                        @change="setHealthStatuses"
                    />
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
                >仅处理本规则管理的升级副本，启动失败时保留。关闭后仍执行已勾选的启停检查。</small
            >
            <details v-if="preview" class="hook-preview">
                <summary>预览生成的脚本动作与权限</summary>
                <dl>
                    <template v-for="hook in preview.hooks" :key="hook.name">
                        <dt>
                            <code>{{ hook.name }}</code>
                        </dt>
                        <dd>{{ hook.action }}</dd>
                    </template>
                </dl>
                <strong>新增访问要求</strong>
                <ul>
                    <li v-for="item in preview.access" :key="item">
                        {{ item }}
                    </li>
                </ul>
                <small
                    >平台保留原脚本，不提升执行账号权限。原脚本自身的读写与网络访问请在审批时另行核对。</small
                >
            </details>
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
.upgrade-policy select {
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
.hook-preview {
    overflow-wrap: anywhere;
    font-size: 13px;
    line-height: 1.55;
}
.hook-preview dl,
.hook-preview ul {
    margin: 0;
}
.hook-preview dd {
    margin: 0 0 8px;
}
.hook-preview ul {
    padding-inline-start: 18px;
}
</style>
