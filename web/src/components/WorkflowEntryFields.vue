<script setup lang="ts">
import { computed } from "vue";
import WorkflowCalendarPicker from "./WorkflowCalendarPicker.vue";
import { calendarDate, defaultCalendar } from "../utils/workflowCalendar";
import type { WorkflowEntry } from "../api/upstreamWorkflow";

const entry = defineModel<WorkflowEntry>({ required: true });
const props = defineProps<{
    roots: { id: string; title: string }[];
    workspace: boolean;
    projectId: string;
    disabled: boolean;
}>();
const emit = defineEmits<{ remove: []; webhook: [] }>();
const webhookPath = computed(
    () =>
        location.origin +
        "/api/public/workflows/" +
        encodeURIComponent(props.projectId) +
        "/runs?entryId=" +
        encodeURIComponent(entry.value.id),
);
function changeMode(event: Event) {
    entry.value.mode = (event.target as HTMLSelectElement)
        .value as WorkflowEntry["mode"];
    if (entry.value.mode === "CRON") entry.value.calendar ??= defaultCalendar();
    entry.value.nextAt = null;
}
function changeCalendar(calendar?: WorkflowEntry["calendar"]) {
    entry.value.calendar = calendar;
    entry.value.nextAt = null;
}
</script>

<template>
    <div class="entry-fields">
        <label
            >触发节点名称
            <input
                v-model.trim="entry.name"
                maxlength="80"
                :disabled="disabled"
            />
        </label>
        <label
            >触发方式
            <select
                :value="entry.mode"
                :disabled="disabled"
                @change="changeMode"
            >
                <option value="MANUAL">手动</option>
                <option value="CRON">定时</option>
                <option value="WEBHOOK">Webhook</option>
            </select>
        </label>
        <label class="entry-check">
            <input
                v-model="entry.enabled"
                type="checkbox"
                :disabled="disabled"
            />
            启用触发
        </label>
        <fieldset>
            <legend>启动节点</legend>
            <label v-for="root in roots" :key="root.id" class="entry-check">
                <input
                    v-model="entry.roots"
                    type="checkbox"
                    :value="root.id"
                    :disabled="disabled"
                />
                {{ root.title }}
            </label>
            <small v-if="!roots.length">先添加没有前置依赖的起始节点。</small>
        </fieldset>
        <template v-if="entry.mode === 'CRON'">
            <WorkflowCalendarPicker
                :model-value="entry.calendar"
                :disabled="disabled"
                fixed
                @update:model-value="changeCalendar"
            />
            <label v-if="!workspace"
                >上游版本
                <select v-model="entry.newVersionOnly" :disabled="disabled">
                    <option :value="true">检测到新版本才运行</option>
                    <option :value="false">每次到点都运行</option>
                </select>
            </label>
            <dl
                v-if="entry.lastCheckedAt || (entry.enabled && entry.nextAt)"
                class="entry-times"
            >
                <template v-if="entry.lastCheckedAt">
                    <dt>上次检查</dt>
                    <dd>
                        {{
                            calendarDate(
                                entry.lastCheckedAt,
                                entry.calendar?.zone,
                            )
                        }}
                    </dd>
                </template>
                <template v-if="entry.enabled && entry.nextAt">
                    <dt>下次检查</dt>
                    <dd>
                        {{ calendarDate(entry.nextAt, entry.calendar?.zone) }}
                    </dd>
                </template>
            </dl>
        </template>
        <template v-if="entry.mode === 'WEBHOOK'">
            <label>Webhook 地址<input :value="webhookPath" readonly /></label>
            <button
                type="button"
                class="secondary"
                :disabled="disabled"
                @click="emit('webhook')"
            >
                管理项目令牌
            </button>
        </template>
        <button
            type="button"
            class="secondary"
            :disabled="disabled"
            @click="emit('remove')"
        >
            移除触发节点
        </button>
    </div>
</template>

<style scoped>
.entry-fields,
.entry-fields label {
    display: grid;
    gap: 8px;
    min-width: 0;
}
.entry-fields {
    gap: 12px;
}
.entry-fields .entry-check {
    display: flex;
    align-items: center;
}
.entry-fields fieldset {
    min-width: 0;
    border: 1px solid #c7d9db;
    border-radius: 8px;
    padding: 8px;
    margin: 0;
    display: grid;
    gap: 6px;
}
.entry-fields input:not([type="checkbox"]),
.entry-fields select {
    width: 100%;
    min-width: 0;
}
.entry-times {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
    gap: 5px 9px;
    font-size: 0.82rem;
    margin: 0;
}
.entry-times dd {
    margin: 0;
}
</style>
