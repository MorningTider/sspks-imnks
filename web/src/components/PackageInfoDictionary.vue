<script setup lang="ts">
import { computed, ref } from "vue";
import type { InfoParameter } from "../api/buildTasks";
import { infoFieldOwner, fieldIsLinked } from "../utils/packageInfo";
import AdminFormDialog from "./AdminFormDialog.vue";

const props = defineProps<{
    entries: InfoParameter[];
    attribution?: boolean;
    configured: (string | undefined)[];
}>();
const open = defineModel<boolean>({ required: true });
const emit = defineEmits<{ locate: [key: string] }>();
const keyword = ref("");
const category = ref("");
const categories = computed(() => [
    ...new Set(props.entries.map((item) => item.category)),
]);
const filtered = computed(() => {
    const query = keyword.value.trim().toLowerCase();
    return props.entries.filter(
        (item) =>
            (!category.value || item.category === category.value) &&
            [item.key, item.label, item.description].some((value) =>
                value.toLowerCase().includes(query),
            ),
    );
});
function locate(key: string) {
    open.value = false;
    emit("locate", key);
}
function resetFilters() {
    keyword.value = "";
    category.value = "";
}
</script>

<template>
    <AdminFormDialog v-model="open" title="INFO 参数字典" wide>
        <div class="dictionary">
            <div class="filters">
                <input
                    type="search"
                    v-model="keyword"
                    placeholder="搜索字段名或中文含义"
                    aria-label="搜索字段名或中文含义"
                    autofocus
                    @keydown.enter.prevent
                />
                <select v-model="category" aria-label="按参数分类筛选">
                    <option value="">全部分类</option>
                    <option
                        v-for="name in categories"
                        :key="name"
                        :value="name"
                    >
                        {{ name }}
                    </option>
                </select>
            </div>
            <p role="status">
                共 {{ filtered.length }} 项 ·
                点击来源或行号定位，添加时只填入字段名。
            </p>
            <div
                class="table-wrap"
                v-if="filtered.length"
                tabindex="0"
                aria-label="INFO 参数列表"
                role="region"
            >
                <table>
                    <thead>
                        <tr>
                            <th scope="col">字段名</th>
                            <th scope="col">字段含义与注意事项</th>
                            <th scope="col">填写示例</th>
                            <th scope="col">当前配置</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="entry in filtered" :key="entry.key">
                            <th scope="row">
                                <code>{{ entry.key }}</code><small>{{
                                    entry.category
                                }}</small>
                            </th>
                            <td>
                                <strong>{{ entry.label }}</strong>{{
                                    entry.description
                                }}
                            </td>
                            <td>
                                <code
                                    >{{ entry.key }}="{{ entry.example }}"</code
                                >
                            </td>
                            <td>
                                <button
                                    type="button"
                                    class="secondary"
                                    v-if="fieldIsLinked(entry.key, attribution)"
                                    @click="locate(entry.key)"
                                    :aria-label="
                                        '定位 ' + entry.key + ' 的表单项'
                                    "
                                >
                                    上方表单
                                </button>
                                <span
                                    v-else-if="
                                        infoFieldOwner(entry.key, attribution)
                                    "
                                    >{{
                                        infoFieldOwner(entry.key, attribution)
                                    }}</span
                                >
                                <button
                                    type="button"
                                    class="secondary"
                                    v-else-if="configured.includes(entry.key)"
                                    @click="locate(entry.key)"
                                    :aria-label="'定位 ' + entry.key"
                                >
                                    第
                                    {{ configured.indexOf(entry.key) + 1 }} 行
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    v-else
                                    @click="locate(entry.key)"
                                    :aria-label="'添加 ' + entry.key"
                                >
                                    ＋ 添加
                                </button>
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <div v-else class="empty">
                没有匹配的参数
                <button type="button" class="secondary" @click="resetFilters">
                    清空筛选
                </button>
            </div>
        </div>
    </AdminFormDialog>
</template>

<style scoped>
.dictionary {
    font-size: 14px;
    color: #345460;
    line-height: 1.6;
}
.filters {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
}
.filters input {
    flex: 1 1 14rem;
}
.filters select {
    flex: 0 1 12rem;
    max-width: 100%;
}
.dictionary p {
    font-size: 13px;
    color: #516978;
    margin: 10px 0;
}
.table-wrap {
    max-height: 55vh;
    overflow: auto;
    border: 1px solid #d5e4e7;
    border-radius: 8px;
}
.dictionary table {
    width: 100%;
    table-layout: fixed;
    border-spacing: 0;
    border-collapse: separate;
}
.dictionary :is(th, td) {
    font-size: 14px;
    line-height: 1.6;
    vertical-align: top;
    text-align: left;
    padding: 12px;
    overflow-wrap: anywhere;
    white-space: normal;
    border-bottom: 1px solid #e3ebec;
}
.dictionary thead th {
    position: sticky;
    top: 0;
    background: #edf5f5;
    color: #34545c;
    z-index: 1;
}
.dictionary thead th:first-child {
    width: 21%;
}
.dictionary thead th:nth-child(3) {
    width: 26%;
}
.dictionary thead th:last-child {
    width: 100px;
}
.dictionary tbody th {
    background: #f9fbfb;
}
.dictionary small,
.dictionary td span {
    font-size: 13px;
    font-weight: 400;
    color: #617882;
}
.dictionary :is(strong, small) {
    display: block;
}
.dictionary code {
    font-size: 13px;
    color: #0b5d59;
    white-space: pre-wrap;
}
.dictionary td button {
    font-size: 13px;
    min-height: 30px;
    padding: 4px 8px;
}
.empty {
    padding: 18px;
    text-align: center;
}
@media (max-width: 760px) {
    .dictionary thead {
        position: absolute;
        clip-path: inset(50%);
        width: 1px;
        height: 1px;
        overflow: hidden;
    }
    .dictionary :is(table, tbody, tr, th, td) {
        display: block;
    }
    .dictionary :is(th, td) {
        border: 0;
        padding: 5px 10px;
    }
    .dictionary tr {
        border-bottom: 1px solid #c5dadd;
        padding-bottom: 8px;
    }
    .filters select {
        flex-grow: 1;
    }
}
</style>
