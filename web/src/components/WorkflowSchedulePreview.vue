<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import {
    platformScheduleStatus,
    previewSchedule,
    type PlatformScheduleStatus,
    type WorkflowCalendar,
} from "../api/upstreamWorkflow";
import { calendarError, calendarLabel } from "../utils/workflowCalendar";

const props = defineProps<{
    calendar?: WorkflowCalendar | null;
    interval?: number | null;
    nextAt?: number | null;
}>();
const preview = ref<number[]>([]);
const platform = ref<PlatformScheduleStatus | null>(null);
const error = ref("");
const busy = ref(false);
const legacy = computed(() => !props.calendar && !!props.interval);
const rule = computed(() => {
    const calendar = props.calendar;
    if (!calendar || calendar.frequency === "PLATFORM") return null;
    return { ...calendar, nextCheckAt: calendar.nextCheckAt ?? props.nextAt };
});
const validation = computed(() => calendarError(rule.value));
const zone = computed(() => rule.value?.zone ?? platform.value?.zone);
const dates = computed(() => {
    if (!preview.value.length) return [];
    const formatter = new Intl.DateTimeFormat("sv-SE", {
        timeZone: zone.value,
        dateStyle: "short",
        timeStyle: "medium",
    });
    return preview.value.map((time) => ({
        iso: new Date(time).toISOString(),
        text: formatter.format(time),
    }));
});

async function loadPreview(
    calendar: WorkflowCalendar | null,
    signal: AbortSignal,
) {
    try {
        if (calendar) {
            const times = await previewSchedule(calendar, signal);
            if (!times?.length) throw new Error("未获取到触发时间。");
            if (!signal.aborted) preview.value = times;
            return;
        }
        const status = await platformScheduleStatus(signal);
        if (signal.aborted) return;
        if (!status) throw new Error("未获取到平台调度计划。");
        platform.value = status;
        if (status.enabled && status.nextCheckAt) {
            preview.value = [status.nextCheckAt];
        }
    } catch (failure) {
        if (!signal.aborted) {
            error.value =
                failure instanceof Error
                    ? failure.message
                    : "无法预览调度计划。";
        }
    } finally {
        if (!signal.aborted) busy.value = false;
    }
}

// 预览使用调度器的同一套规则。编辑时只接受最后一次请求的结果。
onMounted(() => {
    watch(
        [rule, legacy],
        ([calendar, oldInterval], _, onCleanup) => {
            preview.value = [];
            platform.value = null;
            error.value = "";
            busy.value = !oldInterval && !validation.value;
            if (!busy.value) return;
            const controller = new AbortController();
            const timer = window.setTimeout(
                () => loadPreview(calendar, controller.signal),
                calendar ? 300 : 0,
            );
            onCleanup(() => {
                clearTimeout(timer);
                controller.abort();
            });
        },
        { immediate: true },
    );
});
</script>

<template>
    <div class="calendar-preview" aria-live="polite" :aria-busy="busy">
        <strong>{{ calendarLabel(calendar, interval) }}</strong>
        <small v-if="validation || error" class="error">{{
            validation || error
        }}</small>
        <small v-else-if="busy">正在读取调度计划…</small>
        <template v-else-if="platform">
            <small v-if="platform.enabled"
                >上游检查 · {{ platform.cron }}</small
            >
            <small v-else class="error"
                >平台上游检查已停用，本入口不会自动检测。</small
            >
            <small>在「构建与上游 → 定时检查与发现」查看或修改。</small>
        </template>
        <template v-if="dates.length">
            <small>{{ rule ? "预计触发时间" : "下次触发" }} · {{ zone }}</small>
            <time v-for="date in dates" :key="date.iso" :datetime="date.iso">
                {{ date.text }}
            </time>
        </template>
    </div>
</template>

<style scoped>
.calendar-preview {
    display: grid;
    gap: 4px;
    padding: 10px 12px;
    border-radius: 8px;
    background: #eaf6f3;
    color: #1e5659;
    overflow-wrap: anywhere;
}
.calendar-preview small:not(.error),
.calendar-preview time {
    color: #3f666a;
    font-size: 0.8125rem;
    font-variant-numeric: tabular-nums;
}
</style>
