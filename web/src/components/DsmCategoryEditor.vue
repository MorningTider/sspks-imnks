<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import {
    getDsmCategories,
    saveDsmCategories,
    type DsmCategory,
} from "../api/adminPackages";

const props = defineProps<{ artifactId: string }>();
const options = ref<DsmCategory[]>([]);
const selected = ref<string[]>([]);
const busy = ref(false);
const error = ref("");
const message = ref("");
const changed = computed(() =>
    options.value.some(
        (item) => item.selected !== selected.value.includes(item.id),
    ),
);

async function load() {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
        options.value = await getDsmCategories(props.artifactId);
        selected.value = options.value
            .filter((item) => item.selected)
            .map((item) => item.id);
    } catch (cause) {
        error.value =
            cause instanceof Error ? cause.message : "读取 DSM 分类失败";
    } finally {
        busy.value = false;
    }
}

function resetFeedback() {
    message.value = "";
    error.value = "";
}

async function save() {
    if (busy.value || !changed.value) return;
    busy.value = true;
    resetFeedback();
    try {
        await saveDsmCategories(props.artifactId, selected.value);
        for (const item of options.value) {
            item.selected = selected.value.includes(item.id);
        }
        message.value = selected.value.length
            ? "已保存，请刷新 DSM 套件中心。"
            : "已清除 DSM 分类。";
    } catch (cause) {
        error.value =
            cause instanceof Error ? cause.message : "保存 DSM 分类失败";
    } finally {
        busy.value = false;
    }
}

onMounted(load);
</script>

<template>
    <form class="version-section dsm-categories" @submit.prevent="save">
        <h3>DSM 套件分类</h3>
        <p>
            所有版本共用，可多选。DSM
            根据分类推荐同类套件，具体内容和排序由套件中心决定。
        </p>
        <template v-if="options.length">
            <div class="choices" role="group" aria-label="DSM 套件分类">
                <label v-for="item in options" :key="item.id">
                    <input
                        v-model="selected"
                        type="checkbox"
                        :value="item.id"
                        :disabled="busy"
                        @change="resetFeedback"
                    />
                    {{ item.name }}
                </label>
            </div>
            <div class="actions">
                <button
                    class="secondary"
                    type="submit"
                    :disabled="busy || !changed"
                >
                    {{ busy ? "保存中…" : "保存 DSM 分类" }}
                </button>
                <span role="status">{{
                    message ||
                    (changed && !selected.length
                        ? "保存后将清除所有 DSM 分类。"
                        : "")
                }}</span>
            </div>
        </template>
        <p v-else-if="busy" role="status">正在读取分类…</p>
        <button v-else class="secondary" type="button" @click="load">
            重新读取
        </button>
        <p v-if="error" role="alert">{{ error }}</p>
    </form>
</template>

<style scoped>
.dsm-categories p {
    margin: 0 0 12px;
    color: #546d76;
    line-height: 1.6;
}
.choices {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(8rem, 1fr));
    gap: 8px;
    margin-bottom: 14px;
}
.choices label {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 8px 10px;
    background: white;
    border: 1px solid var(--admin-border);
    border-radius: 6px;
    cursor: pointer;
}
.choices label:has(:checked) {
    border-color: var(--admin-accent);
    background: #e4f4f0;
}
.choices input[type="checkbox"] {
    flex: none;
    width: 16px;
    height: 16px;
    margin: 0;
}
.actions {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
    color: var(--admin-accent);
}
.dsm-categories [role="alert"] {
    margin: 10px 0 0;
    color: #a33232;
}
</style>
