<script setup lang="ts">
import { ref } from "vue";
import {
    previewExternalCatalog,
    type ExternalPackage,
} from "../api/externalSources";

const file = ref<File>();
const items = ref<ExternalPackage[] | null>(null);
const busy = ref(false);
const error = ref("");
const maxCatalogBytes = 2 * 1024 * 1024;

function selectFile(event: Event) {
    const input = event.target as HTMLInputElement;
    file.value = input.files?.[0];
    items.value = null;
    error.value = "";
}

async function preview() {
    const catalog = file.value;
    if (!catalog || busy.value) return;
    items.value = null;
    error.value = "";
    if (catalog.size > maxCatalogBytes) {
        error.value = "目录文件不能超过 2 MiB。";
        return;
    }
    busy.value = true;
    try {
        items.value = (await previewExternalCatalog(catalog)) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取套件目录。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <form class="card" @submit.prevent="preview">
        <h2>预览第三方套件目录</h2>
        <p>上传套件源返回的 DSM 目录 JSON，核对包名、版本和校验值。</p>
        <label class="catalog-picker"
            >目录文件
            <input
                type="file"
                accept=".json,application/json"
                required
                :disabled="busy"
                @change="selectFile"
            />
        </label>
        <button type="submit" :disabled="!file || busy">
            {{ busy ? "正在读取…" : "预览目录" }}
        </button>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
    </form>
    <section v-if="items" class="card">
        <div class="section-head">
            <h2>预览结果</h2>
            <span>{{ items.length }} 个条目</span>
        </div>
        <p v-if="!items.length">目录没有套件。</p>
        <div v-else class="catalog-table">
            <table>
                <thead>
                    <tr>
                        <th>套件</th>
                        <th>版本</th>
                        <th>大小（字节）</th>
                        <th>MD5</th>
                        <th>下载地址</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="(item, index) in items" :key="index">
                        <td>
                            <strong>{{ item.displayName }}</strong><small>{{
                                item.packageId
                            }}</small>
                        </td>
                        <td>{{ item.version }}</td>
                        <td>{{ item.size?.toLocaleString() ?? "未声明" }}</td>
                        <td>
                            <code>{{ item.md5 ?? "未声明" }}</code>
                        </td>
                        <td class="catalog-url">{{ item.downloadUrl }}</td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
</template>

<style scoped>
.catalog-picker {
    display: grid;
    gap: 6px;
    margin-bottom: 12px;
}
.catalog-table {
    overflow-x: auto;
}
.catalog-url {
    min-width: 14rem;
    overflow-wrap: anywhere;
}
</style>
