<script setup lang="ts">
import { onMounted, ref } from "vue";
import { request } from "../api/request";
import AdminFormDialog from "./AdminFormDialog.vue";
import BuildAutomationPanel from "./BuildAutomationPanel.vue";

const props = defineProps<{ initialProjectId?: string }>();

const projects = ref<{ id: string; name: string }[]>([]);
const selectedId = ref("");
const busy = ref(false);
const loading = ref(true);
const editorOpen = ref(false);
const editorTitle = ref("");
const scheduleLoading = ref(false);
const error = ref("");
const intervalMinutes = ref(0);
const scheduleNotice = ref("");
const scheduleLoaded = ref(false);
const nextCheckAt = ref<number | null>(null);
type ProjectSchedule = { intervalMinutes: number; nextCheckAt?: number | null };
const platformSchedule = ref<{
    enabled: boolean;
    cron: string | null;
    zone: string;
}>();
const platformScheduleError = ref("");

async function selectProject(project: { id: string; name: string }) {
    selectedId.value = project.id;
    editorTitle.value = project.name + " · 调度配置";
    editorOpen.value = true;
    scheduleLoaded.value = false;
    scheduleNotice.value = "";
    nextCheckAt.value = null;
    intervalMinutes.value = 0;
    scheduleLoading.value = true;
    await loadSchedule(project.id);
    scheduleLoading.value = false;
}

function schedulePath(id: string) {
    return (
        "/api/admin/upstream/projects/" + encodeURIComponent(id) + "/schedule"
    );
}

async function loadSchedule(id: string) {
    try {
        const schedule = await request<ProjectSchedule>(schedulePath(id));
        if (selectedId.value === id && schedule) {
            intervalMinutes.value = schedule.intervalMinutes;
            nextCheckAt.value = schedule.nextCheckAt ?? null;
            scheduleLoaded.value = true;
        }
    } catch (failure) {
        if (selectedId.value === id) {
            scheduleNotice.value =
                failure instanceof Error ? failure.message : "无法读取检测周期";
        }
    }
}

async function saveSchedule() {
    const id = selectedId.value;
    if (!id || !scheduleLoaded.value || busy.value) return;
    busy.value = true;
    scheduleNotice.value = "";
    try {
        const schedule = await request<ProjectSchedule>(schedulePath(id), {
            method: "PUT",
            body: new URLSearchParams({
                intervalMinutes: String(intervalMinutes.value),
            }),
        });
        nextCheckAt.value = schedule?.nextCheckAt ?? null;
        scheduleNotice.value = "检测周期已保存。";
    } catch (failure) {
        scheduleNotice.value =
            failure instanceof Error ? failure.message : "无法保存检测周期";
    } finally {
        busy.value = false;
    }
}

onMounted(async () => {
    try {
        projects.value =
            (await request<{ id: string; name: string }[]>(
                "/api/admin/upstream/projects",
            )) ?? [];
        const id = props.initialProjectId;
        const initialProject = projects.value.find(
            (project) => project.id === id,
        );
        if (initialProject) await selectProject(initialProject);
    } catch (failure) {
        error.value =
            failure instanceof Error ? failure.message : "无法读取上游项目。";
    } finally {
        loading.value = false;
    }
});
onMounted(async () => {
    try {
        platformSchedule.value = await request(
            "/api/admin/upstream/projects/schedule-status",
        );
    } catch {
        platformScheduleError.value = "无法读取平台调度状态。";
    }
});
</script>

<template>
    <section class="card">
        <h2>上游项目调度</h2>
        <p v-if="platformSchedule?.enabled">
            平台调度已启用 · <code>{{ platformSchedule.cron }}</code> ·
            {{ platformSchedule.zone }}
        </p>
        <p v-else-if="platformSchedule">平台调度已关闭，仍可手动检测。</p>
        <p v-else-if="platformScheduleError" role="status">
            {{ platformScheduleError }}
        </p>
        <p v-if="loading" role="status">正在读取项目…</p>
        <p v-else-if="error" class="error" role="alert">{{ error }}</p>
        <p v-else-if="!projects.length" class="empty">
            暂无可配置调度的上游项目。
        </p>
        <div v-if="projects.length" class="config-table">
            <table>
                <thead>
                    <tr>
                        <th scope="col">上游项目</th>
                        <th scope="col">操作</th>
                    </tr>
                </thead>
                <tbody>
                    <tr v-for="project in projects" :key="project.id">
                        <th scope="row">{{ project.name }}</th>
                        <td>
                            <button
                                type="button"
                                class="secondary"
                                :disabled="scheduleLoading"
                                @click="selectProject(project)"
                            >
                                配置调度
                            </button>
                        </td>
                    </tr>
                </tbody>
            </table>
        </div>
    </section>
    <AdminFormDialog
        v-model="editorOpen"
        :title="editorTitle"
        :busy="busy || scheduleLoading"
        wide
    >
        <p v-if="scheduleLoading" role="status">正在读取调度配置…</p>
        <form
            @submit.prevent="saveSchedule"
            class="project-selector schedule-form"
        >
            <label>
                项目检测间隔（分钟）
                <input
                    v-model.number="intervalMinutes"
                    type="number"
                    min="0"
                    max="10080"
                    required
                    :disabled="busy || !scheduleLoaded"
                />
            </label>
            <button
                type="submit"
                class="secondary"
                :disabled="busy || !scheduleLoaded"
            >
                保存检测周期
            </button>
            <p>
                填 0
                时每轮检测。自定义间隔到期后，在下一轮平台调度执行。平台调度关闭时仍可手动检测。
            </p>
            <p v-if="scheduleLoaded && nextCheckAt">
                本地时间
                {{ new Date(nextCheckAt).toLocaleString() }} 起可再次检测。
            </p>
            <p v-if="scheduleNotice" role="status">{{ scheduleNotice }}</p>
        </form>
        <BuildAutomationPanel
            v-if="selectedId"
            :key="selectedId"
            :project-id="selectedId"
        />
    </AdminFormDialog>
</template>
<style scoped>
.project-selector {
    display: flex;
    flex-wrap: wrap;
    align-items: end;
    gap: 12px;
}
.project-selector label {
    display: grid;
    gap: 6px;
    width: min(100%, 20rem);
}
.schedule-form {
    margin-bottom: 1.25rem;
}
</style>
