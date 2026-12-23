<script setup lang="ts">
import { ref, watch } from "vue";
import type { FeedAdapter, FeedProbe, FeedRule } from "../api/externalFeeds";
import { testFeed } from "../api/externalFeeds";

const props = defineProps<{
    sourceId: string;
    rule: FeedRule;
    busy: boolean;
}>();
const emit = defineEmits<{ update: [adapter: FeedAdapter | null] }>();
const current = props.rule.adapter;
const custom = ref(!!current);
const settings = ref<FeedAdapter>(
    current
        ? { ...current }
        : {
              method: "GET",
              format: "DSM",
              dsmParameters: true,
              parameters: {},
              headers: {},
              fields: {},
              rows: "",
              timeoutMillis: 2500,
              retries: 0,
          },
);
const pairs = (data: Record<string, string>) =>
    Object.entries(data).map(([key, value]) => ({ key, value }));
const params = ref(pairs(settings.value.parameters));
const headers = ref(pairs(settings.value.headers));
const groups = [
    { name: "公开参数", items: params, example: "lang" },
    { name: "公开请求头", items: headers, example: "Accept-Language" },
];
const fields = [
    "package",
    "version",
    "size",
    "link",
    "md5",
    "checksum",
    "dname",
    "maintainer",
    "distributor",
    "arch",
    "beta",
    "desc",
    "changelog",
    "thumbnail",
    "maintainer_url",
    "distributor_url",
    "download_count",
    "os_min_ver",
    "os_max_ver",
];
const examples: Record<string, string> = {
    package: "@data-id",
    version: ".version",
    link: "a@href",
    size: "@data-bytes",
    md5: "@data-md5",
};
const preview = ref<FeedProbe>();
const testing = ref(false);
const error = ref("");
let sequence = 0;
function changeFormat() {
    const item = settings.value;
    item.rows = item.format === "JSON" ? "/packages" : "";
    item.fields = {};
    if (item.format === "JSON")
        for (const name of fields) item.fields[name] = "/" + name;
}
function update() {
    sequence++;
    error.value = "";
    preview.value = undefined;
    const values = (rows: { key: string; value: string }[]) =>
        Object.fromEntries(
            rows.map(({ key, value }) => [key.trim(), value.trim()]),
        );
    emit(
        "update",
        custom.value
            ? {
                  ...settings.value,
                  parameters: values(params.value),
                  headers: values(headers.value),
                  fields: Object.fromEntries(
                      Object.entries(settings.value.fields).filter(
                          ([, value]) => value.trim(),
                      ),
                  ),
              }
            : null,
    );
}
watch([custom, settings, params, headers], update, { deep: true });
async function probe() {
    const request = ++sequence;
    testing.value = true;
    error.value = "";
    preview.value = undefined;
    try {
        const data = await testFeed(props.sourceId, props.rule);
        if (request === sequence && data) preview.value = data;
    } catch (e) {
        if (request === sequence)
            error.value =
                e instanceof Error ? e.message : "读取失败，请检查目录地址。";
    } finally {
        testing.value = false;
    }
}
</script>
<template>
    <section class="adapter">
        <details :open="custom">
            <summary>
                请求与解析规则 ·
                {{
                    custom
                        ? settings.method + " / " + settings.format
                        : "标准 DSM"
                }}
            </summary>
            <label class="check"
                ><input
                    v-model="custom"
                    type="checkbox"
                />自定义请求与字段映射</label
            >
            <template v-if="custom">
                <div class="pair">
                    <label
                        >请求方式<select v-model="settings.method">
                            <option>GET</option>
                            <option value="POST">POST 表单</option>
                        </select></label
                    >
                    <label
                        >目录格式<select
                            v-model="settings.format"
                            @change="changeFormat"
                        >
                            <option value="DSM">DSM 原始目录</option>
                            <option value="JSON">JSON 字段映射</option>
                            <option value="HTML">HTML 选择器</option>
                        </select></label
                    >
                    <label
                        >超时（毫秒）<input
                            type="number"
                            min="250"
                            max="3500"
                            v-model.number="settings.timeoutMillis"
                            required
                    /></label>
                    <label
                        >网络错误重试<select v-model.number="settings.retries">
                            <option :value="0">不重试</option>
                            <option :value="1">重试一次</option>
                        </select></label
                    >
                </div>
                <label class="check"
                    ><input
                        type="checkbox"
                        v-model="settings.dsmParameters"
                    />附加标准 DSM 机型、固件与语言参数</label
                >
                <small
                    >可使用
                    {arch}、{unique}、{firmware}、{major}、{minor}、{build}、{language}。仅限公开值，请勿填写凭证。支持
                    Accept、Accept-Language、User-Agent 等请求头。</small
                >
                <div v-for="group in groups" :key="group.name">
                    <div
                        class="row"
                        v-for="(pair, i) in group.items.value"
                        :key="i"
                    >
                        <input
                            v-model="pair.key"
                            :aria-label="group.name + '名称'"
                            maxlength="40"
                            :placeholder="group.example"
                            required
                        />
                        <input
                            v-model="pair.value"
                            :aria-label="group.name + '值'"
                            maxlength="160"
                            placeholder="值或变量"
                            required
                        />
                        <button
                            type="button"
                            class="secondary"
                            @click="group.items.value.splice(i, 1)"
                        >
                            移除
                        </button>
                    </div>
                    <button
                        type="button"
                        class="secondary"
                        :disabled="group.items.value.length >= 12"
                        @click="group.items.value.push({ key: '', value: '' })"
                    >
                        添加{{ group.name }}
                    </button>
                </div>
                <template v-if="settings.format !== 'DSM'">
                    <label
                        >{{
                            settings.format === "JSON"
                                ? "列表路径（JSON Pointer，根数组留空）"
                                : "套件行 CSS 选择器"
                        }}
                        <input
                            v-model.trim="settings.rows"
                            :required="settings.format === 'HTML'"
                            :placeholder="
                                settings.format === 'JSON'
                                    ? '/data/items'
                                    : '.package'
                            "
                        />
                    </label>
                    <small
                        >请填写 package、version、size（字节）、link 和 md5 或
                        checksum。{{
                            settings.format === "JSON"
                                ? "路径从每条记录开始，如 /info/name。"
                                : "支持标签、类、ID 和后代选择器。用 a@href 取下载链接，用 @data-id 取当前行属性。"
                        }}</small
                    >
                    <div class="pair">
                        <label v-for="name in fields" :key="name"
                            >{{ name
                            }}<input
                                v-model.trim="settings.fields[name]"
                                :placeholder="
                                    settings.format === 'JSON'
                                        ? '/' + name
                                        : examples[name] || '.' + name
                                "
                                maxlength="200"
                        /></label>
                    </div>
                </template>
            </template>
        </details>
        <button
            type="button"
            class="secondary"
            :disabled="testing || busy"
            @click="probe"
        >
            {{ testing ? "正在读取目录…" : "测试当前规则" }}
        </button>
        <small
            >只读取一次目录，不保存、不启用、不下载
            SPK。统计在优先级和名单过滤前计算。</small
        >
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <div v-if="preview" role="status" class="sample">
            <strong
                >读取 {{ preview.total }} 条 · 通过 {{ preview.accepted }} 条 ·
                {{ preview.elapsedMillis }} ms</strong
            >
            <div v-if="preview.inputFields.length">
                原始字段或选择器　{{ preview.inputFields.join("、") }}
            </div>
            <div v-for="item in preview.examples" :key="item">{{ item }}</div>
            <div v-for="(count, reason) in preview.rejected" :key="reason">
                {{ reason }} · {{ count }} 条
            </div>
        </div>
    </section>
</template>
<style scoped>
.adapter,
details[open] {
    display: grid;
    gap: 12px;
    min-width: 0;
}
.adapter {
    padding: 14px 0;
    border-block: 1px solid #d4e4e4;
}
summary {
    cursor: pointer;
    font-weight: 650;
}
.pair,
.row {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
}
.row {
    grid-template-columns: 1fr 1fr auto;
    margin-bottom: 6px;
}
.check {
    display: flex;
    align-items: center;
    gap: 7px;
}
.check input {
    width: auto;
}
label {
    display: grid;
    gap: 4px;
    min-width: 0;
}
input,
select {
    min-width: 0;
    width: 100%;
}
button {
    justify-self: start;
}
small {
    line-height: 1.6;
    color: #486571;
}
.sample {
    padding: 12px;
    background: #edf7f4;
    border-radius: 8px;
    overflow-wrap: anywhere;
    line-height: 1.7;
}
@media (max-width: 580px) {
    .pair,
    .row {
        grid-template-columns: 1fr;
    }
}
</style>
