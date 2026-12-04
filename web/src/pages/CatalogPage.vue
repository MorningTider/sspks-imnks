<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { request } from "../api/request";

interface CatalogArtifact {
    id: string;
    package_id: string;
    display_name: string;
    version: string;
    arch: string;
    category: string | null;
    maintainer: string | null;
    description: string | null;
}

const requestedPackage = new URLSearchParams(window.location.search).get(
    "package",
);
const artifacts = ref<CatalogArtifact[]>([]);
const query = ref("");
const model = ref("");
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
    const groups = new Map<string, CatalogArtifact[]>();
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
        if (versions) versions.push(item);
        else groups.set(item.package_id, [item]);
    }
    return groups;
});

async function loadCatalog() {
    loading.value = true;
    error.value = "";
    try {
        const compatible = model.value === "ds920-plus";
        const params = new URLSearchParams();
        if (compatible && firmware.value.trim()) {
            params.set("firmware", firmware.value.trim());
        }
        const path = compatible
            ? "/api/public/packages/ds920-plus?" + params.toString()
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

        <label class="catalog-search">
            搜索套件
            <input
                v-model="query"
                type="search"
                placeholder="名称、版本或架构"
            />
        </label>

        <form class="device-filter" @submit.prevent="loadCatalog">
            <div class="device-field">
                <label for="catalog-model">群晖机型</label>
                <select id="catalog-model" v-model="model" :disabled="loading">
                    <option value="">全部</option>
                    <option value="ds920-plus">DS920+</option>
                </select>
            </div>
            <label v-if="model">
                DSM 版本（可选）
                <input
                    v-model.trim="firmware"
                    :disabled="loading"
                    pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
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
                <h2>{{ versions[0].display_name || packageId }}</h2>
            </div>
            <p>
                {{ packageId
                }}<template v-if="versions[0].category">
                    · {{ versions[0].category }}</template
                >
            </p>
            <p v-if="versions[0].description">{{ versions[0].description }}</p>
            <p v-if="versions[0].maintainer">
                开发者 {{ versions[0].maintainer }}
            </p>
            <table>
                <thead>
                    <tr>
                        <th>版本</th>
                        <th>架构</th>
                        <th>安装包</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="item in versions" :key="item.id">
                        <td>{{ item.version }}</td>
                        <td>{{ item.arch }}</td>
                        <td>
                            <a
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
    display: grid;
    gap: 8px;
    margin-bottom: 24px;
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
.device-filter select,
.catalog-search input {
    width: 100%;
    padding: 12px;
    border: 1px solid #ccd8df;
    border-radius: 6px;
    font: inherit;
}
td a {
    margin-left: 0;
}
</style>
