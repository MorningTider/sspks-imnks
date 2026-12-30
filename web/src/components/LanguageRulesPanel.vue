<script setup lang="ts">
import { computed, onActivated, onMounted, ref } from "vue";
import { readLanguages, type LanguageDirectory } from "../api/languageRules";
import { managedTool, toolchainLabel } from "../utils/toolVersions";
import LanguageRuleDialog from "./LanguageRuleDialog.vue";

const emit = defineEmits<{
    saved: [];
    presets: [];
    preview: [template: string];
}>();
const data = ref<LanguageDirectory>();
const editing = ref<string>();
const busy = ref(false);
const problem = ref("");
const notice = ref("");
const preview = ref("");
const byKey = computed(
    () => new Map(data.value?.rules.map((rule) => [rule.template, rule])),
);
const templates = computed(() =>
    Object.entries(data.value?.defaults ?? {}).map(([key, definition]) => {
        const rule = byKey.value.get(key);
        const markers = rule?.markers.length
            ? rule.markers
            : definition.markers;
        return { key, rule, markers, definition };
    }),
);
const extensions = computed(
    () => data.value?.rules.filter((rule) => managedTool(rule.template)) ?? [],
);
function edit(template = "") {
    editing.value = template;
}
function close() {
    editing.value = undefined;
}
function presets() {
    close();
    emit("presets");
}
function saved(result: LanguageDirectory, template: string) {
    data.value = result;
    close();
    const rule = byKey.value.get(template);
    preview.value =
        rule?.enabled || (!rule && result.defaults[template]) ? template : "";
    const change = rule
        ? "已保存"
        : result.defaults[template]
          ? "已恢复默认"
          : "已移除";
    notice.value =
        toolchainLabel(template) +
        " " +
        change +
        "。重新分析项目后使用新规则，已审批的修订保持不变。";
    emit("saved");
}
async function load() {
    if (busy.value || editing.value !== undefined) return;
    busy.value = true;
    problem.value = notice.value = preview.value = "";
    try {
        const result = await readLanguages();
        if (!result) throw new Error("未取得语言规则。");
        data.value = result;
    } catch (failure) {
        problem.value =
            failure instanceof Error ? failure.message : "读取语言规则失败。";
    } finally {
        busy.value = false;
    }
}
onMounted(load);
// 预设由另一个分区维护，返回缓存的面板后刷新可用名称。
onActivated(() => {
    if (data.value) void load();
});
</script>
<template>
    <section class="card languages">
        <div class="toolbar">
            <h2>
                语言与工具规则 <span v-if="data">修订 {{ data.revision }}</span>
            </h2>
            <div class="buttons">
                <button
                    type="button"
                    class="secondary"
                    :disabled="busy"
                    @click="load"
                >
                    重新加载
                </button>
                <button
                    type="button"
                    :disabled="busy || !data || !!problem"
                    @click="edit()"
                >
                    新增编译工具
                </button>
            </div>
        </div>
        <p v-if="busy" role="status">正在读取语言规则…</p>
        <p v-if="problem" role="alert" class="error">{{ problem }}</p>
        <div v-if="notice" class="notice toolbar" role="status">
            <span>{{ notice }}</span>
            <button
                v-if="preview"
                class="secondary"
                type="button"
                @click="emit('preview', preview)"
            >
                去工具目录预览
            </button>
        </div>
        <div class="guide">
            <p>
                平台按同一目录下的标记文件识别模板，再根据目标架构和版本要求匹配镜像。保存规则不会改写已有流水线。
            </p>
            <details>
                <summary>怎样选择工具并用到流水线？</summary>
                <dl>
                    <dt>已有模板</dt>
                    <dd>
                        点「调整规则」设置主工具版本。自动匹配优先使用唯一兼容的预设，没有匹配项时按策略查询公共目录。多个预设匹配时需指定一个。
                    </dd>
                    <dt>新增工具</dt>
                    <dd>
                        先登记含工具的镜像，再点「新增编译工具」创建独立识别规则。平台不会把它安装到已有镜像，内置模板的工具清单也保持不变。
                    </dd>
                    <dt>使用规则</dt>
                    <dd>
                        新项目可用「自动接入」。已有流水线在「构建与测试 →
                        从固定提交生成步骤」点「自动选型并生成草稿」。步骤没有固定镜像和依赖绑定，且候选信息完整时，平台才会自动匹配。核对命令、依赖和产物后，审批并应用到节点，再保存流水线。
                    </dd>
                    <dt>固定脚本</dt>
                    <dd>
                        已锁定的 Shell 脚本和 BuildKit
                        客户端可在「项目构建环境」单独开启「项目环境适配」。
                    </dd>
                </dl>
                <button type="button" class="secondary" @click="presets">
                    前往环境预设
                </button>
            </details>
        </div>
        <template v-if="data">
            <section v-if="extensions.length" class="extensions">
                <h3>扩展编译工具</h3>
                <div
                    v-for="rule in extensions"
                    :key="rule.template"
                    class="extension"
                >
                    <div>
                        <strong>{{ toolchainLabel(rule.template) }}</strong>
                        <small>{{
                            rule.enabled
                                ? rule.constraint + " · " + rule.preset
                                : "已停用"
                        }}</small>
                    </div>
                    <span>{{
                        rule.markers
                            .map((group) => group.join(" "))
                            .join(" 或 ")
                    }}</span>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="busy || !!problem"
                        @click="edit(rule.template)"
                    >
                        调整规则
                    </button>
                </div>
            </section>
            <details open class="builtins">
                <summary>内置模板与编译镜像</summary>
                <div class="scroll">
                    <table>
                        <thead>
                            <tr>
                                <th>模板</th>
                                <th>识别标记</th>
                                <th>支持的工具</th>
                                <th>公共镜像</th>
                                <th>当前规则</th>
                                <th>操作</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr
                                v-for="{
                                    key,
                                    rule,
                                    markers,
                                    definition,
                                } in templates"
                                :key="key"
                            >
                                <th scope="row">{{ key }}</th>
                                <td data-label="识别标记">
                                    <span
                                        v-for="(group, i) in markers"
                                        :key="i"
                                        class="group"
                                    >
                                        {{ i ? "或 " : ""
                                        }}{{ group.join(" ") }}
                                    </span>
                                </td>
                                <td data-label="支持的工具">
                                    {{ definition.tools.join("、") }}
                                </td>
                                <td data-label="公共镜像">
                                    <span
                                        ><template
                                            v-for="(
                                                part, i
                                            ) in definition.repository.split(
                                                '/',
                                            )"
                                            :key="i"
                                            ><template v-if="i"
                                                >/<wbr /></template
                                            >{{ part }}</template
                                        ></span
                                    >
                                </td>
                                <td data-label="当前规则">
                                    <span v-if="!rule" class="default"
                                        >默认</span
                                    >
                                    <strong
                                        v-else-if="!rule.enabled"
                                        class="disabled"
                                        >已停用</strong
                                    >
                                    <template v-else>
                                        <strong
                                            >{{ definition.primary }}
                                            {{ rule.constraint }}</strong
                                        >
                                        <small>{{
                                            rule.preset || "自动匹配"
                                        }}</small>
                                    </template>
                                </td>
                                <td>
                                    <button
                                        type="button"
                                        class="secondary"
                                        :disabled="busy || !!problem"
                                        @click="edit(key)"
                                    >
                                        调整规则
                                    </button>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </details>
            <LanguageRuleDialog
                v-if="editing !== undefined"
                :template="editing"
                :directory="data"
                @close="close"
                @saved="saved"
                @presets="presets"
            />
        </template>
    </section>
</template>
<style scoped>
.languages {
    display: grid;
    gap: 18px;
    min-width: 0;
    overflow-wrap: anywhere;
}
.languages :is(h2, h3, p) {
    margin: 0;
}
h2 span {
    font-size: 13px;
    font-weight: 500;
    color: #536d76;
    margin-left: 6px;
}
.toolbar,
.buttons {
    display: flex;
    gap: 10px;
    align-items: center;
    flex-wrap: wrap;
}
.toolbar {
    justify-content: space-between;
}
.guide,
.notice {
    padding: 14px 16px;
    background: #f2f8f7;
    color: #225651;
    font-size: 14px;
    line-height: 1.65;
    border-radius: 8px;
}
.guide p {
    color: #385961;
}
.guide summary {
    margin-top: 5px;
    color: #076b64;
}
dl {
    display: grid;
    grid-template-columns: auto 1fr;
    gap: 8px 16px;
}
dt {
    font-weight: 650;
}
dd {
    margin: 0;
    color: #385961;
}
summary {
    cursor: pointer;
    font-weight: 650;
}
.extensions,
.builtins,
.scroll {
    min-width: 0;
}
.extension {
    display: grid;
    grid-template-columns: 1fr 1fr auto;
    align-items: center;
    gap: 10px;
    padding: 12px 0;
    border-bottom: 1px solid var(--admin-border);
}
.extension small,
.group {
    display: block;
}
.extension small,
.default {
    color: #516b76;
}
.disabled {
    color: #93430c;
}
.scroll {
    overflow: auto;
}
table {
    table-layout: fixed;
    display: table;
    margin-top: 12px;
}
th,
td {
    padding: 12px 10px;
}
thead th:nth-child(1) {
    width: 11%;
}
thead th:nth-child(2) {
    width: 27%;
}
thead th:nth-child(4) {
    width: 20%;
}
thead th:last-child {
    width: 110px;
}
tbody th {
    background: white;
    color: var(--admin-ink);
    font-weight: 650;
}
td:last-child,
thead th:last-child {
    text-align: right;
}
@media (max-width: 1060px) {
    table,
    tbody,
    tr,
    tbody th,
    td {
        display: block;
    }
    thead {
        position: absolute;
        clip-path: inset(50%);
        width: 1px;
        height: 1px;
        overflow: hidden;
    }
    tr {
        position: relative;
        padding: 12px 0;
        border-top: 1px solid var(--admin-border);
    }
    tbody th,
    td {
        padding: 5px 0;
        border: none;
    }
    tbody th {
        padding: 10px 106px 14px 0;
        font-size: 15px;
    }
    td[data-label] {
        display: grid;
        grid-template-columns: 6.2em minmax(0, 1fr);
    }
    td[data-label]::before {
        content: attr(data-label);
        color: #536d76;
        grid-row: 1 / span 9;
    }
    td:last-child {
        position: absolute;
        right: 0;
        top: 5px;
    }
}
@media (max-width: 560px) {
    .extension {
        grid-template-columns: 1fr auto;
    }
    .extension span {
        grid-area: 2/1/3/-1;
    }
    dl {
        grid-template-columns: 1fr;
        gap: 6px;
    }
}
</style>
