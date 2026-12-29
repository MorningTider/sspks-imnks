<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from "vue";
import {
    addMonitor,
    existingProjects,
    inspectMonitor,
    type MonitorDraft,
} from "../api/monitorBatch";
import { requestErrorCode } from "../api/request";
import {
    identity,
    readMonitorPlan,
    maxMonitorBytes,
} from "../utils/monitorBatch";

interface Row {
    draft: MonitorDraft;
    id?: string;
    status:
        | "待登记"
        | "已接入"
        | "清单内重复"
        | "正在登记"
        | "正在分析"
        | "登记失败"
        | "已登记，分析失败"
        | "已分析";
    detail?: string;
}

const emit = defineEmits<{ created: [] }>();
const rows = ref<Row[]>([]);
const content = ref("");
const busy = ref(false);
const error = ref("");
let stop = false;
onBeforeUnmount(() => {
    stop = true;
});
watch(
    content,
    () => {
        rows.value = [];
        error.value = "";
    },
    { flush: "sync" },
);
function pending(row: Row) {
    return (
        row.status === "待登记" ||
        row.status === "登记失败" ||
        row.status === "已登记，分析失败"
    );
}
const remaining = computed(() => rows.value.filter(pending).length);
const registered = computed(() => rows.value.filter((row) => row.id).length);
function message(e: unknown) {
    return e instanceof Error ? e.message : "操作失败，请稍后重试。";
}
async function loadFile(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file || busy.value) return;
    input.value = "";
    content.value = "";
    busy.value = true;
    try {
        if (file.size > maxMonitorBytes)
            throw new Error("清单不能超过 64 KiB。");
        content.value = await file.text();
    } catch (e) {
        error.value = message(e);
    } finally {
        busy.value = false;
    }
}
async function preview() {
    if (busy.value) return;
    busy.value = true;
    rows.value = [];
    error.value = "";
    try {
        const drafts = readMonitorPlan(content.value);
        const projects = await existingProjects();
        if (!projects) throw new Error("读取项目失败。");
        const existing = new Set(projects.map((p) => identity(p.repository)));
        const seen = new Set<string>();
        rows.value = drafts.map((draft) => {
            const key = identity(draft.repository);
            const status = existing.has(key)
                ? "已接入"
                : seen.has(key)
                  ? "清单内重复"
                  : "待登记";
            seen.add(key);
            return { draft, status };
        });
    } catch (e) {
        error.value = message(e);
    } finally {
        busy.value = false;
    }
}
async function apply() {
    if (busy.value || !remaining.value) return;
    busy.value = true;
    let created = false;
    try {
        for (const row of rows.value) {
            if (stop) break;
            if (!pending(row)) continue;
            row.detail = "";
            try {
                if (!row.id) {
                    row.status = "正在登记";
                    const project = await addMonitor(row.draft);
                    if (!project?.id)
                        throw new Error(
                            "未收到项目编号，请先刷新项目列表核对。",
                        );
                    row.id = project.id;
                    created = true;
                }
                if (stop) break;
                row.status = "正在分析";
                row.detail = await inspectMonitor(row.id);
                row.status = "已分析";
            } catch (e) {
                if (!row.id && requestErrorCode(e) === "0030083") {
                    row.status = "已接入";
                    continue;
                }
                row.status = row.id ? "已登记，分析失败" : "登记失败";
                row.detail = message(e);
            }
        }
    } finally {
        busy.value = false;
        if (created) emit("created");
    }
}
</script>

<template>
    <details class="git-help batch">
        <summary>批量接入 · 定时检查版本</summary>
        <p>
            上传或粘贴公开仓库清单。确认后每小时检查版本，并立即分析一次固定提交。已有项目保持原配置。首次分析失败仍保留检查计划。
        </p>
        <p>
            此步骤不会构建或发布。核对模板和依赖后，从项目行的「接入设置」配置构建与审批。
        </p>
        <label
            >选择 JSON 文件（最多 50 项，64 KiB）<input
                type="file"
                accept=".json,application/json"
                :disabled="busy"
                @change="loadFile"
        /></label>
        <label
            >版本检测清单<textarea
                rows="4"
                v-model="content"
                :disabled="busy"
                spellcheck="false"
                placeholder='[{"name":"项目名","repository":"https://github.com/owner/repo","source":"RELEASE","minute":15}]'
            ></textarea>
        </label>
        <button
            type="button"
            class="secondary"
            :disabled="busy || !content.trim()"
            @click="preview"
        >
            预览清单
        </button>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <template v-if="rows.length">
            <p role="status">
                共 {{ rows.length }} 项 · 本次已登记 {{ registered }} 项 ·
                待处理 {{ remaining }} 项
            </p>
            <ol>
                <li v-for="(row, i) in rows" :key="i">
                    <strong>{{ row.draft.name }}</strong> ·
                    {{ row.draft.source }} {{ row.draft.prefix }}
                    {{ row.draft.assetPattern }} · 每小时第
                    {{ row.draft.minute }} 分
                    <div>{{ row.draft.repository }}</div>
                    <div :class="{ error: row.status.includes('失败') }">
                        {{ row.status }} {{ row.detail }}
                    </div>
                </li>
            </ol>
            <button
                v-if="busy || remaining"
                type="button"
                :disabled="busy"
                @click="apply"
            >
                {{
                    busy
                        ? "正在处理…"
                        : registered
                          ? "重试未完成项"
                          : "确认登记并分析"
                }}
            </button>
        </template>
    </details>
</template>

<style scoped>
.batch label {
    display: grid;
    gap: 6px;
    margin: 12px 0;
    min-width: 0;
}
.batch textarea,
.batch input {
    max-width: 100%;
    min-width: 0;
    width: 100%;
}
.batch ol {
    max-height: 22rem;
    overflow: auto;
    padding-left: 1.6rem;
}
.batch li {
    padding: 0.6rem 0.3rem;
    overflow-wrap: anywhere;
    border-bottom: 1px solid var(--border, #d6e2e4);
}
</style>
