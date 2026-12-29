<script setup lang="ts">
import { ref, computed, onMounted } from "vue";
import {
    readLanguages,
    saveLanguages,
    type LanguageDirectory,
    type LanguageRule,
} from "../api/languageRules";
import { confirmAdmin } from "../utils/adminConfirmation";
const emit = defineEmits<{ saved: [] }>();
const data = ref<LanguageDirectory>();
type DraftRule = Omit<LanguageRule, "markers"> & { files: string };
const draft = ref<DraftRule[]>([]);
const rules = computed<LanguageRule[]>(() =>
    draft.value.map(({ files, ...rule }) => ({
        ...rule,
        markers: files
            .split(/\r?\n/)
            .map((line) => line.trim())
            .filter(Boolean)
            .map((line) => line.split(/\s+/)),
    })),
);
const busy = ref(false),
    problem = ref(""),
    notice = ref("");
const baseline = ref("[]");
const dirty = computed(() => JSON.stringify(rules.value) !== baseline.value);
const byKey = computed(
    () => new Map(draft.value.map((rule) => [rule.template, rule])),
);
const tool = ref(""),
    probe = ref("long");
function edit(template: string) {
    if (byKey.value.has(template)) return;
    draft.value.push({
        template,
        enabled: true,
        files: "",
        constraint: "*",
        preset: "",
    });
}
function add() {
    const name = tool.value.trim();
    if (
        !/^[a-z][a-z0-9_-]{0,24}$/.test(name) ||
        ["sha256", "sha512", "native512"].includes(name)
    ) {
        problem.value =
            "请输入容器中的可执行文件名，以小写字母开头，最多 25 个字符。";
        return;
    }
    problem.value = "";
    edit("custom:" + name + ":" + probe.value);
    tool.value = "";
}
function display(groups: string[][]) {
    return groups.map((group) => group.join(" ")).join("\n");
}
async function sync(save = false) {
    if (busy.value) return;
    if (
        !save &&
        dirty.value &&
        !(await confirmAdmin({
            title: "放弃未保存的语言规则？",
            message: "将重新读取生效版本。",
            confirmLabel: "重新加载",
        }))
    )
        return;
    busy.value = true;
    problem.value = notice.value = "";
    try {
        const result =
            save && data.value
                ? await saveLanguages(data.value.revision, rules.value)
                : await readLanguages();
        if (!result) throw new Error("未取得语言规则。");
        data.value = result;
        draft.value = result.rules.map(({ markers, ...rule }) => ({
            ...rule,
            files: display(markers),
        }));
        baseline.value = JSON.stringify(rules.value);
        if (save) {
            notice.value =
                "已保存修订 " +
                result.revision +
                "。重新分析上游项目时使用新规则，已审批构建保留原版本锁。";
            emit("saved");
        }
    } catch (error) {
        problem.value =
            error instanceof Error ? error.message : "读取或保存语言规则失败。";
    } finally {
        busy.value = false;
    }
}
onMounted(() => sync());
</script>
<template>
    <section class="card languages">
        <header>
            <h2>语言与工具规则 · 修订 {{ data?.revision ?? "—" }}</h2>
            <button
                type="button"
                class="secondary"
                :disabled="busy"
                @click="sync()"
            >
                重新加载
            </button>
        </header>
        <p v-if="problem" role="alert" class="error">{{ problem }}</p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <fieldset v-if="data" :disabled="busy">
            <p>
                平台根据同一目录的文件识别模板，再合并项目声明和平台版本要求。指定预设后只匹配该预设。修改后需重新分析项目。
            </p>
            <details>
                <summary>内置模板与编译镜像</summary>
                <div class="scroll">
                    <table>
                        <thead>
                            <tr>
                                <th>模板</th>
                                <th>默认标记</th>
                                <th>工具</th>
                                <th>公共镜像</th>
                                <th>规则</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="(row, key) in data.defaults" :key="key">
                                <th>{{ key }}</th>
                                <td>
                                    {{
                                        display(row.markers).replaceAll(
                                            "\n",
                                            " 或 ",
                                        )
                                    }}
                                </td>
                                <td>{{ row.tools.join("、") }}</td>
                                <td>{{ row.repository }}</td>
                                <td>
                                    <button
                                        type="button"
                                        class="secondary"
                                        :disabled="byKey.has(String(key))"
                                        @click="edit(String(key))"
                                    >
                                        {{
                                            byKey.has(String(key))
                                                ? "已添加"
                                                : "调整规则"
                                        }}
                                    </button>
                                </td>
                            </tr>
                        </tbody>
                    </table>
                </div>
            </details>
            <h3>新增编译工具</h3>
            <p>
                先在「环境预设」中登记已固定摘要的 shell
                镜像、平台与工具版本，镜像需已在 Worker
                就绪。扩展工具在隔离容器内探测，版本不符时停止构建。若只返回主版本，输出应为单行，例如
                21 或 compiler 21，请将 compiler 换成登记的工具名。
            </p>
            <div class="row">
                <label
                    >工具可执行文件<input
                        v-model="tool"
                        placeholder="如 crystal"
                        maxlength="25"
                /></label>
                <label
                    >探测参数<select v-model="probe">
                        <option value="long">--version</option>
                        <option value="short">-version</option>
                        <option value="version">version</option>
                    </select></label
                >
                <button
                    type="button"
                    class="secondary"
                    :disabled="!tool.trim()"
                    @click="add"
                >
                    添加工具
                </button>
            </div>
            <p v-if="draft.length">
                标记文件每行一组，同一行用空格分隔的文件需同时存在。支持
                *.扩展名。内置模板留空沿用默认标记。
            </p>
            <article v-for="(rule, i) in draft" :key="rule.template">
                <header>
                    <strong>{{ rule.template }}</strong><label class="toggle"
                        ><input
                            v-model="rule.enabled"
                            type="checkbox"
                        />启用</label
                    >
                    <button
                        type="button"
                        class="secondary"
                        @click="draft.splice(i, 1)"
                    >
                        {{
                            data.defaults[rule.template]
                                ? "恢复默认"
                                : "移除规则"
                        }}
                    </button>
                </header>
                <div class="row">
                    <label
                        >标记文件<textarea
                            v-model="rule.files"
                            rows="2"
                            :placeholder="
                                display(
                                    data.defaults[rule.template]?.markers ?? [],
                                )
                            "
                        ></textarea>
                    </label>
                    <label
                        >{{
                            data.defaults[rule.template]?.primary ??
                            rule.template.split(":")[1]
                        }}
                        版本要求<input
                            v-model.trim="rule.constraint"
                            maxlength="120"
                            placeholder="*"
                    /></label>
                    <label
                        >编译镜像预设<select v-model="rule.preset">
                            <option value="">
                                {{
                                    data.defaults[rule.template]
                                        ? "自动匹配"
                                        : "请选择固定预设"
                                }}
                            </option>
                            <option
                                v-if="
                                    rule.preset &&
                                    !data.presets.includes(rule.preset)
                                "
                                :value="rule.preset"
                            >
                                {{ rule.preset }}（不可用）
                            </option>
                            <option
                                v-for="item in data.presets"
                                :key="item"
                                :value="item"
                            >
                                {{ item }}
                            </option>
                        </select></label
                    >
                </div>
            </article>
            <div>
                <button type="button" :disabled="!dirty" @click="sync(true)">
                    保存语言规则
                </button>
            </div>
        </fieldset>
    </section>
</template>
<style scoped>
.languages,
fieldset,
article,
label {
    display: grid;
    gap: 12px;
    min-width: 0;
    overflow-wrap: anywhere;
}
fieldset {
    border: 0;
    padding: 0;
    margin: 0;
}
header,
.toggle {
    display: flex;
    gap: 10px;
    align-items: center;
    flex-wrap: wrap;
    justify-content: space-between;
}
.toggle input {
    width: auto;
}
.row {
    display: grid;
    gap: 12px;
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 210px), 1fr));
    align-items: end;
}
article {
    padding-top: 14px;
    border-top: 1px solid #d3dfdf;
}
.languages :is(h2, h3, p) {
    margin: 0;
}
textarea,
input,
select {
    width: 100%;
    min-width: 0;
}
.scroll {
    overflow: auto;
}
table {
    min-width: 680px;
    width: 100%;
    text-align: left;
}
summary {
    cursor: pointer;
    font-weight: 700;
}
</style>
