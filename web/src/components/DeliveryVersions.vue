<script setup lang="ts">
import type { ProjectVersion } from "../api/deliveryHealth";
import { formatDateTime } from "../utils/dateTime";
import { upstreamVersionChanges } from "../utils/upstreamChanges";

defineProps<{ versions: ProjectVersion[] }>();
const labels: Record<string, string> = {
    ...upstreamVersionChanges,
    CURRENT: "已跟踪",
    VERIFYING: "验证中",
    REVIEW: "待复核",
    FAILED: "验证失败",
    UNKNOWN: "暂无结论",
};
</script>

<template>
    <details open class="versions">
        <summary>项目版本对照 · {{ versions.length }}</summary>
        <p v-if="!versions.length" class="hint">暂无版本对照记录。</p>
        <template v-else>
            <p class="hint">
                当前上游和历史最高取自平台检查记录。已发布 SPK
                使用套件版本号，可能与上游不同。
            </p>
            <div class="version-list">
                <table aria-label="项目版本对照">
                    <thead>
                        <tr>
                            <th scope="col">项目 / 最近检查</th>
                            <th scope="col">当前上游</th>
                            <th scope="col">历史最高</th>
                            <th scope="col">当前已发布 SPK</th>
                            <th scope="col">状态与原因</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="item in versions" :key="item.project">
                            <th scope="row">
                                {{ item.name }}
                                <small>{{
                                    item.checkedAt == null
                                        ? "未检查"
                                        : formatDateTime(item.checkedAt)
                                }}</small>
                            </th>
                            <td data-label="当前上游">
                                {{ item.currentRef || "—" }}
                            </td>
                            <td data-label="历史最高">
                                {{ item.highestRef || "—" }}
                            </td>
                            <td data-label="当前已发布 SPK">
                                {{ item.publishedVersion || "—" }}
                            </td>
                            <td class="status">
                                <strong :data-state="item.status">{{
                                    labels[item.status] ?? labels.UNKNOWN
                                }}</strong>
                                <small v-if="item.reason">{{
                                    item.reason
                                }}</small>
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
        </template>
    </details>
</template>

<style scoped>
.versions {
    margin-top: 1rem;
    container-type: inline-size;
}
summary {
    cursor: pointer;
    font-weight: 600;
}
.version-list {
    max-height: 26rem;
    overflow: auto;
}
table {
    margin: 0;
    table-layout: fixed;
    overflow-wrap: anywhere;
}
thead th {
    position: sticky;
    top: 0;
    background: #f0f7f6;
    color: #445f69;
}
thead th:first-child {
    width: 22%;
}
thead th:last-child {
    width: 30%;
}
th,
td {
    padding: 10px;
    vertical-align: top;
}
tbody th {
    color: inherit;
    font-weight: 600;
}
small {
    display: block;
    margin-top: 4px;
    color: #526a75;
    font-size: 12px;
    font-weight: 400;
    line-height: 1.5;
}
.status strong {
    color: #526a75;
}
.status
    :is(
        [data-state="CURRENT"],
        [data-state="RESTORED"],
        [data-state="RECOVERED"]
    ) {
    color: #006a5e;
}
.status :is([data-state="WITHDRAWN"], [data-state="FAILED"]) {
    color: #ab3320;
}
.status :is([data-state="REVIEW"], [data-state="REISSUED"]) {
    color: #8b5207;
}
@container (max-width: 760px) {
    thead {
        position: absolute;
        clip-path: inset(50%);
        width: 1px;
        height: 1px;
        overflow: hidden;
    }
    table,
    tbody,
    tr,
    td,
    th {
        display: block;
    }
    tr {
        padding: 12px 0;
        border-top: 1px solid #dce6e9;
    }
    td,
    th {
        border: 0;
        padding: 4px 0;
    }
    td[data-label] {
        display: grid;
        grid-template-columns: minmax(0, 7rem) minmax(0, 1fr);
        gap: 8px;
    }
    td[data-label]::before {
        content: attr(data-label);
        color: #526a75;
    }
}
</style>
