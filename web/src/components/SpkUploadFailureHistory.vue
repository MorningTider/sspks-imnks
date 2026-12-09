<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import AdminPagination from "./AdminPagination.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import { listSpkUploadFailures } from "../api/adminPackages";
import { useAdminPage } from "../utils/adminPage";

const props = defineProps<{ refreshKey: number }>();
const keyword = ref("");
const errorCode = ref("");
const { data, busy, error, page, pageSize, pageCount, total, load, search } =
    useAdminPage(listSpkUploadFailures, () => ({
        keyword: keyword.value,
        errorCode: errorCode.value,
    }));

onMounted(() => void load());
watch(
    () => props.refreshKey,
    () => void load(1),
);
</script>

<template>
    <section class="card" aria-labelledby="spk-upload-failure-title">
        <h2 id="spk-upload-failure-title">失败上传记录</h2>
        <form class="admin-list-filters" @submit.prevent="search">
            <label>
                关键词
                <input
                    v-model.trim="keyword"
                    type="search"
                    placeholder="文件名、账号或失败原因"
                />
            </label>
            <label>
                错误码
                <input v-model.trim="errorCode" type="search" />
            </label>
            <button type="submit" class="secondary" :disabled="busy">
                查询
            </button>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="busy && !data" role="status">正在读取上传记录…</p>
        <p v-else-if="!data?.items.length">暂无匹配的失败上传记录。</p>
        <div v-else class="table-wrap">
            <table>
                <thead>
                    <tr>
                        <th>时间</th>
                        <th>文件名</th>
                        <th>账号</th>
                        <th>错误码</th>
                        <th>失败原因</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="item in data.items" :key="item.id">
                        <td><PlatformDateTime :value="item.occurredAt" /></td>
                        <td>{{ item.fileName }}</td>
                        <td>{{ item.actor }}</td>
                        <td>
                            <code>{{ item.errorCode }}</code>
                        </td>
                        <td>{{ item.reason }}</td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="失败上传记录分页"
            :page="page"
            :page-count="pageCount"
            :page-size="pageSize"
            :total="total"
            :busy="busy"
            @update:page="load"
        />
    </section>
</template>
