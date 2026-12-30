<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import {
    signaturePage,
    type ArtifactSignature,
    type SignatureFilter,
} from "../api/signing";
import { signatureStates, certificateStates } from "../utils/signing";
import { useAdminPage } from "../utils/adminPage";
import AdminPagination from "./AdminPagination.vue";
import PlatformDateTime from "./PlatformDateTime.vue";
import AdminFormDialog from "./AdminFormDialog.vue";
import ArtifactSignaturePanel from "./ArtifactSignaturePanel.vue";
import SpkOriginHistory from "./SpkOriginHistory.vue";

const props = defineProps<{ refreshKey: number }>();
const emit = defineEmits<{ changed: [] }>();
const filter = ref<SignatureFilter>("ALL");
const selected = ref<ArtifactSignature>();
const open = ref(false);
const pending = ref(false);
const { data, busy, error, page, pageSize, pageCount, total, load } =
    useAdminPage((page) => signaturePage(page, filter.value));
function show(row: ArtifactSignature) {
    selected.value = row;
    open.value = true;
}
function first() {
    return load(1);
}
async function refresh() {
    await load();
    if (page.value > pageCount.value) await load(pageCount.value);
}
onMounted(first);
watch(() => props.refreshKey, refresh);
</script>

<template>
    <section class="card records">
        <div class="section-head">
            <h2>制品签名记录</h2>
            <label
                >签名状态<select
                    v-model="filter"
                    :disabled="busy"
                    @change="first"
                >
                    <option value="ALL">全部</option>
                    <option
                        v-for="(text, id) in signatureStates"
                        :key="id"
                        :value="id"
                    >
                        {{ text }}
                    </option>
                </select></label
            >
        </div>
        <p>
            此列表核对签名记录与库内摘要。选择「查看与处理」后可读取实际文件，核验完整性并处理历史包。
        </p>
        <p v-if="busy" role="status">正在读取记录…</p>
        <p v-else-if="error" role="alert" class="error">
            {{ error }}
            <button type="button" class="secondary" @click="first">重试</button>
        </p>
        <p v-else-if="!data?.items.length">没有符合条件的制品。</p>
        <div v-else class="table-wrap">
            <table>
                <thead>
                    <tr>
                        <th>套件 / 版本</th>
                        <th>签名状态</th>
                        <th>证书指纹</th>
                        <th>签发时间</th>
                        <th>操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="row in data.items" :key="row.artifactId">
                        <th scope="row">
                            {{ row.packageId }}<br /><small
                                >{{ row.version }} · {{ row.arch }}</small
                            >
                        </th>
                        <td>
                            <strong>{{
                                signatureStates[row.status]
                            }}</strong><br />
                            <small v-if="row.sourceBlocked" class="error"
                                >首次入库来源不符合当前策略，无法补签</small
                            >
                            <small v-if="row.certificateStatus"
                                >证书{{
                                    certificateStates[row.certificateStatus]
                                }}</small
                            >
                        </td>
                        <td>
                            <code
                                v-if="row.fingerprint"
                                :title="row.fingerprint"
                                >{{ row.fingerprint.slice(0, 12) }}…</code
                            ><span v-else>—</span>
                        </td>
                        <td><PlatformDateTime :value="row.signedAt" /></td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                @click="show(row)"
                            >
                                查看与处理
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            label="制品签名记录分页"
            :page="page"
            :page-count="pageCount"
            :page-size="pageSize"
            :total="total"
            :busy="busy"
            @update:page="load"
        />
        <AdminFormDialog v-model="open" title="制品签名详情" :busy="pending">
            <template v-if="selected">
                <p>
                    {{ selected.packageId }} · {{ selected.version }} ·
                    {{ selected.arch }}
                </p>
                <ArtifactSignaturePanel
                    :key="selected.artifactId"
                    :artifact-id="selected.artifactId"
                    :sha256="selected.sha256"
                    @changed="emit('changed')"
                    @pending="pending = $event"
                />
                <SpkOriginHistory
                    v-if="selected.sourceBlocked"
                    :key="selected.artifactId"
                    :artifact-id="selected.artifactId"
                />
            </template>
        </AdminFormDialog>
    </section>
</template>
<style scoped>
.records {
    min-width: 0;
    overflow-wrap: anywhere;
}
.records .section-head {
    align-items: center;
}
.records label {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
}
.records select {
    width: auto;
    min-width: 8rem;
}
.table-wrap {
    overflow-x: auto;
}
.table-wrap table {
    min-width: 46rem;
}
.records small {
    color: #526977;
}
</style>
