import { usePolling, useRefreshInterval } from "./useRefreshInterval";
import { computed, onUnmounted, ref } from "vue";
import { listBuildProjects, type BuildProject } from "../api/buildTasks";
import {
    getAutoAcceptance,
    previewAutoAcceptance,
    runAutoAcceptance,
    saveAutoAcceptance,
} from "../api/autoAcceptance";
import type {
    AcceptanceOverview,
    AcceptanceReport,
} from "../types/autoAcceptance";
import { confirmAdmin } from "./adminConfirmation";
import { adoptPlan, parsePolicy, policyProblem } from "./autoAcceptance";

type Screen = "reports" | "policy" | "preview";

export function useAutoAcceptance(initialProjectId?: string) {
    const projects = ref<BuildProject[]>([]);
    const projectId = ref("");
    const overview = ref<AcceptanceOverview>();
    const screen = ref<Screen>("reports");
    const policyText = ref("");
    const preview = ref<AcceptanceReport>();
    const selectedId = ref("");
    const pending = ref("");
    const error = ref("");
    const notice = ref("");
    const draft = computed({
        get: () => policyText.value,
        set(value: string) {
            if (policyText.value === value) return;
            preview.value = undefined;
            notice.value = "";
            policyText.value = value;
        },
    });
    const selected = computed(() =>
        screen.value === "preview"
            ? preview.value
            : (overview.value?.reports.find(
                  (entry) => entry.id === selectedId.value,
              ) ?? overview.value?.reports[0]),
    );
    const saved = computed(
        () => JSON.stringify(overview.value?.policy, null, 2) || "",
    );
    const dirty = computed(() => draft.value !== saved.value);
    const busy = computed(() => !!pending.value);
    const running = computed(() =>
        overview.value?.reports.some((entry) => entry.status === "RUNNING"),
    );
    const problem = computed(() => {
        if (!overview.value) return "";
        try {
            return policyProblem(
                parsePolicy(draft.value),
                overview.value.providers,
            );
        } catch (failure) {
            return message(failure);
        }
    });
    const canRun = computed(
        () =>
            !!overview.value?.available &&
            !running.value &&
            !dirty.value &&
            !busy.value &&
            !problem.value,
    );
    let generation = 0;
    const interval = useRefreshInterval("auto-acceptance", 4);
    const paused = ref(false);
    function message(failure: unknown) {
        return failure instanceof Error
            ? failure.message
            : "操作失败，请重试。";
    }
    function select(screenId: Screen) {
        screen.value = screenId;
    }
    function cancelPolling() {
        paused.value = false;
        generation++;
    }
    onUnmounted(cancelPolling);
    usePolling(
        computed(() =>
            running.value && !busy.value && !paused.value ? interval.value : 0,
        ),
        async () => {
            const id = generation;
            try {
                const next = await getAutoAcceptance(projectId.value);
                if (id !== generation || !overview.value) return;
                if (!next) throw new Error("验收报告暂时不可用。");
                overview.value.reports = next.reports;
                if (next.revision !== overview.value.revision) {
                    error.value = "其他人已更新策略，请刷新后核对新配置。";
                }
            } catch (failure) {
                if (id === generation) {
                    paused.value = true;
                    error.value =
                        message(failure) + " 自动刷新已暂停，请点击刷新。";
                }
            }
        },
    );
    async function request(label: string, action: () => Promise<void>) {
        if (busy.value) return;
        cancelPolling();
        const id = generation;
        pending.value = label;
        error.value = notice.value = "";
        try {
            await action();
        } catch (failure) {
            if (id === generation) error.value = message(failure);
        } finally {
            if (id === generation) {
                pending.value = "";
            }
        }
    }
    function apply(next: AcceptanceOverview | null) {
        if (!next) throw new Error("未读取到自动验收配置，请刷新。");
        overview.value = next;
        draft.value = saved.value;
        preview.value = undefined;
        selectedId.value = next.reports[0]?.id || "";
    }
    async function loadProject(id: string) {
        projectId.value = id;
        overview.value = undefined;
        draft.value = "";
        preview.value = undefined;
        screen.value = "reports";
        if (id) apply(await getAutoAcceptance(id));
    }
    function refresh() {
        return request("正在读取项目与验收报告…", async () => {
            const current = projectId.value || initialProjectId;
            projects.value = (await listBuildProjects()) || [];
            if (
                current &&
                !projects.value.some((item) => item.id === current)
            ) {
                await loadProject("");
                throw new Error("该项目不存在或无访问权限，请选择其他项目。");
            }
            await loadProject(current || projects.value[0]?.id || "");
        });
    }
    function discard() {
        if (!dirty.value) return Promise.resolve(true);
        return confirmAdmin({
            title: "放弃未保存的策略？",
            message: "继续操作将丢弃本页草稿，已保存的策略不受影响。",
            confirmLabel: "放弃草稿",
        });
    }
    async function reload() {
        if (!busy.value && (await discard())) await refresh();
    }
    async function changeProject(event: Event) {
        const control = event.target as HTMLSelectElement;
        const id = control.value;
        control.value = projectId.value;
        if (!id || busy.value || !(await discard())) return;
        await request("正在切换项目…", () => loadProject(id));
    }
    async function reset() {
        if (await discard()) draft.value = saved.value;
    }
    function save() {
        const current = overview.value;
        if (
            !current?.available ||
            running.value ||
            problem.value ||
            !dirty.value
        )
            return;
        return request("正在保存策略…", async () => {
            apply(
                await saveAutoAcceptance(
                    projectId.value,
                    current.revision,
                    parsePolicy(draft.value),
                ),
            );
            notice.value = "策略已保存。下一次验收使用新配置。";
        });
    }
    function generate() {
        const current = overview.value;
        const artifact = current?.artifact;
        if (!artifact || !current.available || problem.value) return;
        return request("正在分析安装包，生成验收计划…", async () => {
            const next = await previewAutoAcceptance(
                projectId.value,
                current.revision,
                artifact.id,
                parsePolicy(draft.value),
            );
            if (!next) throw new Error("未收到预览结果。");
            preview.value = next;
            screen.value = "preview";
        });
    }
    function adopt() {
        const plan = selected.value?.report?.plan;
        if (!plan || busy.value) return;
        try {
            const next = JSON.stringify(
                adoptPlan(plan, parsePolicy(draft.value)),
                null,
                2,
            );
            notice.value = "";
            error.value = "";
            screen.value = "policy";
            const unchanged = next === draft.value;
            draft.value = next;
            notice.value = unchanged
                ? "当前策略已包含计划中的设置。"
                : "验收计划已合并到草稿。核对后点击保存策略。";
        } catch (failure) {
            error.value = message(failure);
        }
    }
    function run(artifactId?: string) {
        const current = overview.value;
        if (!current || !artifactId || !canRun.value) return;
        return request("正在提交隔离验收…", async () => {
            const next = await runAutoAcceptance(
                projectId.value,
                current.revision,
                artifactId,
            );
            if (!next) throw new Error("未收到任务信息，请先刷新报告。");
            current.reports = [
                next,
                ...current.reports.filter((entry) => entry.id !== next.id),
            ];
            selectedId.value = next.id;
            screen.value = "reports";
        });
    }
    return {
        interval,
        paused,
        projects,
        projectId,
        overview,
        screen,
        draft,
        preview,
        selectedId,
        selected,
        pending,
        error,
        notice,
        dirty,
        busy,
        running,
        problem,
        canRun,
        select,
        refresh,
        reload,
        changeProject,
        reset,
        save,
        generate,
        adopt,
        run,
    };
}
