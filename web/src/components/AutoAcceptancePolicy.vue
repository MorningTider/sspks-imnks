<script setup lang="ts">
import { computed, ref } from "vue";
import type {
    AcceptancePolicy,
    AcceptanceModule,
    AcceptanceScenario,
    AcceptanceService,
} from "../types/autoAcceptance";
import {
    moduleLabels,
    serviceLabels,
    parsePolicy,
    phaseLabels,
} from "../utils/autoAcceptance";

const props = defineProps<{ providers: string[]; shared?: boolean }>();
const model = defineModel<string>({ required: true });
const raw = ref(false);
const draft = computed(() => {
    try {
        return parsePolicy(model.value);
    } catch {
        return null;
    }
});
function update(changes: Partial<AcceptancePolicy>) {
    model.value = JSON.stringify({ ...draft.value, ...changes }, null, 2);
}
function chooseEditor(advanced: boolean) {
    raw.value = advanced;
}
function text(event: Event) {
    return (event.target as HTMLInputElement).value.trim();
}
function checked(event: Event) {
    return (event.target as HTMLInputElement).checked;
}
function toggleMode(event: Event) {
    update({ mode: checked(event) ? "REQUIRED" : "AUTO" });
}
function toggleBaseline(event: Event) {
    update({ requireBaseline: checked(event) });
}
function toggleModule(key: AcceptanceModule) {
    const names = new Set(draft.value?.required);
    if (!names.delete(key)) names.add(key);
    update({ required: names.size ? [...names] : undefined });
}
function setNumber(field: "port" | "startupSeconds" | "retries", event: Event) {
    update({ [field]: text(event) ? Number(text(event)) : undefined });
}
function setPath(event: Event) {
    update({ healthPath: text(event) || undefined });
}
type ListField = "entrypoint" | "dataPaths" | "sqlitePaths";
// Keep blank lines while typing without persisting them as arguments.
const editingLines = ref<Partial<Record<ListField, string>>>({});
function setLines(field: ListField, event: Event) {
    editingLines.value[field] = (event.target as HTMLTextAreaElement).value;
    const values = text(event)
        .split(/\r?\n/)
        .map((line) => line.trim())
        .filter(Boolean);
    update({ [field]: values.length ? values : undefined });
}
function finishLines(field: ListField) {
    delete editingLines.value[field];
}
function toggleAi(event: Event) {
    const ai = checked(event);
    update({ ai, aiProvider: ai ? props.providers[0] : undefined });
}
function chooseProvider(event: Event) {
    update({ aiProvider: text(event) });
}
function addService() {
    const list = draft.value?.services || [];
    const kind = (Object.keys(serviceLabels) as AcceptanceService[]).find(
        (key) => !list.some((service) => service.kind === key),
    );
    if (kind) update({ services: [...list, { kind, version: "" }] });
}
function changeService(index: number, field: "kind" | "version", event: Event) {
    update({
        services: draft.value?.services?.map((service, i) =>
            index === i ? { ...service, [field]: text(event) } : service,
        ),
    });
}
function removeService(index: number) {
    const services = draft.value?.services?.filter((_, i) => i !== index);
    update({ services: services?.length ? services : undefined });
}
function addScenario() {
    const checks = draft.value?.checks || [];
    let number = checks.length + 1;
    while (checks.some((item) => item.id === "check" + number)) number++;
    update({
        checks: [
            ...checks,
            {
                id: "check" + number,
                phase: "VERIFY",
                method: "GET",
                path: "/",
                status: 200,
            },
        ],
    });
}
function changeScenario(
    index: number,
    field: keyof AcceptanceScenario,
    event: Event,
) {
    update({
        checks: draft.value?.checks?.map((item, i) =>
            index === i
                ? {
                      ...item,
                      [field]:
                          field === "status"
                              ? Number(text(event))
                              : text(event) ||
                                (field === "media" ? undefined : ""),
                  }
                : item,
        ),
    });
}
function removeScenario(index: number) {
    const checks = draft.value?.checks?.filter((_, i) => i !== index);
    update({ checks: checks?.length ? checks : undefined });
}
const example = JSON.stringify(
    {
        checks: [
            {
                id: "create",
                phase: "SEED",
                method: "POST",
                path: "/api/items",
                body: { name: "{{sample}}" },
                status: 201,
                capture: { item: "data.id" },
            },
            {
                id: "read",
                phase: "VERIFY",
                method: "GET",
                path: "/api/items/{{item}}",
                status: 200,
                expect: { "data.name": "{{sample}}" },
            },
        ],
    },
    null,
    2,
);
</script>

<template>
    <div class="settings">
        <div class="row-actions editors" aria-label="策略编辑方式">
            <button
                type="button"
                class="secondary"
                :aria-pressed="!raw"
                :disabled="!draft"
                @click="chooseEditor(false)"
            >
                常用设置
            </button>
            <button
                type="button"
                class="secondary"
                :aria-pressed="raw"
                @click="chooseEditor(true)"
            >
                高级 JSON
            </button>
        </div>
        <p v-if="draft?.modules?.length" class="summary">
            组合来源（固定版本）<span
                v-for="module in draft.modules"
                :key="module.id"
                :title="module.id"
                >{{ module.id.slice(0, 8) }} · 修订
                {{ module.revision }}　</span
            >。保留原检查，其他参数可补充。
        </p>
        <p class="summary">
            只使用合成测试数据。请勿填写真实账号、口令、密钥或业务数据。
        </p>
        <template v-if="raw || !draft">
            <label class="field">
                验收策略 JSON
                <textarea
                    v-model="model"
                    class="code"
                    rows="16"
                    spellcheck="false"
                ></textarea>
            </label>
            <details>
                <summary>多阶段接口场景示例</summary>
                <p>
                    将示例中的路由、字段和期望状态码替换为项目接口。capture
                    保存响应字段，expect 验证字段值。<code
                        v-text="'{{sample}}'"
                    ></code>
                    和
                    <code v-text="'{{password}}'"></code>
                    是每次验收生成的临时值。
                </p>
                <pre>{{ example }}</pre>
            </details>
        </template>
        <template v-else>
            <div class="options">
                <label class="check"
                    ><input
                        type="checkbox"
                        :checked="draft.mode === 'REQUIRED'"
                        @change="toggleMode"
                    />必须启动并重启应用</label
                >
                <label class="check"
                    ><input
                        type="checkbox"
                        :checked="draft.requireBaseline"
                        @change="toggleBaseline"
                    />必须有旧版可升级</label
                >
            </div>
            <p>
                默认允许缺少启动条件的包只做静态检查。没有同架构的已发布旧版时，升级验证使用同版重放。
            </p>
            <p>
                检查失败或必测项未通过会阻止后续发布。非必测项未覆盖时，流水线仍可继续。指定端口、健康路径、数据路径、依赖服务或接口检查时，相应检查也必须通过。
            </p>
            <fieldset class="requirements">
                <legend>必测项</legend>
                <p>
                    全新安装会在独立容器中检查候选包安装脚本和首次启停。选择卸载会先执行全新安装，再检查卸载脚本。缺少脚本会标为未覆盖并阻止发布。两项演练都不会操作
                    NAS。
                </p>
                <p>
                    选择“业务样本写入与读回”后，旧版需在请求体中写入
                    <code v-pre>{{
                        sample
                    }}</code>，升级、重启或恢复后至少有一次响应字段断言要比对这个样本。
                </p>
                <label
                    v-for="(label, key) in moduleLabels"
                    :key="key"
                    class="check"
                >
                    <input
                        type="checkbox"
                        :checked="draft.required?.includes(key)"
                        @change="toggleModule(key)"
                    />{{ label }}
                </label>
            </fieldset>
            <details>
                <summary>运行环境与持久化</summary>
                <div class="grid">
                    <label class="field"
                        >应用端口<input
                            type="number"
                            min="1"
                            max="65535"
                            :value="draft.port"
                            placeholder="自动识别"
                            @input="setNumber('port', $event)"
                    /></label>
                    <label class="field"
                        >健康检查路径<input
                            :value="draft.healthPath"
                            placeholder="例如 /health"
                            @input="setPath"
                    /></label>
                    <label class="field"
                        >启动等待时间（秒）<input
                            type="number"
                            min="5"
                            max="120"
                            :value="draft.startupSeconds"
                            placeholder="默认 30"
                            @input="setNumber('startupSeconds', $event)"
                    /></label>
                    <label class="field"
                        >临时故障重试次数<input
                            type="number"
                            min="0"
                            max="2"
                            :value="draft.retries"
                            placeholder="默认 1"
                            @input="setNumber('retries', $event)"
                    /></label>
                    <label class="field"
                        >持久化路径（每行一个）<textarea
                            rows="2"
                            placeholder="config"
                            :value="
                                editingLines.dataPaths ??
                                draft.dataPaths?.join('\n')
                            "
                            @input="setLines('dataPaths', $event)"
                            @blur="finishLines('dataPaths')"
                        ></textarea>
                    </label>
                    <label class="field"
                        >SQLite 路径（每行一个）<textarea
                            rows="2"
                            placeholder="data/main.db"
                            :value="
                                editingLines.sqlitePaths ??
                                draft.sqlitePaths?.join('\n')
                            "
                            @input="setLines('sqlitePaths', $event)"
                            @blur="finishLines('sqlitePaths')"
                        ></textarea>
                    </label>
                </div>
                <label class="field"
                    >启动程序和参数（每行一项）
                    <textarea
                        rows="3"
                        :placeholder="'bin/server\n--data\n{{data}}'"
                        :value="
                            editingLines.entrypoint ??
                            draft.entrypoint?.join('\n')
                        "
                        @input="setLines('entrypoint', $event)"
                        @blur="finishLines('entrypoint')"
                    ></textarea>
                </label>
                <p>
                    首行填写包内程序的相对路径。参数可用
                    <code v-text="'{{data}}'"></code>
                    引用临时数据目录，留空使用自动识别结果。
                </p>
                <div
                    v-for="(service, index) in draft.services"
                    :key="index"
                    class="service"
                >
                    <label class="field"
                        >依赖服务<select
                            :value="service.kind"
                            @change="changeService(index, 'kind', $event)"
                        >
                            <option
                                v-for="(label, kind) in serviceLabels"
                                :key="kind"
                                :value="kind"
                                :disabled="
                                    draft.services?.some(
                                        (item, i) =>
                                            i !== index && item.kind === kind,
                                    )
                                "
                            >
                                {{ label }}
                            </option>
                        </select></label
                    >
                    <label class="field"
                        >版本<input
                            :value="service.version"
                            @input="changeService(index, 'version', $event)"
                    /></label>
                    <button
                        type="button"
                        class="secondary"
                        @click="removeService(index)"
                    >
                        移除
                    </button>
                </div>
                <button
                    type="button"
                    class="secondary"
                    :disabled="
                        draft.services?.length ===
                        Object.keys(serviceLabels).length
                    "
                    @click="addService"
                >
                    添加依赖服务
                </button>
                <p v-if="draft.services?.length">
                    隔离验收会创建临时服务。PostgreSQL 和 MySQL
                    会验证备份与恢复。恢复阶段会重置 Redis 和
                    RabbitMQ，缓存与队列的持久化不在本次验证范围内。
                </p>
            </details>
            <details>
                <summary>
                    业务场景<template v-if="!shared">与 AI</template> ·
                    {{ draft.checks?.length || 0 }} 个接口检查
                </summary>
                <template v-if="!shared">
                    <label class="check">
                        <input
                            type="checkbox"
                            :checked="draft.ai"
                            :disabled="!draft.ai && !providers.length"
                            @change="toggleAi"
                        />
                        使用 AI 生成业务场景
                    </label>
                    <label v-if="draft.ai" class="field"
                        >已启用的模型服务
                        <select
                            :value="draft.aiProvider"
                            @change="chooseProvider"
                        >
                            <option
                                v-if="
                                    draft.aiProvider &&
                                    !providers.includes(draft.aiProvider)
                                "
                                :value="draft.aiProvider"
                                disabled
                            >
                                当前服务已停用
                            </option>
                            <option
                                v-for="name in providers"
                                :key="name"
                                :value="name"
                            >
                                {{ name }}
                            </option>
                        </select>
                    </label>
                    <p v-if="!providers.length">
                        暂无可用模型服务，仍可自动分析和手动配置接口检查。
                    </p>
                    <p v-else>
                        正式验收时可按项目特征生成场景，特征未变时复用。预览不会调用模型。
                    </p>
                </template>
                <div
                    v-for="(item, index) in draft.checks"
                    :key="index"
                    class="scenario"
                >
                    <label class="field"
                        >场景 ID<input
                            :value="item.id"
                            @input="changeScenario(index, 'id', $event)"
                    /></label>
                    <label class="field"
                        >阶段<select
                            :value="item.phase"
                            @input="changeScenario(index, 'phase', $event)"
                        >
                            <option
                                v-for="(label, value) in phaseLabels"
                                :key="value"
                                :value="value"
                            >
                                {{ label }}
                            </option>
                        </select></label
                    >
                    <label class="field"
                        >方法<select
                            :value="item.method || 'GET'"
                            @input="changeScenario(index, 'method', $event)"
                        >
                            <option
                                v-for="method in [
                                    'GET',
                                    'POST',
                                    'PUT',
                                    'PATCH',
                                    'DELETE',
                                ]"
                                :key="method"
                            >
                                {{ method }}
                            </option>
                        </select></label
                    >
                    <label class="field"
                        >接口路径<input
                            :value="item.path"
                            @input="changeScenario(index, 'path', $event)"
                    /></label>
                    <label class="field"
                        >响应校验<select
                            :value="item.media || ''"
                            @change="changeScenario(index, 'media', $event)"
                        >
                            <option value="">状态码或 JSON</option>
                            <option
                                v-for="format in ['png', 'jpeg', 'mp4', 'wav']"
                                :key="format"
                                :value="format"
                            >
                                {{ format.toUpperCase() }} 文件头
                            </option>
                        </select></label
                    >
                    <label class="field"
                        >预期状态码<input
                            type="number"
                            min="200"
                            max="599"
                            :value="item.status"
                            placeholder="200"
                            @input="changeScenario(index, 'status', $event)"
                    /></label>
                    <button
                        type="button"
                        class="secondary"
                        @click="removeScenario(index)"
                    >
                        移除
                    </button>
                </div>
                <p>可在高级 JSON 中配置请求体、请求头、响应取值和断言。</p>
                <button
                    type="button"
                    class="secondary"
                    :disabled="(draft.checks?.length || 0) >= 32"
                    @click="addScenario"
                >
                    添加接口检查
                </button>
            </details>
        </template>
    </div>
</template>

<style scoped>
.settings {
    font-size: 14px;
}
.editors button[aria-pressed="true"] {
    color: #075c57;
    background: #def2ef;
    border-color: #459d94;
}
.settings p {
    margin: 6px 0 12px;
    color: #4a6473;
}
.settings .summary {
    margin-block: 12px;
}
.options,
.requirements {
    display: flex;
    gap: 12px 24px;
    flex-wrap: wrap;
}
.requirements {
    min-width: 0;
    border: 1px solid var(--admin-border);
    border-radius: 8px;
    padding: 12px 16px;
    margin: 0;
}
.check {
    display: flex;
    align-items: center;
    gap: 6px;
}
.check input {
    margin: 0;
}
.grid,
.service,
.scenario {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(min(210px, 100%), 1fr));
    gap: 12px;
    align-items: end;
    margin: 12px 0;
}
.service,
.scenario {
    grid-template-columns: repeat(auto-fit, minmax(min(130px, 100%), 1fr));
    padding: 12px;
    border-radius: 8px;
    background: #f3f8f8;
}
.field {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
    gap: 5px;
    min-width: 0;
}
.check + .field {
    margin-top: 10px;
}
details {
    border-top: 1px solid var(--admin-border);
    padding-top: 12px;
    margin-top: 16px;
}
summary {
    color: var(--admin-accent);
    font-weight: 650;
    cursor: pointer;
}
details[open] summary {
    margin-bottom: 12px;
}
.settings textarea.code,
pre {
    font:
        13px/1.6 ui-monospace,
        monospace;
}
pre {
    padding: 12px;
    background: #f5f9fa;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
}
</style>
