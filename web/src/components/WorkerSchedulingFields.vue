<script setup lang="ts">
import type { Automation } from "../api/automation";

const policy = defineModel<Automation>({ required: true });
const limits = [
    ["maxBuildsPerHost", "单机并发上限", 1, 16],
    ["cpuPressurePercent", "CPU 压力阈值（%）", 50, 100],
    ["memoryHeadroomMiB", "主机预留内存（MiB）", 256, 65536],
    ["dockerHeadroomMiB", "Docker 预留内存（MiB）", 128, 65536],
] as const;
</script>

<template>
    <div class="scheduling">
        <div class="primary-fields">
            <label
                >全局并发构建上限<input
                    v-model.number="policy.maxConcurrentBuilds"
                    type="number"
                    min="1"
                    max="16"
                    required
            /></label>
            <label
                >资源调度
                <select
                    v-model="policy.resourceScheduling"
                    aria-label="资源调度"
                >
                    <option :value="false">关闭 · 仅使用全局并发上限</option>
                    <option :value="true">开启 · 同时检查单机资源</option>
                </select>
            </label>
        </div>
        <p>
            每个 Worker
            实例同时执行一个构建。这里的上限控制并发任务数，调整上限不会创建或关闭实例。
            可在已接入的实例池中调整进程数量。同一主机上的实例共享 Docker、CPU
            和内存。
        </p>
        <div class="thresholds">
            <label v-for="[key, label, min, max] in limits" :key="key">
                {{ label }}
                <input
                    v-model.number="policy[key]"
                    type="number"
                    required
                    :disabled="!policy.resourceScheduling"
                    :min="min"
                    :max="max"
                    :aria-label="label"
                />
                <span>{{ min }} – {{ max }}</span>
            </label>
        </div>
        <p v-if="policy.resourceScheduling" class="notice">
            主机数据缺失、过期或资源不足时暂停领取新构建。条件恢复后自动继续，已领取的任务继续执行。保存前请确认目标
            Worker 能上报主机资源。
        </p>
        <p v-else>
            开启后按主机合并计算占用。关闭时保留以上四项设置，单机限制暂不生效。
        </p>
    </div>
</template>

<style scoped>
.scheduling {
    container-type: inline-size;
    padding: 16px 0 4px;
    border-bottom: 1px solid #dce9e9;
}
.primary-fields,
.thresholds {
    display: grid;
    gap: 14px;
    grid-template-columns: repeat(4, minmax(0, 1fr));
}
.primary-fields {
    grid-template-columns: minmax(0, 14rem) minmax(0, 24rem);
}
label {
    display: grid;
    min-width: 0;
    gap: 6px;
    align-items: end;
    font-size: 14px;
}
label span {
    color: #566d77;
    font-size: 12px;
}
input,
select {
    width: 100%;
    min-width: 0;
    height: 40px;
}
.scheduling input[type="number"]:disabled {
    color: #61757c;
    background: #f2f6f6;
    opacity: 1;
}
p {
    font-size: 14px;
    line-height: 1.65;
    color: #47616b;
}
.notice {
    background: #fcf4e3;
    color: #744611;
    border-radius: 8px;
    padding: 10px 14px;
}
@container (max-width:800px) {
    .thresholds {
        grid-template-columns: repeat(2, minmax(0, 1fr));
    }
}
@container (max-width:610px) {
    .primary-fields {
        grid-template-columns: minmax(0, 1fr);
    }
}
@container (max-width:380px) {
    .thresholds {
        grid-template-columns: minmax(0, 1fr);
    }
}
</style>
