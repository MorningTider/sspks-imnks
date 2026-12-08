<script setup lang="ts">
import PlatformDateTime from "./PlatformDateTime.vue";
import { computed, ref } from "vue";
import type { WorkflowCalendar } from "../api/upstreamWorkflow";
import {
    calendarLabel,
    calendarWeekdays,
    defaultCalendar,
    twoDigits,
} from "../utils/workflowCalendar";

const model = defineModel<WorkflowCalendar | null>();
defineProps<{ interval?: number | null; disabled: boolean; fixed?: boolean }>();

const panel = ref<HTMLDetailsElement>();
const timeSummary = ref<HTMLElement>();
const defaults = defaultCalendar();
const frequencies = [
    { value: "HOURLY", label: "每小时" },
    { value: "DAILY", label: "每天" },
    { value: "WEEKLY", label: "每周" },
    { value: "MONTHLY", label: "每月" },
] as const;
const rule = computed(() =>
    model.value && model.value.frequency !== "PLATFORM"
        ? model.value
        : defaults,
);
const usesCalendar = computed(
    () => model.value && model.value.frequency !== "PLATFORM",
);
const clockLabel = computed(() => {
    const minute = twoDigits(rule.value.minute ?? 0);
    return rule.value.frequency === "HOURLY"
        ? minute + " 分"
        : twoDigits(rule.value.hour ?? 9) + ":" + minute;
});
const commonZones = [
    { id: "Asia/Shanghai", label: "北京时间 · 上海" },
    { id: "UTC", label: "协调世界时 · UTC" },
    { id: "Asia/Tokyo", label: "东京" },
    { id: "Asia/Singapore", label: "新加坡" },
    { id: "Europe/London", label: "伦敦" },
    { id: "America/New_York", label: "纽约" },
    { id: "America/Los_Angeles", label: "洛杉矶" },
];
const otherZones = computed(() =>
    [
        ...new Set([
            rule.value.zone ?? "UTC",
            ...(Intl.supportedValuesOf?.("timeZone") ?? []),
        ]),
    ]
        .filter((zone) => !commonZones.some(({ id }) => zone === id))
        .sort(),
);

function updateRule(fields: Partial<WorkflowCalendar>) {
    model.value = {
        ...rule.value,
        ...fields,
        cron: null,
        nextCheckAt: null,
    };
}

function chooseFrequency(frequency: WorkflowCalendar["frequency"]) {
    if (frequency === rule.value.frequency && usesCalendar.value) return;
    updateRule({
        frequency,
        weekdays: rule.value.weekdays ?? defaults.weekdays,
        monthDay: rule.value.monthDay ?? defaults.monthDay,
        hour: rule.value.hour ?? defaults.hour,
    });
}

function chooseClock(field: "hour" | "minute", event: Event) {
    updateRule({ [field]: Number((event.target as HTMLSelectElement).value) });
}

function closeClock() {
    if (panel.value) panel.value.open = false;
    timeSummary.value?.focus();
}

function chooseWeekday(day: number) {
    const days = new Set(rule.value.weekdays);
    if (days.has(day)) days.delete(day);
    else days.add(day);
    updateRule({ weekdays: [...days].sort((left, right) => left - right) });
}

function chooseWeekdays(days: number[]) {
    updateRule({ weekdays: days });
}

function chooseDate(event: Event) {
    updateRule({ monthDay: Number((event.target as HTMLSelectElement).value) });
}

function chooseZone(event: Event) {
    updateRule({ zone: (event.target as HTMLSelectElement).value });
}

function usePlatform() {
    model.value = { frequency: "PLATFORM" };
}
</script>

<template>
    <div v-if="!usesCalendar" class="calendar-picker">
        <div class="calendar-preview">
            <strong>{{ calendarLabel(model, interval) }}</strong>
        </div>
        <button
            type="button"
            class="secondary"
            :disabled="disabled"
            @click="chooseFrequency('DAILY')"
        >
            选择运行时间
        </button>
    </div>
    <div v-else class="calendar-picker">
        <fieldset class="repeat-options" :disabled="disabled">
            <legend>重复频率</legend>
            <div class="frequency-options">
                <button
                    v-for="frequency in frequencies"
                    :key="frequency.value"
                    type="button"
                    class="secondary"
                    :aria-pressed="rule.frequency === frequency.value"
                    @click="chooseFrequency(frequency.value)"
                >
                    {{ frequency.label }}
                </button>
            </div>
        </fieldset>

        <fieldset
            v-if="rule.frequency === 'WEEKLY'"
            class="repeat-options"
            :disabled="disabled"
        >
            <legend>选择星期</legend>
            <div class="weekday-options">
                <button
                    v-for="(label, index) in calendarWeekdays"
                    :key="label"
                    type="button"
                    class="secondary"
                    :aria-label="'星期' + label"
                    :aria-pressed="rule.weekdays?.includes(index + 1) || false"
                    @click="chooseWeekday(index + 1)"
                >
                    {{ label }}
                </button>
            </div>
            <div class="weekday-presets">
                <button
                    type="button"
                    class="secondary"
                    @click="chooseWeekdays([1, 2, 3, 4, 5])"
                >
                    工作日
                </button>
                <button
                    type="button"
                    class="secondary"
                    @click="chooseWeekdays([6, 7])"
                >
                    周末
                </button>
            </div>
            <small v-if="!rule.weekdays?.length" class="error" role="status">
                请至少选择一天。
            </small>
        </fieldset>
        <label v-if="rule.frequency === 'MONTHLY'">
            每月日期
            <select
                :value="rule.monthDay ?? 1"
                :disabled="disabled"
                @change="chooseDate"
            >
                <option v-for="day in 31" :key="day" :value="day">
                    {{ day }} 日
                </option>
                <option :value="0">最后一天</option>
            </select>
            <small v-if="(rule.monthDay ?? 0) > 28"
                >没有该日期的月份会跳过。</small
            >
        </label>

        <div class="clock-field">
            <span id="workflow-clock-label">
                {{
                    rule.frequency === "HOURLY" ? "每小时的第几分" : "执行时间"
                }}
            </span>
            <details
                ref="panel"
                class="clock-picker"
                @keydown.esc.prevent.stop="closeClock"
            >
                <summary
                    ref="timeSummary"
                    aria-labelledby="workflow-clock-label workflow-clock-value"
                >
                    <span id="workflow-clock-value" class="clock-value">
                        {{ clockLabel }}
                    </span>
                    <span aria-hidden="true" class="clock-icon"></span>
                </summary>
                <div class="clock-panel">
                    <div class="clock-columns">
                        <label v-if="rule.frequency !== 'HOURLY'">
                            小时
                            <select
                                size="5"
                                :value="rule.hour ?? 9"
                                :disabled="disabled"
                                @change="chooseClock('hour', $event)"
                            >
                                <option
                                    v-for="hour in 24"
                                    :key="hour"
                                    :value="hour - 1"
                                >
                                    {{ twoDigits(hour - 1) }}
                                </option>
                            </select>
                        </label>
                        <label>
                            分钟
                            <select
                                size="5"
                                :value="rule.minute ?? 0"
                                :disabled="disabled"
                                @change="chooseClock('minute', $event)"
                            >
                                <option
                                    v-for="minute in 60"
                                    :key="minute"
                                    :value="minute - 1"
                                >
                                    {{ twoDigits(minute - 1) }}
                                </option>
                            </select>
                        </label>
                    </div>
                    <button type="button" class="secondary" @click="closeClock">
                        完成
                    </button>
                </div>
            </details>
        </div>

        <label>
            时区
            <select
                :value="rule.zone"
                :disabled="disabled"
                @change="chooseZone"
            >
                <optgroup label="常用时区">
                    <option
                        v-for="zone in commonZones"
                        :key="zone.id"
                        :value="zone.id"
                    >
                        {{ zone.label }}
                    </option>
                </optgroup>
                <optgroup v-if="otherZones.length" label="其他时区">
                    <option
                        v-for="zone in otherZones"
                        :key="zone"
                        :value="zone"
                    >
                        {{ zone }}
                    </option>
                </optgroup>
            </select>
        </label>

        <div class="calendar-preview" aria-live="polite">
            <strong>{{ calendarLabel(rule) }}</strong>
            <small v-if="rule.nextCheckAt">
                下次 · <PlatformDateTime :value="rule.nextCheckAt" />
            </small>
        </div>
        <button
            type="button"
            v-if="!fixed"
            class="secondary calendar-platform"
            :disabled="disabled"
            @click="usePlatform"
        >
            改用平台调度
        </button>
    </div>
</template>

<style scoped>
.calendar-picker,
.calendar-picker label,
.clock-field {
    display: grid;
    gap: 8px;
}
.calendar-picker {
    gap: 16px;
}
.calendar-picker label select {
    width: 100%;
    min-width: 0;
}
.repeat-options {
    min-width: 0;
    border: 0;
    padding: 0;
    margin: 0;
}
.repeat-options legend {
    padding: 0;
    margin-bottom: 8px;
}
.frequency-options,
.weekday-options {
    display: grid;
    grid-auto-columns: minmax(0, 1fr);
    grid-auto-flow: column;
    gap: 3px;
}
.frequency-options {
    border: 1px solid #c8dbdc;
    border-radius: 9px;
    padding: 3px;
    background: #f3f7f7;
}
.frequency-options button,
.weekday-options button {
    border: 1px solid transparent;
    border-radius: 6px;
    padding: 6px 0;
    background: transparent;
    color: #355862;
    font-size: 0.8125rem;
}
.weekday-options button {
    border-color: #c8dbdc;
}
.frequency-options button:not([aria-pressed="true"]):hover,
.weekday-options button:not([aria-pressed="true"]):hover {
    background: #eaf4f3;
}
.frequency-options button[aria-pressed="true"],
.weekday-options button[aria-pressed="true"] {
    background: #dcf2ed;
    color: #0b625b;
    border-color: #9acdc2;
    font-weight: 700;
}
.weekday-presets {
    display: flex;
    flex-wrap: wrap;
    gap: 5px;
    margin-top: 5px;
}
.weekday-presets button {
    min-height: 26px;
    padding: 3px 7px;
    font-size: 0.75rem;
}
.clock-picker {
    border: 1px solid #c3d8d9;
    border-radius: 8px;
    background: #fff;
}
.clock-picker summary {
    list-style: none;
    cursor: pointer;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 9px 12px;
    border-radius: 8px;
}
.clock-picker summary::-webkit-details-marker {
    display: none;
}
.clock-value {
    font-weight: 650;
    font-variant-numeric: tabular-nums;
}
.clock-icon {
    position: relative;
    width: 15px;
    height: 15px;
    border: 1.5px solid #59777e;
    border-radius: 50%;
}
.clock-icon::after {
    content: "";
    position: absolute;
    top: 2px;
    left: 6px;
    width: 3px;
    height: 5px;
    border-left: 1.5px solid #59777e;
    border-bottom: 1.5px solid #59777e;
}
.clock-panel {
    display: grid;
    gap: 10px;
    padding: 10px;
    border-top: 1px solid #e1eaea;
}
.clock-panel button {
    justify-self: end;
}
.clock-columns {
    display: flex;
    gap: 8px;
}
.clock-columns label {
    flex: 1;
    color: #526c76;
    font-size: 0.8125rem;
}
.clock-columns select {
    padding: 4px;
    font-variant-numeric: tabular-nums;
    background: #f8fbfb;
}
.clock-columns option {
    text-align: center;
    padding: 3px;
}
.calendar-preview {
    display: grid;
    gap: 4px;
    padding: 10px 12px;
    border-radius: 8px;
    background: #eaf6f3;
    color: #1e5659;
}
.calendar-preview small {
    color: #3f666a;
    font-variant-numeric: tabular-nums;
}
.clock-columns option:checked {
    box-shadow: inset 0 0 0 20px #dcf2ed;
    color: #0b625b;
}
.calendar-picker button.calendar-platform {
    justify-self: start;
    min-height: 28px;
    padding: 0;
    border: 0;
    background: transparent;
    color: #376a68;
    font-size: 0.8125rem;
    text-decoration: underline;
    text-underline-offset: 3px;
}
.calendar-picker button.calendar-platform:hover {
    background: transparent;
    color: #0b625b;
}
</style>
