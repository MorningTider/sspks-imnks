<script setup lang="ts">
import { computed, ref } from "vue";
import {
    deliveryHealth,
    reviewCandidate,
    type DeliveryHealth,
    type Hold,
} from "../api/deliveryHealth";
import { authorizationDenied } from "../api/request";
import {
    confirmAdmin,
    finishAdminConfirmation,
} from "../utils/adminConfirmation";
import { formatDateTime as date } from "../utils/dateTime";
import { frontendRevision, frontendSource } from "../utils/revision";
import { upstreamVersionChanges } from "../utils/upstreamChanges";
import DeliveryVersions from "./DeliveryVersions.vue";

const data = ref<DeliveryHealth>();
const busy = ref(false);
const error = ref("");
const notice = ref("");
let confirming: Hold | undefined;
const mismatched = computed(() => {
    const server = data.value?.revision;
    return (
        !!server &&
        [
            frontendRevision,
            ...(data.value?.pools ?? []).map((p) => p.revision),
        ].some((rev) => rev && rev !== server)
    );
});
const states: Record<string, string> = {
    CHECKING: "检查中",
    FAILED: "失败",
    STARTED: "已触发",
    SKIPPED: "未触发",
    RETRYING: "等待补查",
    PUBLISHED: "已发布",
    WITHDRAWN: "套件已撤回",
    SUCCEEDED: "成功",
    RUNNING: "执行中",
    PENDING: "等待中",
    CANCELED: "已取消",
    REJECTED: "已拒绝",
    REFERENCE_CHANGED: "版本来源变更",
    BRANCH_REWRITTEN: "分支历史改写",
    VERSION_DECREASED: "版本降低",
    RELEASE_ASSETS_CHANGED: "发行附件变更",
    COMMIT_CHANGED: "同一引用指向新提交",
    FIRST_SEEN: "候选已更新",
};
function label(value?: string) {
    return value ? (states[value] ?? value) : "暂无记录";
}
const holdReasons: Record<string, string> = {
    ...upstreamVersionChanges,
    COMMIT_CHANGED: "同一引用指向新提交，请核对是否发生标签移动或分支改写",
};
function revision(value?: string) {
    return value?.slice(0, 10) || "未上报";
}
function handleFailure(reason: unknown, fallback: string) {
    if (authorizationDenied(reason)) {
        data.value = undefined;
        notice.value = "";
        if (confirming) finishAdminConfirmation(false);
    }
    error.value = reason instanceof Error ? reason.message : fallback;
}
async function refresh() {
    if (busy.value) return;
    busy.value = true;
    try {
        const response = await deliveryHealth();
        if (!response?.snapshot) throw new Error("未收到交付数据。");
        data.value = response.snapshot;
        error.value = "";
    } catch (e) {
        handleFailure(e, "读取交付数据失败。");
    } finally {
        busy.value = false;
    }
}
async function review(item: Hold) {
    if (confirming) return;
    confirming = item;
    const confirmed = await confirmAdmin({
        title: "确认上游变更",
        message:
            item.name +
            " 的 " +
            item.currentRef +
            " 指向 " +
            item.currentSha +
            "。确认后允许后续检查使用这个候选，仍会执行构建和发布校验。",
        confirmLabel: "确认已核对",
    });
    confirming = undefined;
    if (!confirmed || busy.value || error.value) return;
    if (
        !data.value?.holds.some(
            (h) => h.project === item.project && h.token === item.token,
        )
    ) {
        error.value = "候选已变化，请刷新后重新核对。";
        return;
    }
    busy.value = true;
    notice.value = "";
    try {
        if (!(await reviewCandidate(item)))
            throw new Error("候选已变化，请刷新后重新核对。");
        notice.value = "已确认变更，等待下次检查。";
    } catch (e) {
        handleFailure(e, "确认失败。");
        return;
    } finally {
        busy.value = false;
    }
    await refresh();
}
defineExpose({ refresh });
</script>
<template>
    <section aria-label="交付健康" class="card delivery">
        <div class="section-head">
            <h2>交付健康 · 近 7 天</h2>
            <a href="?section=schedules#admin">查看定时检查</a>
        </div>
        <p v-if="error" class="error" role="alert">
            {{ error }} {{ data ? "下方为上次读取结果。" : "" }}
        </p>
        <p v-if="notice" role="status">{{ notice }}</p>
        <template v-if="data">
            <div class="hold" v-for="h in data.holds" :key="h.token">
                <strong
                    >{{ h.name }} ·
                    {{
                        holdReasons[h.reason] ?? label(h.reason)
                    }}，已暂停新任务和发布</strong
                >
                <p>
                    变更前 {{ h.previousRef }} <code>{{ h.previousSha }}</code>
                </p>
                <p>
                    变更后 {{ h.currentRef }} <code>{{ h.currentSha }}</code> ·
                    {{ date(h.observedAt) }}
                </p>
                <button
                    type="button"
                    :disabled="busy || !!error"
                    @click="review(h)"
                >
                    核对变更
                </button>
            </div>
            <details v-if="data.alerts.length" open>
                <summary class="alert">
                    待处理的检查异常 · {{ data.alerts.length }} 组
                </summary>
                <p v-for="(a, i) in data.alerts" :key="i">
                    <strong>{{ a.name }} · {{ a.entry }}</strong> {{ a.reason
                    }}<br />
                    {{ date(a.firstAt) }} 至 {{ date(a.lastAt) }} ·
                    {{ a.occurrences }} 轮 · 自首次异常已过
                    {{
                        Math.max(
                            0,
                            Math.floor(
                                ((data.capturedAt ?? a.lastAt) - a.firstAt) /
                                    60000,
                            ),
                        )
                    }}
                    分钟。
                    <a href="?section=schedules#admin">核对来源和入口后补查</a>
                </p>
            </details>
            <DeliveryVersions v-if="data.versions" :versions="data.versions" />
            <p class="hint">
                每轮检查只计一次，补查合并到原记录。运行包含手动任务，发布数按当前已发布的制品去重。
            </p>
            <div v-if="data.projects.length" class="table-wrap">
                <table>
                    <thead>
                        <tr>
                            <th>项目</th>
                            <th>最近定时检查</th>
                            <th>最近成功查询</th>
                            <th>轮次 / 补查 / 恢复</th>
                            <th>最终失败 / 等待中</th>
                            <th>运行 / 成功 / 失败</th>
                            <th>构建失败次数</th>
                            <th>人工审批</th>
                            <th>已发布</th>
                            <th>平均发布用时</th>
                        </tr>
                    </thead>
                    <tbody>
                        <tr v-for="p in data.projects" :key="p.id">
                            <td>
                                <strong>{{ p.name }}</strong><small
                                    >{{
                                        p.scheduled ? "定时开启" : "未启用定时"
                                    }}
                                    ·
                                    {{
                                        p.adapts ? "自动适配" : "未启用适配"
                                    }}</small
                                >
                            </td>
                            <td>
                                {{ label(p.outcome)
                                }}<small>{{ date(p.lastChecked) }}</small
                                ><small v-if="p.reason">{{ p.reason }}</small>
                            </td>
                            <td>{{ date(p.lastGood) }}</td>
                            <td>
                                {{ p.checks }} / {{ p.retried }} /
                                {{ p.recovered }}
                                <small v-if="p.automaticChecks"
                                    >自动补查恢复 {{ p.automaticRecovered }} /
                                    {{ p.automaticChecks }}（{{
                                        Math.round(
                                            (100 * p.automaticRecovered) /
                                                p.automaticChecks,
                                        )
                                    }}%）</small
                                >
                            </td>
                            <td :class="{ alert: p.unresolved }">
                                {{ p.unresolved }} / {{ p.pending
                                }}<small v-if="p.nextRetry"
                                    >下次补查 {{ date(p.nextRetry) }}</small
                                >
                            </td>
                            <td>
                                {{ p.runs }} / {{ p.succeeded }} /
                                {{ p.failed }}
                            </td>
                            <td>{{ p.buildFailures }}</td>
                            <td>{{ p.approvals }}</td>
                            <td>{{ p.published }}</td>
                            <td>
                                {{
                                    p.releaseMillis == null
                                        ? "—"
                                        : Math.round(p.releaseMillis / 1000) +
                                          " 秒"
                                }}
                            </td>
                        </tr>
                    </tbody>
                </table>
            </div>
            <p v-if="data.projects.length" class="hint">
                恢复含补查后正常跳过的轮次。自动补查恢复率仅统计窗口内已结束且全程由调度补查的轮次。人工审批统计运行中留有人工决定的节点。用时从触发检查到关联制品首次发布，缺少回执时显示
                —。
            </p>
            <p v-else>暂无上游项目。</p>
            <details>
                <summary>
                    异常、补查和触发记录 · 最近 {{ data.incidents.length }} 条
                </summary>
                <p v-if="!data.incidents.length">这段时间没有对应记录。</p>
                <p v-for="(s, i) in data.incidents" :key="i">
                    {{ date(s.checkedAt) }} · {{ s.name }} / {{ s.entry }} ·
                    尝试 {{ s.attempts }} 次 · {{ label(s.outcome) }}
                    {{ s.reason }}
                    <a
                        v-if="s.run"
                        :href="
                            '?project=' +
                            encodeURIComponent(s.project) +
                            '&run=' +
                            encodeURIComponent(s.run) +
                            '#admin'
                        "
                        >运行{{ label(s.state) }}</a
                    >
                    {{ s.artifact ? label(s.releaseState) : "尚无制品" }}
                    <span v-if="s.run && s.approvals != null">
                        · 人工审批 {{ s.approvals }} 次</span
                    >
                </p>
            </details>
            <details>
                <summary>
                    运行版本 · 前端 {{ revision(frontendRevision) }} · 服务端
                    {{ revision(data.revision) }}
                    <span v-if="mismatched" class="alert"
                        >检测到修订不一致</span
                    >
                </summary>
                <p>
                    前端源码摘要 <code>{{ frontendSource || "未上报" }}</code>
                </p>
                <p>
                    服务端 JAR 摘要
                    <code>{{ data.jarSha256 || "未上报" }}</code>
                </p>
                <p v-for="pool in data.pools" :key="pool.name">
                    Worker 管理进程 {{ pool.name }} ·
                    {{ revision(pool.revision) }} · 最后心跳
                    {{ date(pool.lastSeen) }} · 清单摘要
                    <code>{{ pool.manifest || "未上报" }}</code>
                </p>
                <p v-if="!data.pools.length">尚无受管实例池。</p>
            </details>
        </template>
        <p v-else-if="busy">正在汇总交付记录…</p>
    </section>
</template>
<style scoped>
.delivery {
    min-width: 0;
    overflow-wrap: anywhere;
}
.table-wrap {
    overflow: auto;
}
table {
    min-width: 970px;
    width: 100%;
}
td {
    max-width: 240px;
    vertical-align: top;
}
td small {
    display: block;
    margin-top: 4px;
}
.hold {
    padding: 1rem;
    background: #fff5df;
    border-radius: 8px;
    margin: 12px 0;
}
.alert {
    color: #ab3320;
    font-weight: 600;
}
details {
    margin-top: 1rem;
}
summary {
    cursor: pointer;
    font-weight: 600;
}
</style>
