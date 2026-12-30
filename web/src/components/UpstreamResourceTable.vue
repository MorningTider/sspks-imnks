<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    listUpstreamResources,
    tracksRelease,
    upstreamResourceAddress,
    upstreamResourceTypes,
    type UpstreamResource,
} from "../api/upstreamResources";
import { formatDateTime } from "../utils/dateTime";
import AdminPagination from "./AdminPagination.vue";

const props = defineProps<{
    picker?: boolean;
    refresh?: number;
    changing?: boolean;
    checkingId?: string;
}>();
const emit = defineEmits<{
    select: [resource: UpstreamResource];
    edit: [resource: UpstreamResource];
    check: [resource: UpstreamResource];
    archive: [resource: UpstreamResource];
    remove: [resource: UpstreamResource];
}>();
const items = ref<UpstreamResource[]>([]);
const keyword = ref("");
const type = ref("");
const archived = ref(false);
const page = ref(1);
const pageSize = ref(20);
const total = ref(0);
const pageCount = computed(() =>
    Math.max(1, Math.ceil(total.value / pageSize.value)),
);
const applied = ref({ keyword: "", type: "", archived: false });
const busy = ref(false);
const error = ref("");
let loadingVersion = 0;

async function load(requested: number) {
    const version = ++loadingVersion;
    busy.value = true;
    error.value = "";
    try {
        const result = await listUpstreamResources(
            requested,
            applied.value.keyword,
            applied.value.type,
            applied.value.archived,
        );
        if (version !== loadingVersion || !result) return;
        const lastPage = Math.max(1, Math.ceil(result.total / result.pageSize));
        if (result.page > lastPage && requested > lastPage)
            return load(lastPage);
        items.value = result.items;
        total.value = result.total;
        page.value = result.page;
        pageSize.value = result.pageSize;
    } catch (failure) {
        if (version === loadingVersion) {
            error.value =
                failure instanceof Error ? failure.message : "读取资源失败";
        }
    } finally {
        if (version === loadingVersion) busy.value = false;
    }
}

function search() {
    applied.value = {
        keyword: keyword.value,
        type: type.value,
        archived: archived.value,
    };
    return load(1);
}

onMounted(() => load(1));
watch(
    () => props.refresh,
    () => load(page.value),
);
</script>

<template>
    <form class="admin-list-filters" @submit.prevent="search">
        <label class="list-keyword">
            搜索资源
            <input
                v-model.trim="keyword"
                placeholder="名称、仓库、地址或摘要"
                maxlength="240"
            />
        </label>
        <label>
            资源类型
            <select v-model="type">
                <option value="">全部类型</option>
                <option
                    v-for="(label, key) in upstreamResourceTypes"
                    :key="key"
                    :value="key"
                >
                    {{ label }}
                </option>
            </select>
        </label>
        <label v-if="!picker">
            资源状态
            <select v-model="archived">
                <option :value="false">可用</option>
                <option :value="true">已归档</option>
            </select>
        </label>
        <button type="submit" class="secondary" :disabled="busy">查询</button>
    </form>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="busy && !items.length">正在读取上游资源…</p>
    <p v-else-if="!items.length">没有符合条件的资源。</p>
    <div v-if="items.length" class="config-table schedule-table resource-table">
        <table>
            <thead>
                <tr>
                    <th scope="col">资源名称</th>
                    <th scope="col">类型</th>
                    <th scope="col">取件位置</th>
                    <th scope="col">当前修订</th>
                    <th v-if="!picker" scope="col">更新时间</th>
                    <th scope="col">操作</th>
                </tr>
            </thead>
            <tbody>
                <tr v-for="item of items" :key="item.id">
                    <th scope="row">{{ item.name }}</th>
                    <td data-label="类型">
                        {{ upstreamResourceTypes[item.type] }}
                        <small v-if="tracksRelease(item)" class="tracking-mode">
                            {{
                                item.archived
                                    ? "已停止跟踪"
                                    : "自动跟踪 · 每小时"
                            }}
                        </small>
                        <small v-else-if="item.type === 'RELEASE'"
                            >固定标签</small
                        >
                    </td>
                    <td data-label="取件位置">
                        {{ upstreamResourceAddress(item) }}
                        <template v-if="tracksRelease(item)">
                            <small v-if="item.location.packageId">
                                {{ item.location.packageId }}
                                {{ item.location.packageVersion }}
                            </small>
                            <small>
                                <template v-if="item.location.tagPrefix">
                                    前缀 {{ item.location.tagPrefix }} ·
                                </template>
                                附件规则 {{ item.location.suffix }}
                            </small>
                            <small v-if="checkingId === item.id" role="status"
                                >正在检查上游版本…</small
                            >
                            <small v-else-if="item.tracking?.checkedAt != null">
                                上次检查
                                {{ formatDateTime(item.tracking.checkedAt) }}
                            </small>
                            <small v-else>暂无检查时间</small>
                            <small
                                v-if="item.tracking?.error"
                                class="tracking-error"
                            >
                                上次检查失败，保留原修订。{{
                                    item.tracking.error
                                }}
                            </small>
                        </template>
                    </td>
                    <td data-label="当前修订">第 {{ item.revision }} 版</td>
                    <td v-if="!picker" data-label="更新时间">
                        <time>{{ formatDateTime(item.updatedAt) }}</time>
                    </td>
                    <td>
                        <button
                            v-if="picker"
                            type="button"
                            class="secondary"
                            :disabled="busy"
                            @click="emit('select', item)"
                        >
                            选择
                        </button>
                        <div v-else class="table-actions">
                            <span v-if="item.archived">已归档</span>
                            <template v-else>
                                <button
                                    v-if="tracksRelease(item)"
                                    type="button"
                                    class="secondary"
                                    :disabled="busy || changing"
                                    @click="emit('check', item)"
                                >
                                    {{
                                        checkingId === item.id
                                            ? "检查中…"
                                            : "立即检查"
                                    }}
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy || changing"
                                    @click="emit('edit', item)"
                                >
                                    编辑
                                </button>
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy || changing"
                                    @click="emit('archive', item)"
                                >
                                    归档
                                </button>
                            </template>
                            <button
                                type="button"
                                class="secondary danger-action"
                                :disabled="busy || changing"
                                @click="emit('remove', item)"
                            >
                                删除
                            </button>
                        </div>
                    </td>
                </tr>
            </tbody>
        </table>
    </div>
    <AdminPagination
        label="上游资源分页"
        :page="page"
        :page-count="pageCount"
        :page-size="pageSize"
        :total="total"
        :busy="busy"
        @update:page="load"
    />
</template>

<style scoped>
.tracking-mode {
    color: var(--admin-accent, #126757);
}
.tracking-error {
    color: #a13932;
}
.resource-table small {
    line-height: 1.45;
}
.table-actions {
    align-items: center;
}
@container (min-width: 48.01rem) {
    .resource-table :is(td, th):is(:last-child, :nth-child(4)) {
        white-space: nowrap;
        width: 1%;
    }
}
@container (min-width: 64rem) {
    .table-actions {
        flex-wrap: nowrap;
    }
}
</style>
