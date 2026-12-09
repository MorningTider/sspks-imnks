<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    listExternalSourceConfigurations,
    loadExternalCatalogMatrix,
    type CatalogTarget,
    type ExternalSourceConfiguration,
} from "../api/externalSources";
import type { WorkflowScriptValues } from "../api/upstreamWorkflow";

const values = defineModel<WorkflowScriptValues | null>();
const useDownloadToken = defineModel<boolean>("useDownloadToken");
const emit = defineEmits<{ sourceChange: [] }>();
const sources = ref<ExternalSourceConfiguration[]>([]);
const targets = ref<CatalogTarget[]>([]);
const sourceError = ref("");
const targetError = ref("");

function input(name: string) {
    const value = values.value?.inputs.find(
        (item) => item.name === name,
    )?.literal;
    return typeof value === "string" ? value : "";
}

function setInputs(fields: Record<string, string>) {
    const next = (values.value?.inputs ?? []).filter(
        ({ name }) => !(name in fields),
    );
    for (const [name, literal] of Object.entries(fields)) {
        if (literal) next.push({ name, type: "STRING", literal });
    }
    values.value = { inputs: next, outputs: [] };
}

const sourceId = computed({
    get: () => input("sourceId"),
    set(id: string) {
        const source = sources.value.find((item) => item.id === id);
        setInputs({
            sourceId: source?.id ?? "",
            sourceUrl: source?.url ?? "",
            unique: "",
            arch: "",
            firmware: "",
        });
        emit("sourceChange");
    },
});
const packageId = computed({
    get: () => input("packageId"),
    set: (value: string) => setInputs({ packageId: value }),
});

function targetKey(target: CatalogTarget) {
    return JSON.stringify([target.unique, target.arch, target.firmware]);
}

const targetKeyValue = computed({
    get: () =>
        targetKey({
            unique: input("unique"),
            arch: input("arch"),
            firmware: input("firmware"),
        }),
    set(key: string) {
        const target = targets.value.find((item) => targetKey(item) === key);
        if (target)
            setInputs({
                unique: target.unique,
                arch: target.arch,
                firmware: target.firmware,
            });
    },
});
const changedSource = computed(() =>
    sources.value.some(
        (source) =>
            source.id === sourceId.value && source.url !== input("sourceUrl"),
    ),
);

function confirmCurrentSource() {
    sourceId.value = sourceId.value;
}

onMounted(async () => {
    try {
        sources.value = (await listExternalSourceConfigurations()) ?? [];
    } catch (failure) {
        sourceError.value =
            failure instanceof Error ? failure.message : "无法加载第三方套件源";
    }
});

watch(
    sourceId,
    async (id, _, onCleanup) => {
        let current = true;
        onCleanup(() => {
            current = false;
        });
        targets.value = [];
        targetError.value = "";
        if (!id) return;
        try {
            const matrix = await loadExternalCatalogMatrix(id);
            if (current) targets.value = matrix ?? [];
        } catch (failure) {
            if (current)
                targetError.value =
                    failure instanceof Error
                        ? failure.message
                        : "无法加载 DSM 目标";
        }
    },
    { immediate: true },
);
</script>

<template>
    <label
        >第三方套件源
        <select aria-label="第三方套件源" v-model="sourceId">
            <option value="">选择已保存的套件源</option>
            <option v-for="item in sources" :key="item.id" :value="item.id">
                {{ item.name }}
            </option>
        </select>
    </label>
    <p v-if="sourceError || targetError" class="error" role="alert">
        {{ sourceError || targetError }}
    </p>
    <p v-else-if="!sources.length">
        请先在「第三方套件源」保存来源和 DSM 目标。
    </p>
    <button
        v-if="changedSource"
        type="button"
        class="secondary"
        @click="confirmCurrentSource"
    >
        来源地址已变更，使用新地址
    </button>
    <label
        >DSM 目标
        <select
            v-model="targetKeyValue"
            :disabled="!targets.length || changedSource"
        >
            <option value="" disabled>选择机型、架构和 DSM 版本</option>
            <option
                v-for="item in targets"
                :key="targetKey(item)"
                :value="targetKey(item)"
            >
                {{ item.arch }} · {{ item.firmware }} · {{ item.unique }}
            </option>
        </select>
    </label>
    <label class="schedule-switch">
        <input
            v-model="useDownloadToken"
            type="checkbox"
            :disabled="!sourceId || changedSource"
        />
        下载时使用该套件源的令牌
    </label>
    <label
        >套件标识
        <input
            v-model.trim="packageId"
            maxlength="128"
            placeholder="例如 ffmpeg8"
    /></label>
</template>
