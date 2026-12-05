<script setup>
import { computed, nextTick, onMounted, ref } from "vue";
import { request } from "../api/request";
import { getAdminArtifact, getAdminPackagePage } from "../api/adminPackages";
import { stateLabel } from "../api/artifactState";
import { runtimeResultLabels } from "../api/runtimeChecks";
import PackageVersionDialog from "../components/PackageVersionDialog.vue";

const props = defineProps({
    section: { type: String, required: true },
    initialArtifactId: { type: String, default: "" },
});
const emit = defineEmits(["open-build"]);
const items = ref([]);
const error = ref("");
const busy = ref(false);
const activeArtifact = ref(null);
const reviewFilter = ref("");
const page = ref(1);
const total = ref(0);
const pageSize = ref(25);
const awaitingReview = ref(0);
const awaitingPublication = ref(0);
const runtimeFirmware = ref(null);
const runtimeResults = ref({});
const lastPage = computed(() =>
    Math.max(1, Math.ceil(total.value / pageSize.value)),
);
const packageRows = items;
let versionTrigger = null;
const sourceLabels = {
    MANUAL: "手动上传",
    BUILD: "平台构建",
    UPSTREAM: "上游发行版",
    EXTERNAL: "第三方套件源",
};
const dateFormat = new Intl.DateTimeFormat("zh-CN", {
    dateStyle: "medium",
    timeStyle: "short",
});

async function refresh(requestedPage = page.value) {
    const queue =
        props.section === "reviews" ? reviewFilter.value || "pending" : "";
    const data = await getAdminPackagePage(requestedPage, queue);
    items.value = data.items;
    page.value = data.page;
    total.value = data.total;
    pageSize.value = data.pageSize;
    awaitingReview.value = data.awaitingReview;
    awaitingPublication.value = data.awaitingPublication;
    runtimeFirmware.value = data.runtimeFirmware;
    runtimeResults.value = data.runtimeResults ?? {};
}

async function run(work) {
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
    run(() => refresh(1));
}

function previousPage() {
    run(() => refresh(page.value - 1));
}

function nextPage() {
    run(() => refresh(page.value + 1));
}

onMounted(() =>
    run(async () => {
        await refresh();
        if (props.initialArtifactId)
            showHistory(await getAdminArtifact(props.initialArtifactId));
    }),
);

function showHistory(item, event) {
    if (!item) throw new Error("找不到此构建关联的安装包。");
    error.value = "";
    versionTrigger = event?.currentTarget;
    activeArtifact.value = item;
}

function closeHistory() {
    activeArtifact.value = null;
    nextTick(() => versionTrigger?.focus());
}

function reloadPage() {
    return run(() => refresh());
}

function openBuild(build) {
    closeHistory();
    emit("open-build", build);
}

function restoreDraft(item) {
    return run(async () => {
        await request(
            "/api/admin/packages/" + encodeURIComponent(item.id) + "/restore",
            { method: "POST" },
        );
        await refresh();
    });
}

function purgeArchived(item) {
    if (
        !window.confirm(
            `永久清理 ${item.display_name} ${item.version} 的安装包文件？仅超过恢复期的归档可以清理。`,
        )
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

function changePublication(id, action) {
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

function publish(item) {
    return changePublication(item.id, "publish");
}

function withdraw(item) {
    return changePublication(item.id, "withdraw");
}

function unlist(item) {
    return changePublication(item.id, "unlist");
}
</script>

<template>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <section class="card">
        <div class="section-head">
            <h2>
                {{ section === "reviews" ? "待处理版本" : "安装包" }}
            </h2>
            <span>{{ total }} 个版本</span>
        </div>
        <label v-if="section === 'reviews'" class="package-review-filter">
            审批状态
            <select
                v-model="reviewFilter"
                :disabled="busy"
                @change="filterChanged"
            >
                <option value="">全部待处理</option>
                <option value="review">待审核（{{ awaitingReview }}）</option>
                <option value="publish">
                    待发布（{{ awaitingPublication }}）
                </option>
            </select>
        </label>
        <p v-if="busy && !packageRows.length" role="status">正在读取安装包…</p>
        <p v-else-if="!packageRows.length && !error" class="empty">
            {{
                section === "reviews"
                    ? "没有符合条件的待处理版本。"
                    : "还没有安装包，上传第一个 SPK 开始管理。"
            }}
        </p>
        <div v-if="packageRows.length" class="package-table-container">
            <table class="package-table">
                <thead>
                    <tr>
                        <th scope="col">套件</th>
                        <th scope="col">版本</th>
                        <th scope="col">来源</th>
                        <th scope="col">作者 / 维护者</th>
                        <th scope="col">描述</th>
                        <th scope="col">入库时间</th>
                        <th scope="col">架构</th>
                        <th scope="col">状态</th>
                        <th v-if="section === 'reviews'" scope="col">
                            DS920+ 实机
                            <small v-if="runtimeFirmware"
                                >DSM {{ runtimeFirmware }}</small
                            >
                        </th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="item in packageRows" :key="item.id">
                        <td data-label="套件">
                            <strong>{{ item.display_name }}</strong><small
                                v-if="
                                    item.package_id !== item.display_name ||
                                    item.category
                                "
                                >{{
                                    [
                                        item.package_id !== item.display_name
                                            ? item.package_id
                                            : "",
                                        item.category,
                                    ]
                                        .filter(Boolean)
                                        .join(" · ")
                                }}</small
                            >
                        </td>
                        <td data-label="版本">
                            {{ item.version }}
                        </td>
                        <td data-label="来源">
                            {{
                                item.sources
                                    ?.map((source) => sourceLabels[source])
                                    .join("、") || "未记录"
                            }}
                        </td>
                        <td data-label="作者／维护者">
                            {{ item.maintainer || "未声明" }}
                        </td>
                        <td data-label="描述" class="package-description">
                            {{ item.description || "未提供描述" }}
                        </td>
                        <td data-label="入库时间">
                            <time
                                v-if="item.created_at"
                                :datetime="item.created_at"
                                >{{
                                    dateFormat.format(new Date(item.created_at))
                                }}</time><span v-else>未记录</span>
                        </td>
                        <td data-label="架构">{{ item.arch }}</td>
                        <td data-label="状态">
                            <span
                                class="package-status"
                                :data-state="item.state"
                                >{{ stateLabel(item.state) }}</span
                            >
                            <small v-if="item.public_release_blocked"
                                >仅管理员可用</small
                            >
                        </td>
                        <td
                            v-if="section === 'reviews'"
                            data-label="DS920+ 实机"
                        >
                            {{
                                runtimeResultLabels[runtimeResults[item.id]] ??
                                "待验证"
                            }}
                        </td>
                        <td data-label="操作">
                            <div class="row-actions">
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
                                    v-else-if="
                                        item.state === 'APPROVED' ||
                                        item.state === 'UNLISTED'
                                    "
                                    @click="publish(item)"
                                    :disabled="
                                        busy || item.public_release_blocked
                                    "
                                >
                                    发布</button
                                ><button
                                    v-else-if="item.state === 'PUBLISHED'"
                                    @click="withdraw(item)"
                                    :disabled="busy"
                                    class="secondary"
                                >
                                    撤回</button
                                ><a
                                    v-if="item.state === 'PUBLISHED'"
                                    :href="
                                        item.public_release_blocked
                                            ? '/api/admin/packages/' +
                                              item.id +
                                              '/runtime-checks/file'
                                            : '/downloads/' + item.id + '.spk'
                                    "
                                    class="button-link secondary"
                                    >下载</a
                                >
                                <button
                                    v-if="item.state === 'PUBLISHED'"
                                    type="button"
                                    class="secondary"
                                    :disabled="busy"
                                    @click="unlist(item)"
                                >
                                    下架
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
                                <button
                                    type="button"
                                    class="secondary history-button"
                                    :disabled="busy"
                                    @click="showHistory(item, $event)"
                                >
                                    版本详情
                                </button>
                            </div>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <nav
            v-if="lastPage > 1"
            class="row-actions package-pagination"
            aria-label="安装包分页"
        >
            <button
                type="button"
                class="secondary"
                :disabled="busy || page <= 1"
                @click="previousPage"
            >
                上一页
            </button>
            <span role="status">第 {{ page }} / {{ lastPage }} 页</span>
            <button
                type="button"
                class="secondary"
                :disabled="busy || page >= lastPage"
                @click="nextPage"
            >
                下一页
            </button>
        </nav>
    </section>
    <PackageVersionDialog
        v-if="activeArtifact"
        :artifact="activeArtifact"
        @close="closeHistory"
        @changed="reloadPage"
        @open-build="openBuild"
    />
</template>

<style scoped>
.package-pagination {
    justify-content: flex-end;
    margin-top: 12px;
}
</style>
