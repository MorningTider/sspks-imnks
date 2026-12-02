<script setup lang="ts">
import { ref, watch } from "vue";
import {
    fetchExternalCatalog,
    importExternalPackage,
    importRemoteExternalPackage,
    previewExternalCatalog,
    type ExternalPackage,
} from "../api/externalSources";

const file = ref<File>();
const sourceUrl = ref("");
const firmware = ref("");
const items = ref<ExternalPackage[] | null>(null);
const selectedIndex = ref<number>();
const packageFile = ref<File>();
const redistributionConfirmed = ref(false);
watch(selectedIndex, () => {
    redistributionConfirmed.value = false;
});
const notice = ref("");
const importing = ref(false);
const busy = ref(false);
const error = ref("");
const maxCatalogBytes = 2 * 1024 * 1024;

function selectFile(event: Event) {
    const input = event.target as HTMLInputElement;
    file.value = input.files?.[0];
    resetPreview();
}

function resetPreview() {
    items.value = null;
    selectedIndex.value = undefined;
    packageFile.value = undefined;
    notice.value = "";
    error.value = "";
}

async function fetchCatalog() {
    if (busy.value || importing.value) return;
    resetPreview();
    busy.value = true;
    try {
        const snapshot = await fetchExternalCatalog(
            sourceUrl.value,
            firmware.value,
        );
        if (!snapshot) throw new Error("远程套件目录为空。");
        const bytes = Uint8Array.from(atob(snapshot), (character) =>
            character.charCodeAt(0),
        );
        const catalog = new File([bytes], "remote-catalog.json", {
            type: "application/json",
        });
        items.value = (await previewExternalCatalog(catalog)) ?? [];
        file.value = catalog;
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法读取远程套件目录。";
    } finally {
        busy.value = false;
    }
}

async function preview() {
    const catalog = file.value;
    if (!catalog || busy.value || importing.value) return;
    resetPreview();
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

function selectPackageFile(event: Event) {
    packageFile.value = (event.target as HTMLInputElement).files?.[0];
}

async function importPackage(remote: boolean) {
    const catalog = file.value;
    const index = selectedIndex.value;
    const spk = packageFile.value;
    if (!catalog || index === undefined || importing.value) return;
    if (remote ? !redistributionConfirmed.value : !spk) return;
    importing.value = true;
    error.value = "";
    notice.value = "";
    try {
        if (remote) {
            await importRemoteExternalPackage(catalog, index);
        } else if (spk) {
            await importExternalPackage(catalog, index, spk);
        }
        notice.value = "套件已通过校验并导入，可在安装包管理中查看。";
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法导入套件。";
    } finally {
        importing.value = false;
    }
}
</script>

<template>
    <form class="card" @submit.prevent="fetchCatalog">
        <h2>读取远程 DSM 套件源</h2>
        <label class="catalog-picker">
            套件源 HTTPS 地址
            <input
                v-model.trim="sourceUrl"
                type="url"
                maxlength="2048"
                required
                :disabled="busy || importing"
            />
        </label>
        <label class="catalog-picker">
            DS920+ 的 DSM 版本
            <input
                v-model.trim="firmware"
                pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                placeholder="如 7.2-72806"
                required
                :disabled="busy || importing"
            />
        </label>
        <button type="submit" :disabled="busy || importing">
            读取远程目录
        </button>
    </form>
    <form class="card" @submit.prevent="preview">
        <h2>预览第三方套件目录</h2>
        <p>上传套件源返回的 DSM 目录 JSON，核对包名、版本和校验值。</p>
        <label class="catalog-picker"
            >目录文件
            <input
                type="file"
                accept=".json,application/json"
                required
                :disabled="busy || importing"
                @change="selectFile"
            />
        </label>
        <button type="submit" :disabled="!file || busy || importing">
            {{ busy ? "正在读取…" : "预览目录" }}
        </button>
    </form>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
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
                        <th>选择</th>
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
                            <input
                                v-model="selectedIndex"
                                type="radio"
                                name="external-package"
                                :value="index"
                                :aria-label="`选择 ${item.displayName} ${item.version}`"
                                :disabled="!item.md5 || importing"
                            />
                        </td>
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
        <form
            v-if="selectedIndex !== undefined"
            @submit.prevent="importPackage(false)"
        >
            <label class="catalog-picker">
                本地 SPK 文件
                <input
                    type="file"
                    accept=".spk"
                    required
                    :disabled="importing"
                    @change="selectPackageFile"
                />
            </label>
            <button type="submit" :disabled="!packageFile || importing">
                {{ importing ? "正在核对并导入…" : "导入安装包" }}
            </button>
        </form>
        <form
            v-if="selectedIndex !== undefined"
            @submit.prevent="importPackage(true)"
        >
            <label>
                <input
                    v-model="redistributionConfirmed"
                    type="checkbox"
                    required
                    :disabled="importing"
                />
                我确认拥有此套件的再分发权限
            </label>
            <button
                type="submit"
                :disabled="importing || !redistributionConfirmed"
            >
                下载并导入草稿
            </button>
        </form>
        <p v-if="notice" role="status">{{ notice }}</p>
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
