<script setup lang="ts">
import { onMounted, ref } from "vue";
import AdminPagination from "./AdminPagination.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import {
    listAssignedWorkflowApprovals,
    type PendingApproval,
} from "../api/upstreamWorkflow";
import { useAdminPage } from "../utils/adminPage";

const emit = defineEmits<{ open: [item: PendingApproval] }>();
const keyword = ref("");
const { data, busy, error, page, pageSize, pageCount, total, load, search } =
    useAdminPage(listAssignedWorkflowApprovals, () => ({
        keyword: keyword.value,
    }));
onMounted(search);
</script>

<template>
    <section class="card" aria-label="待我审批">
        <form class="admin-list-filters" @submit.prevent="search">
            <label
                >搜索待办<input
                    v-model.trim="keyword"
                    type="search"
                    placeholder="项目、节点或版本"
            /></label>
            <button type="submit" class="secondary" :disabled="busy">
                查询
            </button>
        </form>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
        <p v-else-if="busy && !data" role="status">正在读取审批待办…</p>
        <p v-else-if="!data?.items.length">当前没有待审批事项。</p>
        <div v-else class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">项目</th>
                        <th scope="col">审批节点</th>
                        <th scope="col">版本</th>
                        <th scope="col">开始等待</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="item in data.items"
                        :key="item.runId + '/' + item.nodeId"
                    >
                        <th scope="row">{{ item.projectName }}</th>
                        <td>{{ item.nodeName }}</td>
                        <td>{{ item.ref || "—" }}</td>
                        <td><PlatformDateTime :value="item.waitingSince" /></td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                @click="emit('open', item)"
                            >
                                查看并审批
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="审批待办分页"
            :page="page"
            :page-count="pageCount"
            :page-size="pageSize"
            :total="total"
            :busy="busy"
            @update:page="load"
        />
    </section>
</template>
