<script setup lang="ts">
import type { OnboardingRule } from "../api/upstreamWorkflow";

const props = defineProps<{
    hasPorts: boolean;
    workDirectory: string;
    disabled: boolean;
}>();
const rule = defineModel<OnboardingRule | null | undefined>();
let previous: OnboardingRule | undefined;

function toggleRule(event: Event) {
    if (!(event.target as HTMLInputElement).checked) {
        previous = rule.value ?? undefined;
        rule.value = null;
    } else if (!props.hasPorts) {
        rule.value = previous ?? {
            architecture: "x86_64",
            matchFiles: [""],
            artifactPath: "",
            startCommand: "",
            dataDirectory: "data",
        };
    }
}

function addFile() {
    if (rule.value && rule.value.matchFiles.length < 4)
        rule.value.matchFiles.push("");
}

function removeFile(index: number) {
    if (rule.value && rule.value.matchFiles.length > 1)
        rule.value.matchFiles.splice(index, 1);
}

function setPort(event: Event) {
    const input = event.target as HTMLInputElement;
    if (rule.value) rule.value.port = input.value ? input.valueAsNumber : null;
}

const pathPart =
    "(?! |(?:[.]{1,2}|[.][Gg][Ii][Tt])(?:/|$))[a-zA-Z0-9_.@+ \\-]*[a-zA-Z0-9_.@+\\-]";
const relativePath = `${pathPart}(?:/${pathPart})*`;
const pathHint = "使用相对路径，各段不能有首尾空格，也不能是 .、.. 或 .git";
</script>

<template>
    <fieldset class="onboarding" :disabled="disabled">
        <legend>Git 自动接入</legend>
        <label class="toggle">
            <input
                type="checkbox"
                :checked="!!rule"
                :disabled="hasPorts && !rule"
                @change="toggleRule"
            />
            将此节点作为原生构建建议
        </label>
        <p v-if="hasPorts">先移除所有值端口和文件交接，再启用接入规则。</p>
        <p v-else>
            目标架构一致且所有文件都存在时，平台会推荐此脚本。管理员确认并保存到流水线修订后，脚本才会随流水线运行。更改或删除规则不会改写已保存的修订。
        </p>
        <template v-if="rule">
            <div class="columns">
                <label>
                    目标架构
                    <select v-model="rule.architecture">
                        <option value="x86_64">x86_64 · linux/amd64</option>
                        <option value="armv8">armv8 · linux/arm64</option>
                    </select>
                </label>
                <label>
                    归档产物路径
                    <input
                        v-model.trim="rule.artifactPath"
                        maxlength="512"
                        required
                        :pattern="relativePath"
                        :title="pathHint"
                        placeholder="dist"
                    />
                </label>
            </div>
            <p>
                产物和匹配文件都相对脚本工作目录
                <code>{{ workDirectory || "." }}</code> 填写。可指定 1 至 4
                个普通文件。
            </p>
            <div
                v-for="(_, index) in rule.matchFiles"
                :key="index"
                class="file"
            >
                <label>
                    匹配文件 {{ index + 1 }}
                    <input
                        v-model.trim="rule.matchFiles[index]"
                        required
                        maxlength="512"
                        :pattern="relativePath"
                        :title="pathHint"
                        placeholder="例如 scripts/build.sh"
                    />
                </label>
                <button
                    v-if="rule.matchFiles.length > 1"
                    class="secondary"
                    type="button"
                    :aria-label="'移除匹配文件 ' + (index + 1)"
                    @click="removeFile(index)"
                >
                    移除
                </button>
            </div>
            <button
                v-if="rule.matchFiles.length < 4"
                class="secondary add"
                type="button"
                @click="addFile"
            >
                添加匹配文件
            </button>
            <label>
                前台启动命令
                <input
                    v-model.trim="rule.startCommand"
                    required
                    pattern="(?! *(?:exec +)*exec *$).*\S.*"
                    title="请输入在前台运行的可执行命令"
                    maxlength="2048"
                    placeholder="例如 ./dist/server"
                />
            </label>
            <p>
                从套件根目录启动。归档目录 dist 时用
                <code>./dist/server</code>，归档单个文件 build/server 时用
                <code>./server</code>。
            </p>
            <div class="columns">
                <label>
                    持久化子目录（SPK_DATA_DIR）
                    <input
                        v-model.trim="rule.dataDirectory"
                        maxlength="240"
                        pattern="[A-Za-z0-9_][A-Za-z0-9_.\-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.\-]*)*"
                        title="填写相对路径，例如 data 或 app/config"
                        placeholder="默认 data"
                    />
                </label>
                <label>
                    服务端口（可选）
                    <input
                        type="number"
                        :value="rule.port"
                        min="1"
                        max="65535"
                        placeholder="1 至 65535"
                        @input="setPort"
                    />
                </label>
            </div>
            <label>
                就绪检查命令（可选）
                <input
                    v-model.trim="rule.readyCommand"
                    maxlength="2048"
                    placeholder="服务可用时返回退出码 0"
                />
            </label>
            <label>
                依赖归档 SHA-256（可选）
                <input
                    v-model.trim="rule.dependencyArchiveSha256"
                    maxlength="64"
                    pattern="[a-f0-9]{64}"
                    title="填写 64 位小写十六进制摘要"
                    placeholder="填写 64 位小写摘要，无需 sha256: 前缀"
                />
            </label>
        </template>
    </fieldset>
</template>

<style scoped>
.onboarding,
.columns,
.file,
.onboarding label {
    display: grid;
    min-width: 0;
    gap: 8px;
}
.onboarding {
    margin: 0;
    padding: 12px;
    border: 1px solid #c9dada;
    border-radius: 8px;
    gap: 12px;
    font-size: 0.86rem;
}
.onboarding .toggle {
    display: flex;
    align-items: center;
}
.columns {
    grid-template-columns: repeat(auto-fit, minmax(min(100%, 16rem), 1fr));
}
.file {
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: end;
}
.add {
    justify-self: start;
}
.onboarding p {
    margin: 0;
    color: #526973;
    line-height: 1.55;
    overflow-wrap: anywhere;
}
</style>
