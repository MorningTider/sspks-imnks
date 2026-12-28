<script setup lang="ts">
import { computed, ref } from "vue";
import type { PoolSample, PoolStatistics } from "../api/buildEnvironment";
import { formatDateTime, formatElapsedTime } from "../utils/dateTime";
import {
    capacity,
    percent,
    poolRate,
    poolTrend,
} from "../utils/workerResources";

const props = defineProps<{
    stats: PoolStatistics;
    samples: PoolSample[];
    stale: boolean;
}>();

const lines = [
    ["running", "实际进程", String],
    ["busy", "繁忙实例", String],
    ["cpuPercent", "主机 CPU", percent],
    ["availableBytes", "主机可用内存", capacity],
    ["freeBytes", "可用磁盘", capacity],
    ["dockerUsedBytes", "Docker 内存占用", capacity],
] as const;

const selection = ref(0);
function selectTime(event: Event) {
    selection.value = Number((event.target as HTMLSelectElement).value);
}
const chosen = computed(() =>
    props.samples.find((s) => s.at === selection.value),
);
const charts = computed(() => {
    const samples = props.samples;
    if (!samples.length) return [];
    const point = chosen.value ?? samples[samples.length - 1];
    return lines.map(([key, label, format]) => {
        const graph = poolTrend(samples, key, point.at);
        return {
            key,
            label,
            value: point[key] == null ? "未上报" : format(point[key]),
            peak: graph ? format(graph.peak) : "未上报",
            graph,
        };
    });
});
</script>

<template>
    <details class="monitor">
        <summary>
            运行统计与资源趋势
            <span v-if="stale"> · 上次同步</span>
            <span v-else-if="stats.cleanupPending" class="warn">
                · {{ stats.cleanupPending }} 个实例待清理
            </span>
        </summary>
        <h4>实例池累计</h4>
        <dl>
            <div>
                <dt>启动成功率</dt>
                <dd>{{ poolRate(stats.starts, stats.startupFailures) }}</dd>
            </div>
            <div>
                <dt>启动成功 / 失败</dt>
                <dd>{{ stats.starts }} / {{ stats.startupFailures }}</dd>
            </div>
            <div>
                <dt>平均启动耗时</dt>
                <dd>{{ formatElapsedTime(stats.averageStartupMillis) }}</dd>
            </div>
            <div>
                <dt>构建平均排队时间</dt>
                <dd>{{ formatElapsedTime(stats.averageQueueMillis) }}</dd>
            </div>
            <div>
                <dt>自动恢复</dt>
                <dd>{{ stats.recoveries }} 次</dd>
            </div>
            <div>
                <dt>已销毁实例</dt>
                <dd>{{ stats.destroyed }} 个</dd>
            </div>
        </dl>
        <p>
            启动耗时计算到主机首次上报进程号，排队时间按本池已领取的构建统计。
        </p>
        <h4>本次管理进程启动以来</h4>
        <dl>
            <div>
                <dt>缓存命中率</dt>
                <dd>{{ poolRate(stats.cacheHits, stats.cacheMisses) }}</dd>
            </div>
            <div>
                <dt>命中 / 未命中</dt>
                <dd>
                    {{ stats.cacheHits ?? "—" }} /
                    {{ stats.cacheMisses ?? "—" }}
                </dd>
            </div>
            <div>
                <dt>已回收缓存</dt>
                <dd>{{ capacity(stats.cacheBytesRemoved) }}</dd>
            </div>
            <div>
                <dt>已清理容器 / 目录</dt>
                <dd>
                    {{ stats.containersRemoved ?? "—" }} /
                    {{ stats.directoriesRemoved ?? "—" }}
                </dd>
            </div>
            <div>
                <dt>{{ stale ? "上次待清理实例" : "当前待清理实例" }}</dt>
                <dd :class="{ warn: stats.cleanupPending }">
                    {{ stats.cleanupPending ?? "未上报" }}
                </dd>
            </div>
            <div>
                <dt>清理异常</dt>
                <dd :class="{ warn: stats.cleanupErrors }">
                    {{ stats.cleanupErrors ?? "未上报" }}
                </dd>
            </div>
        </dl>
        <p>
            按固定提交、下载文件、依赖和项目构建层统计缓存命中。跳过缓存的操作不计入。
        </p>
        <div class="sample">
            <h4>资源趋势 · {{ samples.length }} 个采样点</h4>
            <label v-if="samples.length">
                查看采样
                <select :value="chosen?.at ?? 0" @change="selectTime">
                    <option :value="0">最新采样</option>
                    <option v-for="s in samples" :key="s.at" :value="s.at">
                        {{ formatDateTime(s.at) }}
                    </option>
                </select>
            </label>
        </div>
        <p v-if="!charts.length">暂无资源采样，主机上报后自动更新。</p>
        <template v-else>
            <p>
                {{ formatDateTime(samples[0].at) }} 至
                {{
                    formatDateTime(samples[samples.length - 1].at)
                }}（北京时间）。圆点标出选中时刻，缺测时断开。
            </p>
            <div class="charts">
                <figure v-for="chart in charts" :key="chart.key">
                    <figcaption>
                        <span>{{ chart.label }}</span>
                        <strong>{{ chart.value }}</strong>
                        <span v-if="chart.graph">峰值 {{ chart.peak }}</span>
                    </figcaption>
                    <svg
                        v-if="chart.graph"
                        viewBox="0 0 240 48"
                        preserveAspectRatio="none"
                        role="img"
                        :aria-label="
                            chart.label +
                            '趋势，选中值 ' +
                            chart.value +
                            '，峰值 ' +
                            chart.peak
                        "
                    >
                        <path
                            d="M0 45H240 M0 24H240 M0 3H240"
                            stroke="#dce7e8"
                            stroke-width="1"
                        />
                        <path
                            :d="chart.graph.path"
                            stroke="#0b756e"
                            stroke-width="2"
                            vector-effect="non-scaling-stroke"
                            stroke-linecap="round"
                            stroke-linejoin="round"
                            fill="none"
                        />
                        <circle
                            v-if="chart.graph.marker"
                            :cx="chart.graph.marker.x"
                            :cy="chart.graph.marker.y"
                            r="3"
                            fill="#0c4d52"
                        />
                    </svg>
                    <p v-else>此指标暂无采样</p>
                </figure>
            </div>
        </template>
    </details>
</template>

<style scoped>
.monitor {
    margin-top: 12px;
    padding-top: 10px;
    border-top: 1px solid var(--admin-border);
    font-variant-numeric: tabular-nums;
}
summary {
    color: var(--admin-accent);
    font-weight: 600;
    cursor: pointer;
}
.warn {
    color: #923914;
}
h4 {
    color: var(--admin-ink);
    font-size: 14px;
    margin: 14px 0 8px;
}
dl,
.charts {
    display: grid;
    grid-template-columns: repeat(6, minmax(0, 1fr));
    gap: 10px;
    margin: 0;
}
dd,
strong {
    color: var(--admin-ink);
    font-weight: 650;
    font-size: 15px;
    margin: 0;
}
.charts {
    grid-template-columns: repeat(3, minmax(0, 1fr));
}
figure {
    margin: 0;
    border-radius: 6px;
    background: #f5f9fa;
    padding: 8px 12px;
}
.sample,
figcaption,
label {
    display: flex;
    align-items: center;
    gap: 4px 10px;
    flex-wrap: wrap;
}
.sample {
    margin-top: 12px;
    justify-content: space-between;
}
.sample h4 {
    margin: 0;
}
label {
    min-width: 0;
}
select {
    width: min(100%, 13.75rem);
}
p {
    margin: 6px 0 10px;
}
figcaption span:last-child:not(:first-child) {
    font-size: 12px;
    margin-left: auto;
}
svg {
    display: block;
    width: 100%;
    height: 52px;
    margin-top: 8px;
}
@container (max-width:1000px) {
    dl {
        grid-template-columns: repeat(3, minmax(0, 1fr));
    }
    .charts {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width:580px) {
    .charts {
        grid-template-columns: minmax(0, 1fr);
    }
    dl {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width:300px) {
    dl {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
