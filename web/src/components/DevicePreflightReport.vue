<script setup lang="ts">
import type { PreflightReport } from "../api/devices";
import { formatDateTime } from "../utils/dateTime";
defineProps<{ detail: PreflightReport; name?: string }>();
const verdictText = { PASS: "通过", BLOCKED: "未通过", UNKNOWN: "待核实" };
function time(value: number | null) {
    return value ? formatDateTime(value) : "未采集";
}
</script>
<template>
    <div class="report">
        <h3 :data-result="detail.verdict">
            {{ verdictText[detail.verdict] }} · {{ detail.packageId }}
            {{ detail.version }}
        </h3>
        <p>
            {{ name }} · 快照 {{ time(detail.sampledAt) }} · 检查
            {{ time(detail.checkedAt) }}
        </p>
        <p class="hint">
            组包修订 {{ detail.revisionId || "未关联" }} · SHA-256
            {{ detail.sha256 }}
        </p>
        <div class="scroll">
            <table>
                <thead>
                    <tr>
                        <th>检查项</th>
                        <th>预期</th>
                        <th>实际</th>
                        <th>结果</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="(check, index) in detail.checks" :key="index">
                        <th scope="row">{{ check.item }}</th>
                        <td>{{ check.expected }}</td>
                        <td>{{ check.actual }}</td>
                        <td :data-result="check.verdict">
                            {{ verdictText[check.verdict] }}
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
        <p class="hint">报告仅适用于这次采集和指定文件。未知项需要人工核实。</p>
    </div>
</template>
<style scoped>
.report {
    min-width: 0;
    overflow-wrap: anywhere;
}
.report p {
    line-height: 1.6;
    margin: 8px 0;
}
.hint {
    font-size: 13px;
    color: #526977;
}
.scroll {
    overflow-x: auto;
}
.scroll table {
    min-width: 560px;
}
.scroll th,
.scroll td {
    text-align: left;
    white-space: normal;
}
[data-result="UNKNOWN"] {
    color: #93580d;
}
[data-result="PASS"] {
    color: #006449;
}
[data-result="BLOCKED"] {
    color: #aa2936;
}
</style>
