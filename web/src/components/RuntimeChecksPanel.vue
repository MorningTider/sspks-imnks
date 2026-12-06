<script setup lang="ts">
import { formatDateTime } from "../utils/dateTime";
import { onMounted, ref } from "vue";
import {
    listRuntimeChecks,
    recordRuntimeCheck,
    runtimeChecksPath,
    runtimeResultLabels,
    type RuntimeCheck,
} from "../api/runtimeChecks";

const props = defineProps<{
    artifactId: string;
    sha256: string;
    state: string;
}>();
const emit = defineEmits<{ recorded: [] }>();
const records = ref<RuntimeCheck[]>([]);
const firmware = ref("");
const result = ref<RuntimeCheck["result"] | "">("");
const notes = ref("");
const busy = ref(false);
const error = ref("");
const restrictedStates = ["ARCHIVED", "PURGING", "PURGED"];

onMounted(async () => {
    busy.value = true;
    try {
        records.value = (await listRuntimeChecks(props.artifactId)) ?? [];
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法读取实机验证记录。";
    } finally {
        busy.value = false;
    }
});

async function saveCheck() {
    if (busy.value || !result.value || !notes.value.trim()) return;
    busy.value = true;
    error.value = "";
    try {
        const record = await recordRuntimeCheck(props.artifactId, {
            sha256: props.sha256,
            firmware: firmware.value,
            result: result.value,
            notes: notes.value,
        });
        if (record) {
            records.value = [record, ...records.value].slice(0, 50);
            emit("recorded");
        }
        result.value = "";
        notes.value = "";
    } catch (failure) {
        error.value =
            failure instanceof Error
                ? failure.message
                : "无法保存实机验证记录。";
    } finally {
        busy.value = false;
    }
}
</script>

<template>
    <details class="runtime-checks">
        <summary>DS920+ 实机验证</summary>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="!records.length && !busy">暂无实机验证记录。</p>
        <ul v-else class="check-list">
            <li v-for="(record, index) in records" :key="index">
                <strong>{{ runtimeResultLabels[record.result] }}</strong>
                · DSM {{ record.firmware }} · {{ record.actor }} ·
                <time :datetime="record.checkedAt">{{
                    formatDateTime(record.checkedAt)
                }}</time>
                <p>{{ record.notes }}</p>
            </li>
        </ul>
        <form
            v-if="!restrictedStates.includes(state)"
            @submit.prevent="saveCheck"
        >
            <p>
                SHA-256 <code>{{ sha256 }}</code>
            </p>
            <a
                class="button-link secondary"
                :href="runtimeChecksPath(artifactId) + '/file'"
            >
                下载测试包
            </a>
            <label
                >DSM 版本
                <input
                    v-model.trim="firmware"
                    placeholder="7.4-90080"
                    required
                    pattern="7[.][0-9]{1,3}-[0-9]{1,10}"
                    :disabled="busy"
                />
            </label>
            <label
                >验证结果
                <select v-model="result" required :disabled="busy">
                    <option disabled value="">选择实际结果</option>
                    <option
                        v-for="(label, status) in runtimeResultLabels"
                        :key="status"
                        :value="status"
                    >
                        {{ label }}
                    </option>
                </select>
                <small v-if="result === 'INCOMPLETE'">
                    填写已完成和待验证的步骤。通过后才可自动发布。
                </small>
            </label>
            <label
                >实机记录
                <textarea
                    v-model="notes"
                    required
                    maxlength="1000"
                    rows="3"
                    placeholder="填写实际执行的安装、运行或升级步骤及结果"
                    :disabled="busy"
                ></textarea>
            </label>
            <button :disabled="busy || !result || !notes.trim()">
                保存验证结果
            </button>
        </form>
    </details>
</template>

<style scoped>
.runtime-checks {
    margin-top: 16px;
    border: 1px solid var(--admin-border);
    border-radius: 8px;
    padding: 12px;
}
.runtime-checks summary {
    font-weight: 650;
    cursor: pointer;
}
.runtime-checks label {
    display: grid;
    gap: 6px;
    margin-block: 12px;
}
.check-list {
    padding-inline-start: 20px;
    overflow-wrap: anywhere;
}
.check-list p {
    white-space: pre-wrap;
}
</style>
