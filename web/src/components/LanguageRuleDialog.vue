<script setup lang="ts">
import { computed, ref } from "vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import LineListField from "./LineListField.vue";
import {
    saveLanguages,
    type LanguageDirectory,
    type LanguageRule,
} from "../api/languageRules";
import { revisionConflict } from "../api/request";
import { confirmAdmin } from "../utils/adminConfirmation";
import { managedTool, toolchainLabel } from "../utils/toolVersions";

const props = defineProps<{ directory: LanguageDirectory; template: string }>();
const emit = defineEmits<{
    close: [];
    saved: [result: LanguageDirectory, template: string];
    presets: [];
}>();
const definition = props.directory.defaults[props.template];
const existing = props.directory.rules.find(
    (rule) => rule.template === props.template,
);
const needsPreset = !props.template && !props.directory.presets.length;
const title = props.template
    ? "调整规则 · " + toolchainLabel(props.template)
    : "新增编译工具";
const requiredTools = definition?.required;
const conditional = computed(() =>
    requiredTools
        ? definition.tools.filter((tool) => !requiredTools.includes(tool))
        : [],
);
const inherited = !!definition && !existing?.markers.length;
const initial = {
    tool: managedTool(props.template) ?? "",
    probe: props.template.split(":")[2] ?? "long",
    enabled: existing?.enabled ?? true,
    files: (inherited ? definition.markers : (existing?.markers ?? []))
        .map((group) => group.join(" "))
        .join("\n"),
    constraint: existing?.constraint ?? "*",
    preset: existing?.preset ?? "",
};
const draft = ref({ ...initial });
const primary = computed(
    () => definition?.primary ?? (draft.value.tool.trim() || "工具"),
);
const changed = computed(
    () => JSON.stringify(draft.value) !== JSON.stringify(initial),
);
const missingPreset = computed(
    () =>
        draft.value.preset &&
        !props.directory.presets.includes(draft.value.preset),
);
const busy = ref(false);
const error = ref("");
const stale = ref(false);
function close() {
    if (!busy.value) emit("close");
}
function editedRule(): LanguageRule {
    const { tool, probe, enabled, files, constraint, preset } = draft.value;
    const template = props.template || "custom:" + tool.trim() + ":" + probe;
    if (!definition && !managedTool(template))
        throw new Error(
            "工具名须以小写字母开头，只能包含小写字母、数字、下划线和连字符，最长 25 个字符。",
        );
    if (!definition && ["sha256", "sha512", "native512"].includes(tool.trim()))
        throw new Error("该名称用于摘要校验，请更换工具名。");
    if (
        !existing &&
        props.directory.rules.some((rule) => rule.template === template)
    )
        throw new Error("该工具与探测参数的组合已存在，请调整已有规则。");
    // 回显默认组时仍保留继承关系，单独调整版本不会把默认标记写死。
    const markers =
        inherited && files === initial.files
            ? []
            : files
                  .split(/\r?\n/)
                  .map((line) => line.trim())
                  .filter(Boolean)
                  .map((line) => line.split(/\s+/));
    if (!definition && !markers.length)
        throw new Error("请填写能识别该工具的标记文件。");
    if (markers.length > 8 || markers.some((group) => group.length > 4))
        throw new Error("标记文件最多 8 组，每组最多 4 个。");
    if (
        markers
            .flat()
            .some(
                (name) =>
                    !/^(?:\*\.)?[A-Za-z0-9._-]{1,80}$/.test(name) ||
                    name === "." ||
                    name === "..",
            )
    )
        throw new Error(
            "标记仅支持文件名或 *.扩展名，请勿填写目录路径或命令。",
        );
    if (!constraint.trim())
        throw new Error("请填写主工具版本要求，不限版本时填写 *。");
    if ((!definition && !preset) || (enabled && missingPreset.value))
        throw new Error("请选择可用的编译镜像预设。");
    return {
        template,
        enabled,
        markers,
        constraint: constraint.trim(),
        preset,
    };
}
async function persist(remove: boolean) {
    if (busy.value || stale.value) return;
    busy.value = true;
    error.value = "";
    try {
        // 保存完整修订，原位替换一个模板，保留其他规则及管理员指定的匹配顺序。
        const rules = [...props.directory.rules];
        let template = props.template;
        const index = rules.findIndex((item) => item.template === template);
        if (remove) {
            if (index < 0) return;
            rules.splice(index, 1);
        } else {
            const updated = editedRule();
            template = updated.template;
            if (index < 0) rules.push(updated);
            else rules[index] = updated;
        }
        const result = await saveLanguages(props.directory.revision, rules);
        if (!result)
            throw new Error("未取得保存后的语言规则，请重新加载核对。");
        emit("saved", result, template);
    } catch (failure) {
        stale.value = revisionConflict(failure);
        error.value = stale.value
            ? "其他人已更新规则。本次输入已保留，请复制所需内容，关闭弹框并重新加载。"
            : failure instanceof Error
              ? failure.message
              : "保存语言规则失败。";
    } finally {
        busy.value = false;
    }
}
async function save() {
    if (!needsPreset && changed.value) await persist(false);
}
async function reset() {
    if (!existing || busy.value) return;
    if (
        await confirmAdmin({
            title: definition
                ? "恢复 " + props.template + " 的默认规则？"
                : "移除 " + toolchainLabel(props.template) + " 的规则？",
            message:
                "确认后立即保存。下次分析将使用更新后的规则，已审批的修订保持不变。",
            confirmLabel: definition ? "恢复默认" : "移除规则",
        })
    )
        await persist(true);
}
</script>

<template>
    <AdminFormDialog
        :model-value="true"
        :title="title"
        :busy="busy"
        @update:model-value="close"
    >
        <form class="rule-editor" @submit.prevent="save">
            <fieldset :disabled="busy">
                <div v-if="definition" class="tool-summary">
                    <div class="tool-list">
                        <span>{{
                            definition.required ? "预设必备" : "支持的工具"
                        }}</span>
                        <code
                            v-for="name in definition.required ??
                            definition.tools"
                            :key="name"
                            >{{ name }}</code
                        >
                    </div>
                    <div v-if="conditional.length" class="tool-list">
                        <span>按需匹配</span>
                        <code v-for="name in conditional" :key="name">{{
                            name
                        }}</code>
                    </div>
                    <p>
                        内置工具清单只读。此处设置主工具
                        {{ primary }}
                        的版本，其他工具按项目声明匹配。要识别新工具，请单独新增编译工具。
                    </p>
                </div>
                <template v-else>
                    <div class="tool-summary">
                        <strong>为独立工具创建识别规则</strong>
                        <p>
                            先在「环境预设」登记含该工具的 shell
                            镜像、固定摘要、目标架构和实际版本，留空离线依赖。请在
                            Worker 上备好镜像。
                        </p>
                        <p>
                            例如预设登记 <code>crystal=1.7.3</code>，这里填写
                            <code>crystal</code>，选择
                            <code>--version</code>，标记填
                            <code>shard.yml shard.lock</code>。
                        </p>
                    </div>
                    <div v-if="needsPreset" class="no-presets">
                        <p>暂无可选预设。保存预设后回到这里新增工具。</p>
                        <button
                            type="button"
                            class="secondary"
                            @click="emit('presets')"
                        >
                            前往环境预设
                        </button>
                    </div>
                    <div v-else class="pair">
                        <label
                            >工具可执行文件<input
                                v-model="draft.tool"
                                maxlength="25"
                                :readonly="!!existing"
                                placeholder="如 crystal"
                                spellcheck="false"
                        /></label>
                        <label
                            >探测参数<select
                                v-model="draft.probe"
                                :disabled="!!existing"
                            >
                                <option value="long">--version</option>
                                <option value="short">-version</option>
                                <option value="version">version</option>
                            </select></label
                        >
                    </div>
                    <small v-if="existing"
                        >工具名和探测参数共同标识这条规则。要更换命令，请新增工具。</small
                    >
                </template>
                <template v-if="!needsPreset">
                    <div class="markers">
                        <LineListField
                            label="标记文件"
                            v-model="draft.files"
                            :max-rows="8"
                            :placeholder="
                                definition
                                    ? '输入文件名或 *.扩展名'
                                    : 'shard.yml shard.lock'
                            "
                        />
                        <small
                            >每组最多 4
                            个文件名，用空格分隔。同组文件须在同一目录中同时存在，任一组匹配即可。支持
                            *.扩展名。{{
                                definition ? "全部清空后使用默认标记。" : ""
                            }}</small
                        >
                    </div>
                    <div class="pair">
                        <label
                            >{{ primary }} 版本要求<input
                                v-model="draft.constraint"
                                maxlength="120"
                                placeholder="*"
                                spellcheck="false"
                        /></label>
                        <label
                            >编译镜像预设<select v-model="draft.preset">
                                <option value="" :disabled="!definition">
                                    {{
                                        definition
                                            ? "自动匹配"
                                            : "请选择固定预设"
                                    }}
                                </option>
                                <option
                                    v-if="missingPreset"
                                    :value="draft.preset"
                                    disabled
                                >
                                    {{ draft.preset }}（不可用）
                                </option>
                                <option
                                    v-for="name in directory.presets"
                                    :key="name"
                                    :value="name"
                                >
                                    {{ name }}
                                </option>
                            </select></label
                        >
                    </div>
                    <small
                        >版本可填 * 或范围，如 &gt;=1 &lt;2。{{
                            definition
                                ? "自动匹配优先使用兼容预设。指定预设后只匹配该项。"
                                : "Worker 会在容器内检查版本，缺少工具或版本不符时停止构建。"
                        }}</small
                    >
                    <label class="toggle"
                        ><input
                            type="checkbox"
                            v-model="draft.enabled"
                        />启用规则</label
                    >
                </template>
            </fieldset>
            <p v-if="error" role="alert" class="error">{{ error }}</p>
            <div class="actions">
                <button
                    v-if="existing"
                    class="secondary reset"
                    type="button"
                    :disabled="busy || stale"
                    @click="reset"
                >
                    {{ definition ? "恢复默认" : "移除规则" }}
                </button>
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="close"
                >
                    取消
                </button>
                <button
                    v-if="!needsPreset"
                    type="submit"
                    :disabled="!changed || busy || stale"
                >
                    {{ busy ? "正在保存…" : "保存规则" }}
                </button>
            </div>
        </form>
    </AdminFormDialog>
</template>

<style scoped>
.rule-editor,
fieldset,
.markers,
.tool-summary,
label:not(.toggle) {
    display: grid;
    min-width: 0;
    gap: 8px;
}
.rule-editor {
    gap: 16px;
    overflow-wrap: anywhere;
}
fieldset {
    padding: 0;
    margin: 0;
    border: 0;
    gap: 14px;
}
p {
    margin: 0;
}
.tool-summary {
    background: #f2f8f7;
    padding: 14px 16px;
    border-radius: 8px;
}
.tool-list,
.actions,
.toggle,
.no-presets {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
}
.tool-list span {
    font-size: 13px;
    font-weight: 650;
    margin-right: 4px;
}
.tool-summary code {
    font-size: 13px;
    padding: 2px 6px;
    border-radius: 4px;
    color: #115a55;
    background: #dcefeb;
}
.tool-summary p,
small,
.no-presets p {
    font-size: 13px;
    color: #506973;
    line-height: 1.6;
}
.pair {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 230px), 1fr));
    align-items: end;
    gap: 14px;
}
label {
    font-size: 14px;
    font-weight: 600;
}
input,
select {
    font-weight: 400;
}
.actions {
    border-top: 1px solid var(--admin-border);
    padding-top: 16px;
    justify-content: flex-end;
}
.reset {
    margin-right: auto;
    color: #97382f;
}
</style>
