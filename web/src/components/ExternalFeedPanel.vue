<script setup lang="ts">
import { computed, ref, watch } from "vue";
import InventoryTargetPicker from "./InventoryTargetPicker.vue";
import type { InventoryProfile, TargetProfile } from "../utils/targetProfile";
import { modelArchitecture } from "../utils/dsmTarget";
import {
    readFeed,
    saveFeed,
    previewFeeds,
    type FeedRule,
    type FeedPreview,
} from "../api/externalFeeds";
import type { ExternalSourceConfiguration } from "../api/externalSources";
import FeedAdapterFields from "./FeedAdapterFields.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import AdminPagination from "./AdminPagination.vue";

const props = defineProps<{ target?: TargetProfile }>();
const emit = defineEmits<{ saved: [message: string] }>();
const open = ref(false);
const source = ref<ExternalSourceConfiguration>();
const busy = ref(false);
const error = ref("");
const rule = ref<FeedRule>();
const allow = ref("");
const deny = ref("");
const firmware = ref("");
const unique = ref("");
const preview = ref<FeedPreview>();
const query = ref("");
const page = ref(1);
const pageSize = 20;
const label = { LIVE: "实时", FALLBACK: "备用目录", FAILED: "读取失败" };
const matches = computed(() => {
    const keyword = query.value.trim().toLowerCase();
    return (
        preview.value?.entries.filter((entry) =>
            [
                entry.packageId,
                entry.version,
                entry.name,
                entry.byline,
                entry.sourceName,
            ].some((value) => value.toLowerCase().includes(keyword)),
        ) ?? []
    );
});
const rows = computed(() =>
    matches.value.slice((page.value - 1) * pageSize, page.value * pageSize),
);
watch(query, () => {
    page.value = 1;
});
function ids(value: string) {
    return [...new Set(value.split(/[\s,，]+/).filter(Boolean))];
}
async function run(action: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await action();
    } catch (e) {
        error.value = e instanceof Error ? e.message : "操作失败，请重试。";
    } finally {
        busy.value = false;
    }
}
function configure(item: ExternalSourceConfiguration) {
    source.value = item;
    rule.value = undefined;
    open.value = true;
    return run(async () => {
        const data = await readFeed(item.id);
        if (!data) throw new Error("无法读取聚合设置。");
        allow.value = data.allowIds.join("\n");
        deny.value = data.denyIds.join("\n");
        rule.value = data;
    });
}
function save() {
    return run(async () => {
        const current = source.value;
        const form = rule.value;
        if (!current || !form) return;
        const saved = await saveFeed(current.id, {
            ...form,
            allowIds: ids(allow.value),
            denyIds: ids(deny.value),
        });
        if (!saved) throw new Error("聚合设置保存失败。");
        open.value = false;
        emit(
            "saved",
            current.name +
                (saved.enabled ? " 已加入实时聚合。" : " 已退出实时聚合。"),
        );
    });
}
function clearPreview() {
    preview.value = undefined;
    error.value = "";
}
function refresh() {
    preview.value = undefined;
    page.value = 1;
    return run(async () => {
        if (!modelArchitecture(unique.value))
            throw new Error(
                "请填写完整的群晖机型标识，如 synology_r1000_923+。",
            );
        const result = await previewFeeds(
            firmware.value.trim(),
            unique.value.trim(),
        );
        if (!result) throw new Error("没有收到预览结果。");
        preview.value = result;
    });
}
function fillTarget(profile: InventoryProfile) {
    unique.value = profile.model;
    firmware.value = profile.firmware;
    clearPreview();
}
function showPreview(initial: string, model = "") {
    source.value = undefined;
    const profiles = props.target?.profiles;
    const only = profiles?.length === 1 ? profiles[0] : undefined;
    unique.value = only?.model ?? model;
    firmware.value = only?.firmware ?? initial;
    query.value = "";
    open.value = true;
    preview.value = undefined;
    error.value = "";
}
defineExpose({ configure, showPreview });
</script>

<template>
    <AdminFormDialog
        v-model="open"
        :title="source ? '实时聚合 · ' + source.name : '预览第三方聚合目录'"
        :busy="busy"
        :wide="!source"
    >
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <template v-if="source">
            <p v-if="busy && !rule" role="status">正在读取聚合设置…</p>
            <form v-if="rule" class="feed-form" @submit.prevent="save">
                <div class="summary">
                    <label class="toggle"
                        ><input
                            type="checkbox"
                            v-model="rule.enabled"
                        />加入群晖套件源 · DSM {{ source.firmware }}</label
                    >
                    <p>
                        群晖刷新时实时读取目录，安装和更新直接从第三方下载。沿用原套件信息，来源仅在工作台显示。
                    </p>
                </div>
                <FeedAdapterFields
                    :source-id="source.id"
                    :rule="rule"
                    :busy="busy"
                    @update="rule.adapter = $event"
                />
                <template v-if="rule.enabled">
                    <label
                        >来源优先级
                        <input
                            type="number"
                            min="1"
                            max="999"
                            step="1"
                            required
                            v-model.number="rule.priority"
                        />
                        <small
                            >平台管理的套件优先。第三方的数字越小越优先，同级取较高版本。</small
                        >
                    </label>
                    <div class="filters">
                        <label
                            >允许的套件 ID<textarea
                                v-model="allow"
                                rows="4"
                                placeholder="留空允许全部"
                            ></textarea>
                        </label>
                        <label
                            >排除的套件 ID<textarea
                                v-model="deny"
                                rows="4"
                                placeholder="优先排除这些套件"
                            ></textarea>
                        </label>
                    </div>
                    <small
                        >每行一个 ID，也可用逗号分隔。匹配时忽略大小写。</small
                    >
                    <label class="toggle"
                        ><input
                            type="checkbox"
                            v-model="rule.fallback"
                        />超时或临时故障时沿用 24
                        小时内的最近一次成功结果</label
                    >
                    <label class="toggle"
                        ><input
                            type="checkbox"
                            required
                            v-model="rule.confirmed"
                        />我确认这个源的目录与直连下载地址可公开提供给套件源用户</label
                    >
                </template>
                <div class="row-actions">
                    <button type="submit" :disabled="busy">
                        {{ busy ? "保存中…" : "保存聚合设置" }}
                    </button>
                </div>
            </form>
        </template>
        <template v-else>
            <p>
                点击「实时查询」会把所填的机型和固件发送给已启用的第三方目录。
            </p>
            <form class="admin-list-filters" @submit.prevent="refresh">
                <InventoryTargetPicker
                    v-if="!busy"
                    :profiles="target?.profiles"
                    @select="fillTarget"
                />
                <label
                    >群晖机型标识<input
                        v-model.trim="unique"
                        @input="clearPreview"
                        required
                        :disabled="busy"
                        maxlength="114"
                        placeholder="synology_r1000_923+"
                /></label>
                <label
                    >目标 DSM 版本
                    <input
                        v-model.trim="firmware"
                        :disabled="busy"
                        required
                        pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                        placeholder="例如 7.4-90080"
                        @input="clearPreview"
                    />
                </label>
                <button type="submit" :disabled="busy">实时查询</button>
            </form>
            <p v-if="busy" role="status">正在并行读取已启用的第三方目录…</p>
            <p v-else-if="preview && !preview.sources.length" class="empty">
                没有为该 DSM 版本启用实时聚合的套件源。
            </p>
            <template v-else-if="preview">
                <div class="config-table">
                    <table>
                        <thead>
                            <tr>
                                <th>第三方来源</th>
                                <th>优先级</th>
                                <th>状态</th>
                                <th>返回</th>
                                <th>可直连</th>
                                <th>选中</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="s in preview.sources" :key="s.id">
                                <th scope="row">{{ s.name }}</th>
                                <td>{{ s.priority }}</td>
                                <td>
                                    <strong
                                        :class="{ error: s.outcome !== 'LIVE' }"
                                        >{{ label[s.outcome] }}</strong
                                    >
                                    <small v-if="s.message">{{
                                        s.message
                                    }}</small>
                                    <small v-if="s.fetchedAt">{{
                                        new Date(s.fetchedAt).toLocaleString()
                                    }}</small>
                                </td>
                                <td>{{ s.total }}</td>
                                <td>{{ s.valid }}</td>
                                <td>{{ s.offered }}</td>
                            </tr>
                        </tbody>
                    </table>
                </div>
                <p>
                    仅列出通过过滤和去重的第三方条目，未请求安装包。群晖直接访问第三方，实际可下载性取决于
                    NAS 的网络和来源权限。
                </p>
                <label class="search"
                    >查找选中的套件<input
                        v-model="query"
                        type="search"
                        placeholder="套件名称、ID、版本、开发者或来源"
                /></label>
                <p v-if="!matches.length" class="empty">
                    没有符合条件的第三方套件。
                </p>
                <div v-else class="config-table">
                    <table>
                        <thead>
                            <tr>
                                <th>套件</th>
                                <th>版本</th>
                                <th>开发者</th>
                                <th>原站直连</th>
                            </tr>
                        </thead>
                        <tbody>
                            <tr v-for="entry in rows" :key="entry.packageId">
                                <th scope="row">
                                    {{ entry.name || entry.packageId
                                    }}<small>{{ entry.packageId }}</small>
                                </th>
                                <td>{{ entry.version }}</td>
                                <td>{{ entry.byline }}</td>
                                <td>{{ entry.sourceName }}</td>
                            </tr>
                        </tbody>
                    </table>
                </div>
                <AdminPagination
                    v-model:page="page"
                    label="聚合套件分页"
                    :page-size="pageSize"
                    :page-count="Math.ceil(matches.length / pageSize)"
                    :total="matches.length"
                />
            </template>
        </template>
    </AdminFormDialog>
</template>

<style scoped>
.feed-form,
.feed-form label,
.search {
    display: grid;
    gap: 8px;
}
.feed-form {
    gap: 16px;
}
.feed-form .toggle {
    display: flex;
    align-items: baseline;
    gap: 9px;
}
.summary {
    padding: 16px;
    border-radius: 8px;
    background: #eef7f6;
}
.summary label {
    font-weight: 700;
}
.summary p {
    line-height: 1.6;
    margin: 8px 0 0;
}
.filters {
    display: grid;
    gap: 16px;
    grid-template-columns: repeat(auto-fit, minmax(min(220px, 100%), 1fr));
}
textarea {
    width: 100%;
    resize: vertical;
}
small {
    display: block;
    font-weight: 400;
    color: var(--admin-muted, #516872);
    overflow-wrap: anywhere;
}
.config-table {
    overflow-x: auto;
    margin-block: 16px;
}
.search {
    max-width: 30rem;
}
</style>
