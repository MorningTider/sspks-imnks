import { computed, ref, watch, type Ref } from "vue";
import {
    saveWorkerPool,
    type WorkerPool,
    type WorkerPoolPolicy,
} from "../api/buildEnvironment";

type PoolField = [
    Exclude<keyof WorkerPoolPolicy, "revision" | "mode">,
    string,
    number,
    number,
];

export function useWorkerPoolPolicy(
    pool: Readonly<Ref<WorkerPool>>,
    stale: Readonly<Ref<boolean>>,
    onSaved: () => void,
) {
    const saved = ref<WorkerPoolPolicy>(pool.value.policy);
    const draft = ref({ ...saved.value });
    const saving = ref(false);
    const message = ref("");
    const error = ref("");
    const conflict = computed(
        () => pool.value.policy.revision > saved.value.revision,
    );
    const groups = computed(() => {
        const capacity = pool.value.capacity;
        const limits: PoolField[] = [];
        const groups: { label: string; fields: PoolField[] }[] = [
            { label: "实例数量", fields: limits },
        ];
        if (draft.value.mode === "DRAIN") return groups;
        if (draft.value.mode === "FIXED")
            limits.push(["fixed", "目标实例数", 0, capacity]);
        if (draft.value.mode === "AUTO") {
            limits.push(
                ["minimum", "常驻实例数", 0, capacity],
                ["maximum", "最大实例数", 1, capacity],
            );
            const split = saved.value.scaleUpCooldownSeconds != null;
            groups.push({
                label: "伸缩时间",
                fields: [
                    ["scaleUpSeconds", "持续排队（秒）", 5, 3600],
                    ["scaleUpCooldownSeconds", "扩容冷却（秒）", 5, 3600],
                    ["idleSeconds", "空闲回收（秒）", 30, 86400],
                    [
                        "cooldownSeconds",
                        split ? "缩容冷却（秒）" : "调整冷却（秒）",
                        5,
                        3600,
                    ],
                ],
            });
        }
        groups.push({
            label: "启动与缓存",
            fields: [
                ["startupTimeoutSeconds", "启动超时（秒）", 10, 3600],
                ["startupRetries", "启动重试次数", 0, 10],
                ["cacheLimitMiB", "缓存上限（MiB）", 256, 1048576],
                ["cacheRetentionDays", "缓存保留（天）", 1, 365],
            ],
        });
        // 只展示当前修订支持的参数，保留旧服务端的共用冷却行为。
        return groups
            .map(({ label, fields }) => ({
                label,
                fields: fields.filter(([key]) => saved.value[key] != null),
            }))
            .filter(({ fields }) => fields.length);
    });
    const fields = computed(() =>
        groups.value.flatMap((group) => group.fields),
    );
    const dirty = computed(
        () =>
            draft.value.mode !== saved.value.mode ||
            fields.value.some(([key]) => draft.value[key] !== saved.value[key]),
    );
    const invalid = computed(() => {
        for (const [key, label, min, max] of fields.value) {
            const value = draft.value[key];
            if (
                value == null ||
                !Number.isInteger(value) ||
                value < min ||
                value > max
            )
                return label + "须为 " + min + " 到 " + max + " 的整数。";
        }
        if (
            draft.value.mode === "AUTO" &&
            draft.value.minimum > draft.value.maximum
        )
            return "常驻实例数不能超过最大实例数。";
        return "";
    });
    function clearFeedback() {
        message.value = "";
        error.value = "";
    }
    function reset() {
        if (conflict.value) saved.value = pool.value.policy;
        draft.value = { ...saved.value };
        clearFeedback();
    }
    // 刷新进程快照不改动本地草稿。修订冲突时由操作人决定何时重新载入。
    watch([conflict, dirty, saving], () => {
        if (conflict.value && !dirty.value && !saving.value) reset();
    });

    async function save() {
        if (
            saving.value ||
            stale.value ||
            conflict.value ||
            !dirty.value ||
            invalid.value
        )
            return;
        saving.value = true;
        clearFeedback();
        try {
            const policy = { ...saved.value, mode: draft.value.mode };
            for (const [key] of fields.value)
                Object.assign(policy, { [key]: draft.value[key] });
            const result = await saveWorkerPool(pool.value.pool, policy);
            if (!result)
                throw new Error("未收到已保存的实例策略。请刷新节点核对。");
            saved.value = result;
            reset();
            message.value =
                "已保存修订 " + result.revision + "，主机将在下次同步时应用。";
            onSaved();
        } catch (e) {
            error.value = e instanceof Error ? e.message : "无法保存实例策略。";
        } finally {
            saving.value = false;
        }
    }

    return {
        saved,
        draft,
        groups,
        saving,
        message,
        error,
        conflict,
        dirty,
        invalid,
        clearFeedback,
        reset,
        save,
    };
}
