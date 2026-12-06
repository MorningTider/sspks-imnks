<script setup lang="ts">
import { onMounted, ref } from "vue";
import { request } from "../api/request";
import { readWorkflow } from "../api/upstreamWorkflow";
import { listBuildProjects } from "../api/buildTasks";
import { calendarDate, calendarLabel } from "../utils/workflowCalendar";

defineProps<{ initialProjectId?: string }>();
const emit = defineEmits<{
    openWorkflow: [projectId: string, entryId: string];
}>();

type Row = {
    projectId: string;
    projectName: string;
    entryId: string;
    name: string;
    status: string;
    rule: string;
    zone?: string | null;
    next?: number | null;
    last?: number | null;
};
type PlatformSchedule = {
    enabled: boolean;
    cron: string | null;
    zone: string;
    nextCheckAt: number | null;
};

const rows = ref<Row[]>([]);
const loading = ref(true);
const error = ref("");
const platform = ref<PlatformSchedule>();

async function refresh() {
    loading.value = true;
    error.value = "";
    try {
        const [projects, status] = await Promise.all([
            listBuildProjects(),
            request<PlatformSchedule>(
                "/api/admin/upstream/projects/schedule-status",
            ).catch(() => null),
        ]);
        platform.value = status ?? undefined;
        const data = await Promise.all(
            (projects ?? []).map(async (project): Promise<Row[]> => {
                const base = {
                    projectId: project.id,
                    projectName: project.name,
                };
                try {
                    const settings = await readWorkflow(project.id);
                    const triggers = (settings?.entries ?? [])
                        .filter((entry) => entry.mode === "CRON")
                        .map((entry): Row => ({
                            ...base,
                            entryId: entry.id,
                            name: entry.name,
                            status: entry.enabled ? "已启用" : "已停用",
                            rule: calendarLabel(entry.calendar),
                            zone: entry.calendar?.zone,
                            next: entry.enabled ? entry.nextAt : null,
                            last: entry.lastCheckedAt,
                        }));
                    if (settings?.scheduled || !triggers.length) {
                        const calendar = settings?.calendar;
                        const active = Boolean(settings?.scheduled);
                        const legacy =
                            !settings?.revision &&
                            project.source !== "WORKSPACE" &&
                            platform.value?.enabled;
                        triggers.unshift({
                            ...base,
                            entryId: "",
                            name: "默认触发",
                            status: active
                                ? "已启用"
                                : legacy
                                  ? "平台检测"
                                  : "未配置",
                            rule: active
                                ? calendarLabel(
                                      calendar,
                                      settings?.intervalMinutes,
                                  )
                                : legacy
                                  ? "跟随平台调度"
                                  : "—",
                            next:
                                active && calendar
                                    ? calendar.nextCheckAt
                                    : legacy ||
                                        (active && !settings?.intervalMinutes)
                                      ? platform.value?.nextCheckAt
                                      : null,
                            zone: calendar?.zone ?? platform.value?.zone,
                        });
                    }
                    return triggers;
                } catch {
                    return [
                        {
                            ...base,
                            entryId: "",
                            name: "默认触发",
                            status: "读取失败",
                            rule: "—",
                        },
                    ];
                }
            }),
        );
        rows.value = data.flat();
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取调度任务。";
    } finally {
        loading.value = false;
    }
}
onMounted(refresh);
</script>

<template>
    <section class="card" aria-label="流水线调度">
        <div class="section-head config-list-header">
            <h2>流水线调度</h2>
            <button
                type="button"
                class="secondary"
                :disabled="loading"
                @click="refresh"
            >
                刷新
            </button>
        </div>
        <p v-if="loading" role="status">正在读取调度任务…</p>
        <p v-else-if="error" role="alert">{{ error }}</p>
        <p v-else-if="!rows.length" class="empty">添加流水线后即可配置调度。</p>
        <div v-else class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">项目 / 触发节点</th>
                        <th scope="col">调度规则</th>
                        <th scope="col">状态</th>
                        <th scope="col">上次检查</th>
                        <th scope="col">下次触发</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr
                        v-for="row in rows"
                        :key="row.projectId + '/' + row.entryId"
                        :class="{
                            'selected-schedule':
                                row.projectId === initialProjectId,
                        }"
                    >
                        <th scope="row">
                            {{ row.projectName
                            }}<small class="schedule-details">{{
                                row.name
                            }}</small>
                        </th>
                        <td>
                            {{ row.rule
                            }}<small
                                v-if="row.zone && row.rule !== '—'"
                                class="schedule-details"
                                >{{ row.zone }}</small
                            >
                        </td>
                        <td>{{ row.status }}</td>
                        <td>
                            {{
                                row.last
                                    ? calendarDate(row.last, row.zone)
                                    : "—"
                            }}
                        </td>
                        <td>
                            {{
                                row.next
                                    ? calendarDate(row.next, row.zone)
                                    : "—"
                            }}
                        </td>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                @click="
                                    emit(
                                        'openWorkflow',
                                        row.projectId,
                                        row.entryId,
                                    )
                                "
                            >
                                配置触发节点
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
</template>

<style scoped>
.schedule-details {
    display: block;
    color: #526a75;
    font-weight: 400;
}
.selected-schedule {
    background: #edf7f4;
}
</style>
