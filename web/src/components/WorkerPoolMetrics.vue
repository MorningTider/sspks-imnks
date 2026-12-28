<script setup lang="ts">
import ResourceTrends from "./ResourceTrends.vue";
import type { PoolSample, PoolStatistics } from "../api/buildEnvironment";
import { formatElapsedTime } from "../utils/dateTime";
import { capacity, percent, poolRate } from "../utils/workerResources";
defineProps<{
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
        <ResourceTrends :samples="samples" :lines="lines" :stale="stale" />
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
.summary-block {
    padding: 18px 20px;
    border: 1px solid var(--admin-border);
    background: white;
    border-radius: 10px;
}
.summary-block:last-child {
    margin-top: 18px;
}
.block-heading {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 6px 12px;
}
h4 {
    color: var(--admin-ink);
    margin: 0;
    font-size: 15px;
    font-weight: 650;
}
.block-heading span {
    font-size: 12px;
}
dl {
    display: grid;
    gap: 14px;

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
@container (max-width:850px) {
    dl {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width:480px) {
    .summary-block {
        padding: 14px;
    }
    dd {
        font-size: 17px;
    }
}
@container (max-width:315px) {
    dl {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
