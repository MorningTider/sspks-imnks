<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from "vue";
import {
    signatureRecords,
    type SignaturePackage,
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
const packageId = ref("");
const heading = ref<HTMLElement>();
const backButton = ref<HTMLButtonElement>();
const triggers = ref<HTMLButtonElement[]>([]);
let packagePage = 1;
const { data, busy, error, page, pageSize, pageCount, total, load } =
    useAdminPage((page) =>
        signatureRecords(page, filter.value, packageId.value),
    );

function statusCounts(row: SignaturePackage) {
    return {
        INVALID: row.invalidCount,
        REVOKED: row.revokedCount,
        UNSIGNED: row.unsignedCount,
        VALID: row.validCount,
    };
}
function show(row: ArtifactSignature) {
    selected.value = row;
    open.value = true;
}
function first() {
    packagePage = 1;
    return load(1);
}
async function openVersions(id: string) {
    packagePage = page.value;
    packageId.value = id;
    const loading = load(1);
    await nextTick();
    backButton.value?.focus();
    await loading;
}
async function back() {
    const id = packageId.value;
    packageId.value = "";
    await load(packagePage);
    await nextTick();
    const trigger = triggers.value.find((el) => el.dataset.package === id);
    (trigger ?? heading.value)?.focus();
}
onMounted(first);
watch(
    () => props.refreshKey,
    () => load(),
);
</script>

<template>
    <section class="card records">
        <div class="section-head">
            <h2 ref="heading" tabindex="-1">制品签名记录</h2>
            <span v-if="data && !busy && !error" class="record-count"
                >{{ total }} {{ packageId ? "个安装包" : "个套件" }}</span
            >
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
        <div v-if="packageId" class="selection">
            <button
                type="button"
                class="secondary"
                ref="backButton"
                @click="back"
            >
                返回套件列表
            </button>
            <strong>{{ packageId }}</strong>
        </div>
        <p v-if="packageId">
            每个架构的安装包单独签名。选择「查看与处理」可核验实际文件并处理历史包。
        </p>
        <p v-else>
            版本数按版本号去重，签名状态按安装包计数。筛选后仅统计符合条件的记录。
        </p>
        <p v-if="busy" role="status">正在读取记录…</p>
        <p v-else-if="error" role="alert" class="error">
            {{ error }}
            <button type="button" class="secondary" @click="first">重试</button>
        </p>
        <p v-else-if="!data?.items.length">没有符合条件的制品。</p>
        <div v-else class="package-table-container">
            <table
                v-if="data.kind === 'packages'"
                class="package-table records-table group-table"
                aria-label="套件签名汇总"
            >
                <thead>
                    <tr>
                        <th scope="col">套件 ID</th>
                        <th scope="col">
                            {{ filter === "ALL" ? "最新版本" : "最新匹配版本" }}
                        </th>
                        <th scope="col">版本数</th>
                        <th scope="col">签名状态</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="group in data.items" :key="group.packageId">
                        <td data-label="套件 ID">
                            <strong>{{ group.packageId }}</strong>
                        </td>
                        <td
                            :data-label="
                                filter === 'ALL' ? '最新版本' : '最新匹配版本'
                            "
                        >
                            {{ group.latestVersion }}
                        </td>
                        <td data-label="版本数">{{ group.versionCount }}</td>
                        <td data-label="签名状态" class="summary">
                            <div class="badges">
                                <template
                                    v-for="(count, status) in statusCounts(
                                        group,
                                    )"
                                    :key="status"
                                >
                                    <span
                                        v-if="count"
                                        class="package-status"
                                        :data-signature="status"
                                        >{{ signatureStates[status] }}
                                        {{ count }}</span
                                    >
                                </template>
                            </div>
                        </td>
                        <td data-label="操作">
                            <div class="row-actions">
                                <button
                                    ref="triggers"
                                    type="button"
                                    class="secondary"
                                    :data-package="group.packageId"
                                    :aria-label="
                                        '查看版本 · ' + group.packageId
                                    "
                                    @click="openVersions(group.packageId)"
                                >
                                    查看版本
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
            <table
                v-else
                class="package-table records-table"
                aria-label="各版本签名记录"
            >
                <thead>
                    <tr>
                        <th scope="col">版本 / 架构</th>
                        <th scope="col">签名状态</th>
                        <th scope="col">证书指纹</th>
                        <th scope="col">签发时间</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="row in data.items" :key="row.artifactId">
                        <td data-label="版本 / 架构">
                            <strong>{{ row.version }}</strong>
                            <small>{{ row.arch }}</small>
                        </td>
                        <td data-label="签名状态">
                            <span
                                class="package-status"
                                :data-signature="row.status"
                                >{{ signatureStates[row.status] }}</span
                            >
                            <small v-if="row.sourceBlocked" class="blocked"
                                >首次入库来源不符合当前策略，无法补签</small
                            >
                            <small v-if="row.certificateStatus"
                                >证书{{
                                    certificateStates[row.certificateStatus]
                                }}</small
                            >
                        </td>
                        <td data-label="证书指纹">
                            <code
                                v-if="row.fingerprint"
                                :title="row.fingerprint"
                                >{{ row.fingerprint.slice(0, 12) }}…</code
                            >
                            <span v-else>—</span>
                        </td>
                        <td data-label="签发时间" class="signed-at">
                            <PlatformDateTime :value="row.signedAt" />
                        </td>
                        <td data-label="操作">
                            <div class="row-actions">
                                <button
                                    type="button"
                                    class="secondary"
                                    :aria-label="
                                        [
                                            '查看与处理',
                                            row.version,
                                            row.arch,
                                        ].join(' · ')
                                    "
                                    @click="show(row)"
                                >
                                    查看与处理
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            :label="packageId ? '制品签名记录分页' : '签名套件分页'"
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

.selection,
.badges {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 8px;
}
.record-count,
.records small {
    color: #526977;
}
.records small {
    display: block;
}
.records small.blocked {
    color: #a12e25;
}
.records-table th {
    width: auto;
}
.records-table th:first-child {
    width: 24%;
}
.records-table th:nth-child(2) {
    width: 20%;
}
.records-table th:last-child {
    width: 12%;
}
.group-table th:nth-child(3) {
    width: 10%;
}
.records-table td time,
.records-table .package-status {
    white-space: normal;
}
.records-table .package-status[data-signature="VALID"] {
    background: #def2e9;
    color: #216347;
}
.records-table
    .package-status:is([data-signature="INVALID"], [data-signature="REVOKED"]) {
    background: #fee9e5;
    color: #a12e25;
}
@container (max-width: 559px) {
    .records-table :is(.summary, .signed-at) {
        grid-column: 1 / -1;
    }
}
@container (max-width: 300px) {
    .records-table tr {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
