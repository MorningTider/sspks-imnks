<script setup lang="ts">
import { confirmAdmin } from "../utils/adminConfirmation";
import { formatDateTime } from "../utils/dateTime";
import { spkFileLabel, versionSummary } from "../utils/packageFile";
import { computed, nextTick, onMounted, ref, watch } from "vue";
import { request } from "../api/request";
import {
    getAdminArtifact,
    getAdminPackagePage,
    type AdminArtifact,
    type AdminPackagePage,
} from "../api/adminPackages";
import { stateLabel } from "../api/artifactState";
import { runtimeResultLabels } from "../api/runtimeChecks";
import {
    architectureSummary,
    packageArchitectures,
} from "../utils/packageArchitecture";
import SpkSourcePolicyPanel from "../components/SpkSourcePolicyPanel.vue";
import { sourceLabel } from "../api/spkSources";
import PackageVersionDialog from "../components/PackageVersionDialog.vue";
import AdminFormDialog from "../components/AdminFormDialog.vue";
import PublicationDevicePicker from "../components/PublicationDevicePicker.vue";
import type { PublicationTarget } from "../api/deviceAcceptance";
import RepositoryRetentionPanel from "../components/RepositoryRetentionPanel.vue";
import AdminPagination from "../components/AdminPagination.vue";

const props = defineProps({
    section: { type: String, required: true },
    initialArtifactId: { type: String, default: "" },
    refreshKey: { type: Number, default: 0 },
});
const emit = defineEmits(["open-build"]);
const data = ref<AdminPackagePage | null>();
const packageRows = computed(() => data.value?.items ?? []);
const selectedPackage = ref<AdminArtifact>();
const summaryHeading = ref<HTMLHeadingElement>();
const error = ref("");
const busy = ref(false);
const activeArtifact = ref<AdminArtifact>();
const reviewFilter = ref("");
const keyword = ref("");
const packageState = ref("");
const manual = computed(() => props.section === "upload");
const versionRows = computed(
    () => manual.value || Boolean(selectedPackage.value),
);
const states = [
    "DRAFT",
    "VERIFICATION_ONLY",
    "APPROVED",
    "PUBLISHED",
    "UNLISTED",
    "WITHDRAWN",
    "ARCHIVED",
    "DELETING",
    "PURGING",
    "PURGED",
];
let appliedKeyword = "";
let appliedState = "";
let appliedQueue = "";
const review = computed(() => props.section === "reviews");
const retentionPackage = ref<AdminArtifact>();
const overview = computed(
    () => props.section === "packages" && !selectedPackage.value,
);
const page = computed(() => data.value?.page ?? 1);
const total = computed(() => data.value?.total ?? 0);
const lastPage = computed(() =>
    Math.max(1, Math.ceil(total.value / (data.value?.pageSize ?? 25))),
);
let summaryPage = 1;
let packageTrigger: HTMLElement | undefined;
let versionTrigger: HTMLElement | undefined;
async function refresh(requestedPage = page.value) {
    const queue = review.value ? appliedQueue || "pending" : "";
    data.value = await getAdminPackagePage(
        requestedPage,
        queue,
        selectedPackage.value?.package_id,
        { keyword: appliedKeyword, state: appliedState, manual: manual.value },
    );
}

function runtimeResult(id: string) {
    const result = data.value?.runtimeResults[id];
    return result ? runtimeResultLabels[result] : "待验证";
}

function openVersions(item: AdminArtifact, event: MouseEvent) {
    packageTrigger =
        (event.currentTarget as HTMLElement)
            .closest("tr")
            ?.querySelector<HTMLElement>(".package-name") ?? undefined;
    summaryPage = page.value;
    return run(async () => {
        selectedPackage.value = item;
        data.value = undefined;
        await nextTick();
        summaryHeading.value?.focus();
        await refresh(1);
    });
}

function backToPackages() {
    return run(async () => {
        selectedPackage.value = undefined;
        data.value = undefined;
        await refresh(summaryPage);
        await nextTick();
        const replacement = packageTrigger?.id
            ? document.getElementById(packageTrigger.id)
            : undefined;
        (replacement ?? summaryHeading.value)?.focus();
    });
}
async function run(work: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        await work();
    } catch (failure) {
        error.value = failure instanceof Error ? failure.message : "操作失败";
    } finally {
        busy.value = false;
    }
}

function filterChanged() {
    return run(async () => {
        appliedKeyword = keyword.value.trim();
        appliedState = packageState.value;
        appliedQueue = reviewFilter.value;
        await refresh(1);
    });
}

function movePage(nextPage: number) {
    return run(() => refresh(nextPage));
}

watch(
    () => props.refreshKey,
    () => run(() => refresh(1)),
);

onMounted(() =>
    run(async () => {
        await refresh();
        if (props.initialArtifactId) {
            const item = await getAdminArtifact(props.initialArtifactId);
            if (item) {
                selectedPackage.value = item;
                await refresh(1);
                showHistory(item);
            }
        }
    }),
);

function showHistory(item: AdminArtifact, event?: MouseEvent) {
    if (!item) throw new Error("找不到此构建关联的安装包。");
    error.value = "";
    versionTrigger = event?.currentTarget as HTMLElement | undefined;
    activeArtifact.value = item;
}

function closeHistory() {
    activeArtifact.value = undefined;
    nextTick(() => versionTrigger?.focus());
}

function reloadPage() {
    return run(() => refresh());
}

function openRetention(item: AdminArtifact) {
    retentionPackage.value = item;
}

function closeRetention() {
    retentionPackage.value = undefined;
}

function openBuild(build: import("../api/buildTasks").BuildTask) {
    closeHistory();
    emit("open-build", build);
}

function restoreDraft(item: AdminArtifact) {
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(item.id) + "/restore",
            { method: "POST" },
        );
        await refresh();
    });
}

async function purgeArchived(item: AdminArtifact) {
    if (
        !(await confirmAdmin({
            title: "永久清理安装包",
            message: `${versionSummary(item)}。确认永久清理安装包文件？归档需超过恢复期才可清理，清理后无法恢复。`,
            confirmLabel: "永久清理",
        }))
    )
        return;
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(item.id) + "/purge",
            { method: "POST" },
        );
        await refresh();
    });
}

async function deleteVersion(item: AdminArtifact) {
    if (
        !(await confirmAdmin({
            title: "删除安装包版本",
            message: `${versionSummary(item)} · ${stateLabel(item.state)}。确认永久删除此版本记录及对应的 SPK 文件？删除后无法恢复。流水线、验收源或渠道订阅仍在使用的版本无法删除。`,
            confirmLabel: "删除版本",
        }))
    )
        return;
    return run(async () => {
        await request("/api/admin/packages/" + encodeURIComponent(item.id), {
            method: "DELETE",
        });
        if (activeArtifact.value) closeHistory();
        await refresh();
        if (selectedPackage.value && !total.value) {
            selectedPackage.value = undefined;
            await refresh(summaryPage);
        }
    });
}

function changePublication(id: string, action: string) {
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(id) + "/" + action,
            {
                method: "POST",
            },
        );
        await refresh();
    });
}

const publicationOpen = ref(false);
const publicationItem = ref<AdminArtifact>();
const publicationTarget = ref<PublicationTarget | null>(null);
const useDevice = ref(true);

function publish(item: AdminArtifact) {
    if (item.arch.trim().toLowerCase() !== "noarch")
        return changePublication(item.id, "publish");
    error.value = "";
    publicationItem.value = item;
    publicationTarget.value = null;
    useDevice.value = true;
    publicationOpen.value = true;
}

function publishNoarch() {
    const item = publicationItem.value;
    const target = useDevice.value ? publicationTarget.value : null;
    if (!publicationOpen.value || !item || (useDevice.value && !target)) return;
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(item.id) + "/publish",
            {
                method: "POST",
                ...(target
                    ? {
                          headers: { "Content-Type": "application/json" },
                          body: JSON.stringify(target),
                      }
                    : {}),
            },
        );
        publicationOpen.value = false;
        await refresh();
    });
}

function withdraw(item: AdminArtifact) {
    return changePublication(item.id, "withdraw");
}

function unlist(item: AdminArtifact) {
    return changePublication(item.id, "unlist");
}
</script>

<template>
    <section class="card" :aria-busy="busy">
        <div class="section-head package-heading">
            <div>
                <button
                    v-if="selectedPackage"
                    type="button"
                    class="secondary back"
                    :disabled="busy"
                    @click="backToPackages"
                >
                    {{ review ? "返回待处理套件" : "返回安装包列表" }}
                </button>
                <h2 ref="summaryHeading" tabindex="-1">
                    {{
                        selectedPackage?.display_name ??
                        (manual ? "上传记录" : review ? "待处理套件" : "安装包")
                    }}
                </h2>
                <small v-if="selectedPackage" class="package-id">
                    套件 ID {{ selectedPackage.package_id }}
                </small>
            </div>
            <span v-if="data"
                >{{ total }} {{ versionRows ? "个安装包" : "个套件" }}</span
            >
        </div>

        <SpkSourcePolicyPanel v-if="overview" />
        <form class="admin-list-filters" @submit.prevent="filterChanged">
            <label class="list-keyword">
                搜索安装包
                <input
                    v-model="keyword"
                    type="search"
                    placeholder="套件名称、套件 ID 或版本"
                />
            </label>
            <label v-if="review">
                审批状态
                <select
                    v-model="reviewFilter"
                    :disabled="busy"
                    @change="filterChanged"
                >
                    <option value="">全部待处理</option>
                    <option value="review">
                        待审核（{{ data?.awaitingReview ?? 0 }}）
                    </option>
                    <option value="publish">
                        待发布（{{ data?.awaitingPublication ?? 0 }}）
                    </option>
                </select>
            </label>
            <label v-else>
                安装包状态
                <select
                    v-model="packageState"
                    :disabled="busy"
                    @change="filterChanged"
                >
                    <option value="">全部状态</option>
                    <option v-for="item in states" :key="item" :value="item">
                        {{ stateLabel(item) }}
                    </option>
                </select>
            </label>
            <button type="submit" :disabled="busy">查询</button>
        </form>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="busy && !packageRows.length" role="status">正在读取安装包…</p>
        <p v-else-if="!packageRows.length && !error" class="empty">
            {{
                review ? "没有符合条件的待处理版本。" : "没有符合条件的安装包。"
            }}
        </p>

        <div v-if="packageRows.length" class="package-table-container">
            <table class="package-table package-overview">
                <thead>
                    <tr>
                        <th scope="col">
                            {{ selectedPackage ? "版本" : "套件" }}
                        </th>
                        <th scope="col">
                            {{
                                versionRows
                                    ? "架构"
                                    : review
                                      ? "最新待处理版本"
                                      : "最新版本"
                            }}
                        </th>
                        <th v-if="versionRows && !manual" scope="col">来源</th>
                        <th v-else-if="!manual" scope="col">
                            {{ review ? "待处理版本数" : "版本数" }}
                        </th>
                        <th scope="col">
                            {{ versionRows ? "状态" : "该版本状态" }}
                        </th>
                        <th v-if="review && selectedPackage" scope="col">
                            旧版实机验收
                            <small v-if="data?.runtimeFirmware"
                                >DSM {{ data.runtimeFirmware }}</small
                            >
                        </th>
                        <th scope="col">入库时间</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="item in packageRows" :key="item.id">
                        <td :data-label="selectedPackage ? '版本' : '套件'">
                            <strong v-if="selectedPackage">{{
                                item.version
                            }}</strong>
                            <template v-else-if="manual">
                                <strong>{{ item.display_name }}</strong>
                                <small class="package-id"
                                    >套件 ID {{ item.package_id }}</small
                                >
                                <small>{{ item.version }}</small>
                            </template>
                            <template v-else>
                                <button
                                    :id="'package-' + item.package_id"
                                    type="button"
                                    class="package-name secondary"
                                    :aria-label="
                                        item.display_name +
                                        '，套件 ID ' +
                                        item.package_id
                                    "
                                    :disabled="busy"
                                    @click="openVersions(item, $event)"
                                >
                                    {{ item.display_name }}
                                </button>
                                <small
                                    v-if="
                                        item.display_name.toLowerCase() !==
                                        item.package_id.toLowerCase()
                                    "
                                    class="package-id"
                                    >套件 ID {{ item.package_id }}</small
                                >
                                <small v-if="item.maintainer">{{
                                    item.maintainer
                                }}</small>
                            </template>
                        </td>
                        <td
                            v-if="versionRows"
                            data-label="架构"
                            :title="item.arch"
                        >
                            {{
                                architectureSummary(
                                    packageArchitectures(item.arch),
                                )
                            }}
                        </td>
                        <td
                            v-else
                            :data-label="review ? '最新待处理版本' : '最新版本'"
                        >
                            {{ item.version }}
                        </td>
                        <td
                            v-if="selectedPackage"
                            data-label="来源"
                            :title="
                                item.sources?.includes('UPSTREAM') &&
                                item.sources?.includes('MANUAL')
                                    ? '发行附件已校验，文件通过上传入口入库'
                                    : undefined
                            "
                        >
                            {{
                                sourceLabel(
                                    item.sources?.[0],
                                    item.legacy_evidence,
                                )
                            }}
                        </td>
                        <td v-else-if="!manual" data-label="版本数">
                            {{ data?.versionCounts[item.package_id] }}
                        </td>
                        <td data-label="状态">
                            <span
                                class="package-status"
                                :data-state="item.state"
                                >{{ stateLabel(item.state) }}</span
                            >
                            <small
                                v-if="versionRows || item.state === 'UNLISTED'"
                            >
                                {{ spkFileLabel(item) }}
                            </small>
                            <small v-if="item.public_release_blocked"
                                >仅管理员可用</small
                            >
                        </td>
                        <td
                            v-if="review && selectedPackage"
                            data-label="旧版实机验收"
                        >
                            {{ runtimeResult(item.id) }}
                        </td>
                        <td data-label="入库时间">
                            <time
                                v-if="item.created_at"
                                :datetime="item.created_at"
                            >
                                {{ formatDateTime(item.created_at) }}
                            </time>
                            <span v-else>未记录</span>
                        </td>
                        <td data-label="操作">
                            <div
                                v-if="!versionRows"
                                class="row-actions overview-actions"
                            >
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="openVersions(item, $event)"
                                >
                                    查看版本
                                </button>
                                <button
                                    v-if="
                                        overview &&
                                        item.state !== 'PURGED' &&
                                        item.state !== 'DELETING'
                                    "
                                    type="button"
                                    class="secondary"
                                    aria-haspopup="dialog"
                                    :aria-label="
                                        '清理策略 · ' + item.package_id
                                    "
                                    :disabled="busy"
                                    @click="openRetention(item)"
                                >
                                    清理策略
                                </button>
                            </div>
                            <div v-else class="row-actions version-actions">
                                <button
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="showHistory(item, $event)"
                                >
                                    版本详情
                                </button>
                                <template v-if="!manual">
                                    <button
                                        v-if="item.state === 'ARCHIVED'"
                                        type="button"
                                        class="secondary"
                                        :disabled="busy"
                                        @click="restoreDraft(item)"
                                    >
                                        恢复草稿
                                    </button>
                                    <button
                                        v-if="
                                            item.state === 'APPROVED' ||
                                            item.state === 'UNLISTED'
                                        "
                                        type="button"
                                        :disabled="
                                            busy || item.public_release_blocked
                                        "
                                        @click="publish(item)"
                                    >
                                        发布
                                    </button>
                                    <template v-if="item.state === 'PUBLISHED'">
                                        <a
                                            class="button-link secondary"
                                            :href="
                                                item.public_release_blocked
                                                    ? '/api/admin/packages/' +
                                                      item.id +
                                                      '/runtime-checks/file'
                                                    : '/downloads/' +
                                                      item.id +
                                                      '.spk'
                                            "
                                            >下载</a
                                        >
                                        <button
                                            type="button"
                                            class="secondary"
                                            :disabled="busy"
                                            @click="unlist(item)"
                                        >
                                            下架
                                        </button>
                                        <button
                                            type="button"
                                            class="secondary"
                                            :disabled="busy"
                                            @click="withdraw(item)"
                                        >
                                            撤回
                                        </button>
                                    </template>
                                    <button
                                        v-if="
                                            [
                                                'DRAFT',
                                                'VERIFICATION_ONLY',
                                                'APPROVED',
                                                'DELETING',
                                                'UNLISTED',
                                                'WITHDRAWN',
                                            ].includes(item.state)
                                        "
                                        type="button"
                                        class="secondary danger-action"
                                        :disabled="busy"
                                        @click="deleteVersion(item)"
                                    >
                                        {{
                                            item.state === "DELETING"
                                                ? "重试删除"
                                                : "删除版本"
                                        }}
                                    </button>
                                    <button
                                        v-if="
                                            item.state === 'ARCHIVED' ||
                                            item.state === 'PURGING'
                                        "
                                        type="button"
                                        class="secondary"
                                        :disabled="busy"
                                        @click="purgeArchived(item)"
                                    >
                                        清理文件
                                    </button>
                                </template>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <AdminPagination
            :label="
                manual ? '上传记录分页' : review ? '发布审批分页' : '安装包分页'
            "
            :page="page"
            :page-count="lastPage"
            :page-size="data?.pageSize ?? 25"
            :total="total"
            :busy="busy"
            @update:page="movePage"
        />
    </section>
    <AdminFormDialog
        v-if="publicationOpen"
        v-model="publicationOpen"
        title="发布 noarch 套件"
        :busy="busy"
    >
        <form
            v-if="publicationItem"
            class="noarch-publication"
            @submit.prevent="publishNoarch"
        >
            <strong>{{ versionSummary(publicationItem) }}</strong>
            <label
                >运行依赖检查
                <select v-model="useDevice" :disabled="busy">
                    <option :value="true">按已登记设备核验依赖</option>
                    <option :value="false">不指定设备（仅限无必需依赖）</option>
                </select>
            </label>
            <PublicationDevicePicker
                v-if="useDevice"
                v-model="publicationTarget"
                :disabled="busy"
                label="依赖检查设备"
            />
            <p>
                发布到正式套件源后，所有兼容设备均可看到此版本。这里只读取设备清单，不会在设备上安装套件。
            </p>
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <button
                :disabled="busy || (useDevice && !publicationTarget)"
                type="submit"
            >
                确认发布
            </button>
        </form>
    </AdminFormDialog>
    <RepositoryRetentionPanel
        v-if="overview && retentionPackage"
        :key="retentionPackage.package_id"
        :package-id="retentionPackage.package_id"
        :display-name="retentionPackage.display_name"
        @close="closeRetention"
        @changed="reloadPage"
    />
    <PackageVersionDialog
        v-if="activeArtifact"
        :artifact="activeArtifact"
        @close="closeHistory"
        @changed="reloadPage"
        @delete-version="deleteVersion"
        @open-build="openBuild"
    />
</template>

<style scoped>
.noarch-publication {
    display: grid;
    gap: 1rem;
}
.noarch-publication button {
    justify-self: start;
}

.package-heading {
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
    margin-bottom: 16px;
}
.package-heading h2 {
    margin: 0;
}
.package-id {
    display: block;
    overflow-wrap: anywhere;
    text-wrap: balance;
    color: #486470;
}
@container (min-width: 981px) {
    .package-overview .package-id {
        width: max-content;
        max-width: 20rem;
    }
    .package-overview .overview-actions {
        flex-wrap: nowrap;
    }
}
.back {
    margin-bottom: 10px;
}
.package-overview {
    table-layout: auto;
}
.package-overview th {
    width: auto;
    white-space: nowrap;
}
.package-overview th:first-child {
    min-width: 8rem;
}
.package-overview th:nth-child(2) {
    min-width: 8rem;
}
.package-overview th:last-child {
    width: 1%;
}
.package-overview .version-actions {
    display: inline-flex;
    flex-wrap: nowrap;
    white-space: nowrap;
}
@container (max-width: 980px) {
    .package-overview .version-actions {
        display: flex;
        width: 100%;
        overflow-x: auto;
        padding-bottom: 3px;
    }
}
.package-name {
    padding: 0;
    border: 0;
    background: none;
    color: var(--admin-link, #0e716a);
    text-align: left;
}
.package-name:hover {
    text-decoration: underline;
}
</style>
