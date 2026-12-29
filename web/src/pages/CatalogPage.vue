<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { modelArchitecture } from "../utils/dsmTarget";
import { request } from "../api/request";
import {
    architectureSummary,
    packageArchitectures,
} from "../utils/packageArchitecture";

interface CatalogArtifact {
    id: string;
    package_id: string;
    display_name: string;
    version: string;
    arch: string;
    category: string | null;
    maintainer: string | null;
    maintainer_url: string | null;
    distributor: string | null;
    distributor_url: string | null;
    description: string | null;
}

const requestedPackage = new URLSearchParams(window.location.search).get(
    "package",
);
const artifacts = ref<CatalogArtifact[]>([]);
const query = ref("");
const model = ref("");
const identifier = ref("");
const category = ref("");
const firmware = ref("");
const loading = ref(true);
const error = ref("");
const missingIcons = ref(new Set<string>());

function iconUnavailable(id: string) {
    missingIcons.value.add(id);
}

const availableCategories = computed(() =>
    [
        ...new Set(
            artifacts.value.flatMap((item) =>
                item.category ? [item.category] : [],
            ),
        ),
    ].sort((left, right) => left.localeCompare(right, "zh-CN")),
);

const packages = computed(() => {
    const search = query.value.trim().toLowerCase();
    const groups = new Map<
        string,
        (CatalogArtifact & { architectures: string[] })[]
    >();
    for (const item of artifacts.value) {
        if (requestedPackage && item.package_id !== requestedPackage) continue;
        if (category.value && item.category !== category.value) continue;
        const searchable = [
            item.display_name,
            item.package_id,
            item.version,
            item.arch,
            item.category,
        ];
        if (!searchable.some((value) => value?.toLowerCase().includes(search)))
            continue;

        const versions = groups.get(item.package_id);
        const version = {
            ...item,
            architectures: packageArchitectures(item.arch),
        };
        if (versions) versions.push(version);
        else groups.set(item.package_id, [version]);
    }
    return groups;
});

async function loadCatalog() {
    loading.value = true;
    error.value = "";
    try {
        const compatible = !!model.value;
        const params = new URLSearchParams();
        if (compatible && firmware.value.trim()) {
            params.set("firmware", firmware.value.trim());
        }
        if (model.value === "custom") {
            if (!modelArchitecture(identifier.value))
                throw new Error("请填写完整的 DSM 机型标识。");
            params.set("unique", identifier.value.trim());
        }
        const path = compatible
            ? "/api/public/packages/" +
              (model.value === "custom" ? "compatible" : "ds920-plus") +
              "?" +
              params.toString()
            : "/api/public/packages";
        artifacts.value = (await request<CatalogArtifact[]>(path)) ?? [];
        if (!availableCategories.value.includes(category.value))
            category.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法加载套件目录";
    } finally {
        loading.value = false;
    }
}

onMounted(loadCatalog);
</script>

<template>
    <main class="catalog">
        <header>
            <h1>套件目录</h1>
            <a href="#admin">管理工作台</a>
        </header>
        <p v-if="requestedPackage"><a href="./">查看全部套件</a></p>

        <form class="device-filter" @submit.prevent="loadCatalog">
            <label class="catalog-search">
                搜索套件
                <input
                    v-model="query"
                    type="search"
                    placeholder="名称、版本或架构"
                />
            </label>
            <div class="device-field">
                <label for="catalog-model">群晖机型</label>
                <select id="catalog-model" v-model="model" :disabled="loading">
                    <option value="">全部</option>
                    <option value="custom">按完整机型标识</option>
                    <option value="ds920-plus">DS920+（旧版筛选）</option>
                </select>
            </div>
            <label v-if="model === 'custom'"
                >机型标识
                <input
                    v-model.trim="identifier"
                    :disabled="loading"
                    required
                    maxlength="128"
                    placeholder="synology_芯片_型号"
                />
            </label>
            <label v-if="model">
                DSM 版本（可选）
                <input
                    v-model.trim="firmware"
                    :disabled="loading"
                    :pattern="
                        model === 'custom'
                            ? '[0-9]{1,3}[.][0-9]{1,3}([.][0-9]{1,3})?-[0-9]{1,10}'
                            : '7[.][0-9]{1,3}-[0-9]{1,10}'
                    "
                    placeholder="如 7.2-72806"
                />
            </label>
            <div v-if="availableCategories.length" class="device-field">
                <label for="catalog-category">分类</label>
                <select
                    id="catalog-category"
                    v-model="category"
                    :disabled="loading"
                >
                    <option value="">全部</option>
                    <option v-for="item in availableCategories" :key="item">
                        {{ item }}
                    </option>
                </select>
            </div>
            <button type="submit" :disabled="loading">应用筛选</button>
        </form>

        <div v-if="loading" role="status">正在加载套件…</div>
        <div v-else-if="error" class="error" role="alert">
            {{ error }}
            <button type="button" @click="loadCatalog">重试</button>
        </div>
        <p v-else-if="!packages.size" class="empty">
            {{
                query.trim() || model || category || requestedPackage
                    ? "没有匹配的套件。"
                    : "暂无已发布的套件。"
            }}
        </p>
        <section
            v-for="[packageId, versions] in packages"
            v-else
            :key="packageId"
            class="card"
        >
            <div class="package-heading">
                <img
                    v-if="!missingIcons.has(versions[0].id)"
                    width="40"
                    height="40"
                    alt=""
                    loading="lazy"
                    :src="
                        '/downloads/' +
                        encodeURIComponent(versions[0].id) +
                        '/icon.png'
                    "
                    @error="iconUnavailable(versions[0].id)"
                />
                <div>
                    <h2>{{ versions[0].display_name || packageId }}</h2>
                    <p
                        v-if="
                            versions[0].maintainer ||
                            versions[0].distributor ||
                            versions[0].category
                        "
                        class="package-credit"
                    >
                        <span v-if="versions[0].maintainer">
                            开发者
                            <a
                                v-if="versions[0].maintainer_url"
                                :href="versions[0].maintainer_url"
                                target="_blank"
                                rel="noopener noreferrer"
                                >{{ versions[0].maintainer }}</a
                            >
                            <template v-else>{{
                                versions[0].maintainer
                            }}</template>
                        </span>
                        <span v-if="versions[0].distributor">
                            发布者
                            <a
                                v-if="versions[0].distributor_url"
                                :href="versions[0].distributor_url"
                                target="_blank"
                                rel="noopener noreferrer"
                                >{{ versions[0].distributor }}</a
                            >
                            <template v-else>{{
                                versions[0].distributor
                            }}</template>
                        </span>
                        <span v-if="versions[0].category">{{
                            versions[0].category
                        }}</span>
                    </p>
                </div>
            </div>
            <p v-if="versions[0].description" class="catalog-description">
                {{ versions[0].description }}
            </p>
            <table class="catalog-versions">
                <thead>
                    <tr>
                        <th scope="col">版本</th>
                        <th scope="col">架构</th>
                        <th scope="col">安装包</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="item in versions" :key="item.id">
                        <td>
                            <span class="catalog-version-value">{{
                                item.version
                            }}</span>
                        </td>
                        <td>
                            <details
                                v-if="item.architectures.length > 2"
                                class="catalog-architectures"
                            >
                                <summary>
                                    {{
                                        architectureSummary(item.architectures)
                                    }}
                                </summary>
                                <ul>
                                    <li
                                        v-for="arch in item.architectures"
                                        :key="arch"
                                    >
                                        {{ arch }}
                                    </li>
                                </ul>
                            </details>
                            <span v-else class="catalog-version-value">{{
                                architectureSummary(item.architectures)
                            }}</span>
                        </td>
                        <td>
                            <a
                                class="catalog-download"
                                :href="
                                    '/downloads/' +
                                    encodeURIComponent(item.id) +
                                    '.spk'
                                "
                                >下载 SPK</a
                            >
                        </td>
                    </tr>
                </tbody>
            </table>
        </section>
    </main>
</template>

<style scoped>
.package-heading {
    display: flex;
    align-items: center;
    gap: 12px;
}
.package-heading h2 {
    margin: 0;
}
.package-heading img {
    object-fit: contain;
}

.catalog {
    width: min(100%, 960px);
    margin-inline: auto;
}
.catalog header {
    align-items: center;
}
.catalog-search {
    flex: 1 1 17rem;
    min-width: 0;
}
.device-filter {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
    margin-bottom: 24px;
}
.device-filter label,
.device-field {
    display: grid;
    gap: 8px;
}
.device-filter input,
.catalog-search input {
    width: 100%;
    padding: 12px;
    border: 1px solid #ccd8df;
    border-radius: 6px;
    font: inherit;
}
.device-filter select {
    min-block-size: 44px;
}
.package-credit {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 12px;
    margin: 3px 0 0;
    font-size: 13px;
}
.package-credit a {
    color: #096b65;
    text-underline-offset: 3px;
    overflow-wrap: anywhere;
}
.catalog-description {
    margin: 12px 0 0;
}
.catalog-versions {
    --version-control-height: 2rem;
}
.catalog-versions th:first-child,
.catalog-versions th:last-child {
    width: 1%;
    white-space: nowrap;
}
.catalog-versions td:first-child,
.catalog-versions td:last-child {
    white-space: nowrap;
}
.catalog-versions td {
    vertical-align: top;
}
.catalog-versions :is(th, td) {
    padding: 10px 6px;
}
.catalog-versions :is(th, td):last-child {
    text-align: right;
}
.catalog-version-value {
    display: block;
}
.catalog-version-value,
.catalog-architectures summary {
    line-height: var(--version-control-height);
}
.catalog-architectures summary {
    cursor: pointer;
}
.catalog-architectures ul {
    display: flex;
    flex-wrap: wrap;
    gap: 6px 12px;
    list-style: none;
    margin: 8px 0 0;
    padding: 0;
    color: #546d76;
}
.catalog-architectures li {
    overflow-wrap: anywhere;
}
.catalog-download {
    display: flex;
    align-items: center;
    width: max-content;
    height: var(--version-control-height);
    margin: 0 0 0 auto;
    text-decoration: none;
    padding: 0 10px;
    border: 1px solid #bdd5d4;
    border-radius: 6px;
    color: #10665a;
    font-weight: 600;
}
.catalog-download:hover,
.catalog-download:focus-visible {
    background: #e8f4f1;
}
</style>
