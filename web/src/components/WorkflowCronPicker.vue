<script setup lang="ts">
import { computed, ref } from "vue";
import CronNumberPicker from "./CronNumberPicker.vue";
import {
    cronPresets,
    dateMode,
    readCron,
    writeCron,
    type CronParts,
} from "../utils/workflowCron";

const props = defineProps<{ modelValue: string; disabled: boolean }>();
const emit = defineEmits<{ "update:modelValue": [value: string] }>();
const parts = computed(() => readCron(props.modelValue));
const advanced = ref(!parts.value);
const clocks = [
    {
        field: "hour",
        label: "小时",
        unit: "小时",
        limit: 23,
        step: "*/3",
        single: "9",
    },
    {
        field: "minute",
        label: "分钟",
        unit: "分钟",
        limit: 59,
        step: "*/15",
        single: "0",
    },
] as const;
const dateRules = {
    daily: { day: "*", weekday: "*" },
    workdays: { day: "*", weekday: "1,2,3,4,5" },
    weekend: { day: "*", weekday: "6,7" },
    week: { day: "*", weekday: "1" },
    month: { day: "1", weekday: "*" },
    last: { day: "L", weekday: "*" },
};
function update(fields: Partial<CronParts>) {
    if (parts.value)
        emit("update:modelValue", writeCron({ ...parts.value, ...fields }));
}
function valueOf(event: Event) {
    return (event.target as HTMLInputElement | HTMLSelectElement).value;
}
function changeDate(event: Event) {
    update(dateRules[valueOf(event) as keyof typeof dateRules]);
}
function clockMode(token: string) {
    if (token === "*") return "all";
    return token.startsWith("*/") ? "step" : "select";
}
function changeMode(clock: (typeof clocks)[number], event: Event) {
    const mode = valueOf(event);
    update({
        [clock.field]:
            mode === "step" ? clock.step : mode === "all" ? "*" : clock.single,
    });
}
function usePreset(cron: string) {
    emit("update:modelValue", cron);
    advanced.value = false;
}
function changeExpression(event: Event) {
    emit("update:modelValue", valueOf(event));
}
</script>

<template>
    <div class="cron-picker">
        <div class="presets" role="group" aria-label="常用调度">
            <button
                v-for="preset in cronPresets"
                :key="preset.cron"
                type="button"
                class="secondary"
                :disabled="disabled"
                :aria-pressed="!!parts && writeCron(parts) === preset.cron"
                @click="usePreset(preset.cron)"
            >
                {{ preset.name }}
            </button>
        </div>
        <template v-if="!advanced && parts">
            <label>
                执行日期
                <select
                    :disabled="disabled"
                    :value="dateMode(parts)"
                    @change="changeDate"
                >
                    <option value="daily">每天</option>
                    <option value="workdays">工作日（周一至周五）</option>
                    <option value="weekend">周末</option>
                    <option value="week">指定星期</option>
                    <option value="month">每月指定日期</option>
                    <option value="last">每月最后一天</option>
                </select>
            </label>
            <CronNumberPicker
                v-if="parts.weekday !== '*'"
                label="星期"
                field="weekday"
                :disabled="disabled"
                :model-value="parts.weekday"
                @update:model-value="update({ weekday: $event })"
            />
            <CronNumberPicker
                v-if="dateMode(parts) === 'month'"
                label="日期"
                field="day"
                :disabled="disabled"
                :model-value="parts.day"
                @update:model-value="update({ day: $event })"
            />
            <template v-for="clock in clocks" :key="clock.field">
                <div class="clock-row">
                    <label
                        >{{ clock.label }}
                        <select
                            :disabled="disabled"
                            :value="clockMode(parts[clock.field])"
                            @change="changeMode(clock, $event)"
                        >
                            <option value="all">每{{ clock.unit }}</option>
                            <option value="step">
                                每隔 N {{ clock.unit }}
                            </option>
                            <option value="select">指定{{ clock.unit }}</option>
                        </select>
                    </label>
                    <label v-if="clockMode(parts[clock.field]) === 'step'">
                        间隔{{ clock.unit }}数
                        <select
                            :disabled="disabled"
                            :value="parts[clock.field]"
                            @change="update({ [clock.field]: valueOf($event) })"
                        >
                            <option
                                v-for="n in clock.limit"
                                :key="n"
                                :value="'*/' + n"
                            >
                                {{ n }} {{ clock.unit }}
                            </option>
                        </select>
                    </label>
                </div>
                <CronNumberPicker
                    v-if="clockMode(parts[clock.field]) === 'select'"
                    :label="'选择' + clock.label"
                    :field="clock.field"
                    :disabled="disabled"
                    :model-value="parts[clock.field]"
                    @update:model-value="update({ [clock.field]: $event })"
                />
            </template>
            <small
                v-if="
                    parts.hour.startsWith('*/') || parts.minute.startsWith('*/')
                "
            >
                小时从每天零点起算，分钟从每小时整点起算。需要跨天等间隔执行时，请选「固定间隔」。
            </small>
            <small
                v-if="parts.hour.includes(',') && parts.minute.includes(',')"
            >
                每个选中的小时都会在所有选中的分钟触发。
            </small>
            <details
                class="extra"
                :open="parts.month !== '*' || parts.second !== '0'"
            >
                <summary>限定月份和秒数</summary>
                <label
                    >月份
                    <select
                        :disabled="disabled"
                        :value="parts.month === '*' ? '*' : 'select'"
                        @change="
                            update({
                                month: valueOf($event) === '*' ? '*' : '1',
                            })
                        "
                    >
                        <option value="*">每月</option>
                        <option value="select">指定月份</option>
                    </select>
                </label>
                <CronNumberPicker
                    v-if="parts.month !== '*'"
                    field="month"
                    label="选择月份"
                    :disabled="disabled"
                    :model-value="parts.month"
                    @update:model-value="update({ month: $event })"
                />
                <label
                    >触发秒数
                    <select
                        :disabled="disabled"
                        :value="parts.second"
                        @change="update({ second: valueOf($event) })"
                    >
                        <option v-for="n in 60" :key="n" :value="String(n - 1)">
                            第 {{ n - 1 }} 秒
                        </option>
                    </select>
                </label>
            </details>
            <div class="generated">
                <code>{{ modelValue }}</code>
                <button
                    type="button"
                    class="secondary"
                    @click="advanced = true"
                >
                    高级编辑
                </button>
            </div>
        </template>
        <template v-else>
            <label
                >Cron 表达式
                <input
                    :value="modelValue"
                    :disabled="disabled"
                    maxlength="512"
                    autocomplete="off"
                    spellcheck="false"
                    required
                    placeholder="0 0 */3 * * *"
                    @input="changeExpression"
                />
            </label>
            <small
                >按「秒 分 时 日 月 星期」填写。五段表达式默认在第 0
                秒触发。</small
            >
            <small
                v-if="
                    modelValue.trim().split(/\s+/).length === 6 &&
                    !/^\d+\s/.test(modelValue.trim())
                "
                >调度器每轮结束后等待 5
                秒再检查，密集触发时会跳过错过的轮次。</small
            >
            <button
                type="button"
                class="secondary"
                :disabled="!parts"
                @click="advanced = false"
            >
                返回可视化配置
            </button>
            <small v-if="!parts"
                >当前表达式无法用表单完整表示。可继续手动编辑，或点上方常用计划替换。</small
            >
        </template>
    </div>
</template>

<style scoped>
.cron-picker,
.cron-picker label {
    display: grid;
    gap: 8px;
    min-width: 0;
}
.cron-picker {
    gap: 12px;
    grid-template-columns: minmax(0, 1fr);
}
.clock-row,
.generated,
.presets {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    align-items: center;
}
.clock-row label {
    flex: 1 1 110px;
}
.cron-picker :is(input, select) {
    width: 100%;
    min-width: 0;
}
.cron-picker button {
    font-size: 0.8125rem;
    min-height: 30px;
    padding: 5px 8px;
}
.presets button[aria-pressed="true"] {
    background: #dcf2ed;
    border-color: #9acdc2;
    color: #0b625b;
}
.cron-picker small {
    line-height: 1.5;
    color: #526c76;
}
.generated {
    justify-content: space-between;
    padding: 7px 9px;
    background: #f3f7f7;
    border-radius: 8px;
}
.generated code {
    overflow-wrap: anywhere;
    color: #355862;
}
.extra summary {
    color: #28575b;
    cursor: pointer;
    font-size: 0.875rem;
}
.extra > :not(summary) {
    margin-top: 8px;
}
</style>
