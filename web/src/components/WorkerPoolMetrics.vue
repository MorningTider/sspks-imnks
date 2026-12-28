<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { PoolSample, PoolStatistics } from "../api/buildEnvironment";
import { formatDateTime, formatElapsedTime } from "../utils/dateTime";
import {
    capacity,
    percent,
    poolRate,
    poolTrend,
} from "../utils/workerResources";
import {
    metricAxis,
    nearestSample,
    ranges,
    sampleWindow,
    type SampleRange,
} from "../utils/workerMetrics";

const props = defineProps<{
    stats: PoolStatistics;
    samples: PoolSample[];
    stale: boolean;
}>();

function count(n: number) {
    return n + " 个";
}
const lines = [
    ["running", "实际进程", count, "#087b74"],
    ["busy", "繁忙实例", count, "#3168ba"],
    ["cpuPercent", "主机 CPU", percent, "#3e65ad"],
    ["availableBytes", "主机可用内存", capacity, "#0b8071"],
    ["freeBytes", "可用磁盘", capacity, "#247693"],
    ["dockerUsedBytes", "Docker 内存占用", capacity, "#6953a6"],
] as const;

const range = ref<SampleRange>(0);
const pinned = ref<number>();
const hovering = ref<number>();
const visible = computed(() => sampleWindow(props.samples, range.value));
const latest = computed(() => visible.value.at(-1));
const selected = computed(
    () =>
        visible.value.find(
            (sample) => sample.at === (pinned.value ?? hovering.value),
        ) ?? latest.value,
);
const index = computed(() =>
    selected.value ? visible.value.indexOf(selected.value) : -1,
);
const span = computed(() =>
    latest.value ? latest.value.at - visible.value[0].at : 0,
);
const cursor = computed(() =>
    selected.value && span.value
        ? ((selected.value.at - visible.value[0].at) / span.value) * 100
        : 50,
);
const ticks = computed(() => {
    if (!visible.value.length) return [];
    const start = visible.value[0].at;
    const positions =
        span.value === 0
            ? [50]
            : span.value < 240000 || span.value >= 86400000
              ? [0, 50, 100]
              : [0, 25, 50, 75, 100];
    return positions.map((position) => ({
        position,
        text: formatDateTime(start + (span.value * position) / 100).slice(
            span.value >= 86400000 ? 5 : 11,
            span.value < 120000 ? 19 : 16,
        ),
    }));
});

function showLatest() {
    pinned.value = hovering.value = undefined;
}
function pinSample(at: number) {
    pinned.value = at;
    hovering.value = undefined;
}
function setRange(minutes: SampleRange) {
    range.value = minutes;
    showLatest();
}
// 刷新保留同一时间点。记录移出保留窗口后恢复跟随最新采样。
watch(visible, (samples) => {
    if (
        !samples.some(
            (sample) => sample.at === (pinned.value ?? hovering.value),
        )
    )
        showLatest();
});
function sampleAt(event: MouseEvent) {
    const bounds = (event.currentTarget as HTMLElement).getBoundingClientRect();
    return nearestSample(
        visible.value,
        (event.clientX - bounds.left) / bounds.width,
    );
}
function hover(event: PointerEvent) {
    if (pinned.value == null && event.pointerType !== "touch")
        hovering.value = sampleAt(event)?.at;
}
function stopHover() {
    hovering.value = undefined;
}
function toggleSample(event: MouseEvent) {
    const point = sampleAt(event);
    if (point) {
        if (point.at === pinned.value) showLatest();
        else pinSample(point.at);
    }
}
function navigate(event: KeyboardEvent) {
    const last = visible.value.length - 1;
    let next = index.value;
    switch (event.key) {
        case "ArrowLeft":
        case "ArrowDown":
            next--;
            break;
        case "ArrowRight":
        case "ArrowUp":
            next++;
            break;
        case "Home":
            next = 0;
            break;
        case "End":
            next = last;
            break;
        case "Escape":
            showLatest();
            return;
        case " ":
        case "Enter":
            if (pinned.value != null) {
                event.preventDefault();
                showLatest();
                return;
            }
            break;
        default:
            return;
    }
    event.preventDefault();
    pinSample(visible.value[Math.max(0, Math.min(last, next))].at);
}

const charts = computed(() => {
    const samples = visible.value;
    if (!samples.length) return [];
    return lines.map(([key, label, format, color]) => {
        const { maximum, steps } = metricAxis(samples, key);
        const graph = poolTrend(samples, key, samples[0].at, maximum);
        const axis = Array.from({ length: steps + 1 }, (_, i) => ({
            position: (i * 100) / steps,
            text: format((maximum * i) / steps),
        }));
        return {
            key,
            label,
            color,
            format,
            maximum,
            axis,
            graph,
            peak: graph ? format(graph.peak) : "未上报",
        };
    });
});
const readings = computed(() =>
    charts.value.map((chart) => {
        const value = selected.value?.[chart.key];
        return {
            ...chart,
            text: value == null ? "未上报" : chart.format(value),
            height: value == null ? undefined : (value * 100) / chart.maximum,
        };
    }),
);
</script>

<template>
    <section class="pool-metrics" aria-label="运行统计与资源趋势">
        <div class="summary-block">
            <div class="block-heading">
                <h4>实例池累计</h4>
                <span v-if="stale" class="warn">上次同步数据</span>
            </div>
            <dl>
                <div>
                    <dt>启动成功率</dt>
                    <dd>{{ poolRate(stats.starts, stats.startupFailures) }}</dd>
                    <dd class="note">
                        成功 {{ stats.starts }} 次 · 失败
                        {{ stats.startupFailures }} 次
                    </dd>
                </div>
                <div>
                    <dt>平均启动耗时</dt>
                    <dd>{{ formatElapsedTime(stats.averageStartupMillis) }}</dd>
                    <dd class="note">截至首次上报进程号</dd>
                </div>
                <div>
                    <dt>构建平均排队时间</dt>
                    <dd>{{ formatElapsedTime(stats.averageQueueMillis) }}</dd>
                    <dd class="note">仅统计本池已领取的构建</dd>
                </div>
                <div>
                    <dt>自动恢复</dt>
                    <dd>{{ stats.recoveries }} 次</dd>
                    <dd class="note">已销毁 {{ stats.destroyed }} 个实例</dd>
                </div>
            </dl>
        </div>
        <div class="trend-heading">
            <div>
                <h4>资源趋势</h4>
                <p v-if="latest">
                    {{ visible.length }} 个采样点 · 北京时间 · 范围截至{{
                        stale ? "上次" : "最新"
                    }}采样
                </p>
            </div>
            <div
                v-if="latest"
                class="ranges"
                role="group"
                aria-label="趋势时间范围"
            >
                <button
                    v-for="minutes in ranges"
                    :key="minutes"
                    type="button"
                    class="secondary"
                    :aria-pressed="range === minutes"
                    @click="setRange(minutes)"
                >
                    {{
                        minutes === 0
                            ? "全部"
                            : minutes === 60
                              ? "1 小时"
                              : minutes + " 分钟"
                    }}
                </button>
            </div>
        </div>
        <p v-if="!selected" class="no-data">
            暂无资源采样，主机上报后自动更新。
        </p>
        <template v-else>
            <div class="inspection">
                <span
                    >{{
                        pinned != null
                            ? "已固定"
                            : hovering != null
                              ? "查看采样"
                              : stale
                                ? "上次采样"
                                : "最新采样"
                    }}
                    <time>{{ formatDateTime(selected.at) }}</time>
                </span>
                <button
                    v-if="pinned != null"
                    type="button"
                    class="secondary"
                    @click="showLatest"
                >
                    取消固定
                </button>
                <span class="help"
                    >点击或用方向键固定采样，Esc 取消。缺测时折线断开。</span
                >
            </div>
            <div class="charts">
                <figure
                    v-for="chart in readings"
                    :key="chart.key"
                    :style="{ '--line': chart.color }"
                >
                    <figcaption>
                        <h5>{{ chart.label }}</h5>
                        <strong>{{ chart.text }}</strong>
                        <span v-if="chart.graph">峰值 {{ chart.peak }}</span>
                    </figcaption>
                    <div v-if="chart.graph" class="chart">
                        <div class="axis" aria-hidden="true">
                            <span
                                v-for="tick in chart.axis"
                                :key="tick.position"
                                :style="{ bottom: tick.position + '%' }"
                                >{{ tick.text }}</span
                            >
                        </div>
                        <div
                            class="plot"
                            role="slider"
                            tabindex="0"
                            :aria-label="
                                chart.label +
                                '趋势，选中值 ' +
                                chart.text +
                                '，峰值 ' +
                                chart.peak
                            "
                            aria-valuemin="1"
                            :aria-valuemax="visible.length"
                            :aria-valuenow="index + 1"
                            :aria-valuetext="
                                formatDateTime(selected.at) + ' ' + chart.text
                            "
                            :style="{ '--cursor': cursor + '%' }"
                            @keydown="navigate"
                            @pointermove="hover"
                            @pointerleave="stopHover"
                            @click="toggleSample"
                        >
                            <span
                                class="gridline"
                                v-for="tick in chart.axis"
                                :key="tick.position"
                                :style="{ bottom: tick.position + '%' }"
                            ></span>
                            <svg
                                aria-hidden="true"
                                viewBox="3 3 234 42"
                                preserveAspectRatio="none"
                            >
                                <path
                                    :d="chart.graph.path"
                                    stroke="var(--line)"
                                    stroke-width="2.25"
                                    vector-effect="non-scaling-stroke"
                                    stroke-linecap="round"
                                    stroke-linejoin="round"
                                    fill="none"
                                />
                            </svg>
                            <span
                                class="cursor"
                                :class="{
                                    tracking:
                                        pinned != null || hovering != null,
                                }"
                            >
                                <span
                                    v-if="chart.height != null"
                                    class="point"
                                    :style="{ bottom: chart.height + '%' }"
                                ></span>
                            </span>
                            <span
                                class="clock"
                                v-if="pinned != null || hovering != null"
                            >
                                {{ formatDateTime(selected.at).slice(11) }}
                            </span>
                        </div>
                        <div class="timeline" aria-hidden="true">
                            <span
                                v-for="tick in ticks"
                                :key="tick.position"
                                :style="{ left: tick.position + '%' }"
                                >{{ tick.text }}</span
                            >
                        </div>
                    </div>
                    <p v-else class="no-data">此指标暂无采样</p>
                </figure>
            </div>
        </template>
        <div class="summary-block">
            <div class="block-heading">
                <h4>缓存与清理</h4>
                <span>本次管理进程启动以来</span>
            </div>
            <dl>
                <div>
                    <dt>缓存命中率</dt>
                    <dd>{{ poolRate(stats.cacheHits, stats.cacheMisses) }}</dd>
                    <dd class="note">
                        命中 {{ stats.cacheHits ?? "—" }} · 未命中
                        {{ stats.cacheMisses ?? "—" }}
                    </dd>
                </div>
                <div>
                    <dt>已回收缓存</dt>
                    <dd>{{ capacity(stats.cacheBytesRemoved) }}</dd>
                    <dd class="note">按已删除文件的逻辑大小统计</dd>
                </div>
                <div>
                    <dt>已清理容器</dt>
                    <dd>{{ stats.containersRemoved ?? "未上报" }}</dd>
                    <dd class="note">
                        已清理目录 {{ stats.directoriesRemoved ?? "—" }}
                    </dd>
                </div>
                <div>
                    <dt>{{ stale ? "上次待清理实例" : "当前待清理实例" }}</dt>
                    <dd :class="{ warn: stats.cleanupPending }">
                        {{ stats.cleanupPending ?? "未上报" }}
                    </dd>
                    <dd class="note" :class="{ warn: stats.cleanupErrors }">
                        清理异常 {{ stats.cleanupErrors ?? "—" }}
                    </dd>
                </div>
            </dl>
            <p>
                命中率统计固定提交、下载文件、依赖和项目构建层。跳过缓存的操作不计入。
            </p>
        </div>
    </section>
</template>

<style scoped>
.pool-metrics {
    container-type: inline-size;
    min-width: 0;
    --muted: #546c78;
    color: var(--muted);
    font-size: 13px;
    font-variant-numeric: tabular-nums;
    line-height: 1.5;
}
.pool-metrics p,
.note {
    font-size: 12px;
    margin: 0;
    color: var(--muted);
}
.summary-block,
figure {
    padding: 18px 20px;
    border: 1px solid var(--admin-border);
    background: white;
    border-radius: 10px;
}
.summary-block:last-child {
    margin-top: 18px;
}
.block-heading,
.trend-heading,
.inspection,
figcaption {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px 12px;
}
h4,
h5 {
    color: var(--admin-ink);
    margin: 0;
    font-size: 15px;
    font-weight: 650;
}
.block-heading span {
    font-size: 12px;
}
dl,
.charts {
    display: grid;
    gap: 14px;
    grid-template-columns: repeat(2, minmax(0, 1fr));
}
dl {
    grid-template-columns: repeat(4, minmax(0, 1fr));
    margin: 14px 0 0;
}
dl div {
    min-width: 0;
    overflow-wrap: anywhere;
}
dd {
    color: var(--admin-ink);
    margin: 4px 0;
    font-size: 20px;
    font-weight: 650;
    line-height: 1.35;
}
.note {
    font-weight: 400;
}
dd.warn,
.warn {
    color: #a0470b;
}
.summary-block p {
    margin-top: 12px;
}
.trend-heading {
    justify-content: space-between;
    margin: 24px 0 12px;
}
.trend-heading h4 {
    font-size: 17px;
}
.trend-heading p {
    margin-top: 3px;
}
.ranges {
    display: flex;
    flex-wrap: wrap;
    gap: 2px;
    background: #eef4f4;
    border-radius: 8px;
    padding: 3px;
}
.pool-metrics button.secondary {
    min-height: 32px;
    padding: 5px 10px;
    background: transparent;
    border-color: transparent;
    font-size: 13px;
    font-weight: 550;
    color: #37545c;
}
.pool-metrics button.secondary:hover {
    background: #e2f2ef;
}
.ranges button.secondary[aria-pressed="true"] {
    background: white;
    color: var(--admin-accent);
    box-shadow: 0 1px 3px #183b431c;
    font-weight: 650;
}
.inspection {
    min-height: 36px;
    gap: 4px 8px;
    margin-bottom: 10px;
}
.inspection time {
    margin-left: 4px;
    color: var(--admin-ink);
}
.inspection button.secondary {
    color: var(--admin-accent);
    padding: 2px 6px;
    min-height: 28px;
}
.help {
    margin-left: auto;
    font-size: 12px;
}
figure {
    min-width: 0;
    margin: 0;
}
figcaption {
    gap: 4px 12px;
}
h5 {
    display: inline-flex;
    align-items: center;
    gap: 8px;
    font-size: 14px;
}
h5::before {
    content: "";
    background: var(--line);
    height: 10px;
    width: 10px;
    border-radius: 50%;
}
figcaption strong {
    font-size: 18px;
    color: var(--admin-ink);
    font-weight: 650;
}
figcaption span {
    margin-left: auto;
    font-size: 12px;
}
.chart {
    display: grid;
    grid-template-columns: max-content minmax(0, 1fr);
    gap: 12px;
    padding: 32px 6px 0 0;
    line-height: 1;
    font-size: 12px;
}
.axis,
.timeline,
.plot {
    position: relative;
}
.axis {
    display: grid;
    height: 152px;
    text-align: right;
}
.axis span {
    grid-area: 1/1;
    align-self: end;
    position: relative;
    transform: translateY(50%);
    white-space: nowrap;
}
.plot {
    cursor: crosshair;
    touch-action: pan-y;
    user-select: none;
}
.plot:focus-visible {
    outline: 2px solid var(--admin-accent);
    outline-offset: 5px;
}
.plot > * {
    position: absolute;
    pointer-events: none;
}
.plot svg {
    display: block;
    inset: 0;
    width: 100%;
    height: 100%;
    overflow: visible;
}
.gridline {
    left: 0;
    right: 0;
    border-top: 1px dashed #d9e5e8;
}
.gridline:first-child {
    border-top-style: solid;
}
.cursor {
    left: var(--cursor);
    top: 0;
    bottom: 0;
}
.cursor.tracking::before {
    content: "";
    position: absolute;
    height: 100%;
    border-left: 1px dashed var(--line);
}
.point {
    position: absolute;
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: var(--line);
    transform: translate(-50%, 50%);
    border: 2px solid white;
    box-shadow: 0 0 0 1px var(--line);
}
.clock {
    left: clamp(31px, var(--cursor), 100% - 31px);
    bottom: calc(100% + 5px);
    transform: translateX(-50%);
    white-space: nowrap;
    color: white;
    background: var(--admin-ink);
    padding: 4px 6px;
    border-radius: 4px;
    font-size: 11px;
}
.timeline {
    grid-column: 2;
    height: 14px;
}
.timeline span {
    position: absolute;
    transform: translateX(-50%);
    white-space: nowrap;
}
.timeline span:first-child:not(:only-child) {
    transform: none;
}
.timeline span:last-child:not(:only-child) {
    transform: translateX(-100%);
}
.pool-metrics .no-data {
    display: grid;
    place-items: center;
    min-height: 210px;
    font-size: 13px;
    background: #f7fafb;
    border-radius: 6px;
    margin-top: 10px;
}
@container (max-width:850px) {
    dl {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .help {
        margin-left: 0;
    }
}
@container (max-width:750px) {
    .charts {
        grid-template-columns: minmax(0, 1fr);
    }
}
@container (max-width:480px) {
    figure,
    .summary-block {
        padding: 14px;
    }
    .chart {
        font-size: 11px;
        gap: 9px;
    }
    .timeline span:nth-child(even):not(:last-child) {
        display: none;
    }
    .ranges {
        display: grid;
        grid-template-columns: repeat(4, minmax(0, 1fr));
        width: 100%;
    }
    .ranges button.secondary {
        padding: 5px 2px;
        font-size: 12px;
    }
    figcaption span {
        margin-left: 0;
    }
    dd,
    figcaption strong {
        font-size: 17px;
    }
    .help {
        display: none;
    }
}
@container (max-width:315px) {
    .timeline span:not(:first-child):not(:last-child) {
        display: none;
    }
    dl {
        grid-template-columns: minmax(0, 1fr);
    }
}
@container (max-width:270px) {
    .ranges {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
</style>
