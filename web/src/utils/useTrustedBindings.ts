import { computed, ref } from "vue";
import {
    approveTrustedBinding,
    getTrustedBinding,
    listTrustedBindings,
    restoreTrustedBinding,
    saveTrustedBinding,
} from "../api/trustedBindings";
import {
    authorizationDenied,
    revisionConflict,
    requestErrorCode,
} from "../api/request";
import type {
    BindingDetail,
    BindingField,
    BindingValues,
    TrustedBinding,
} from "../types/trustedBindings";
import { confirmAdmin } from "./adminConfirmation";

export function editable(row: TrustedBinding) {
    return (
        row.source === "BASELINE" &&
        row.activeRevision != null &&
        row.latestRevision != null
    );
}

function fieldProblem(field: BindingField, value: string | number) {
    if (field.type === "string")
        return typeof value === "string" && value.trim() ? "" : "请填写内容";
    if (typeof value !== "number" || !Number.isSafeInteger(value))
        return "请输入整数";
    if (field.minimum != null && value < field.minimum)
        return "最小值为 " + field.minimum;
    if (field.maximum != null && value > field.maximum)
        return "最大值为 " + field.maximum;
    return "";
}

// 只保留服务端声明的可见字段。路径是完整键名，不在浏览器内还原嵌套配置。
function pick(data: BindingDetail, fields: BindingField[]) {
    return Object.fromEntries(
        fields.map((field) => {
            const value = data.values[field.path];
            if (
                !Object.hasOwn(data.values, field.path) ||
                fieldProblem(field, value)
            )
                throw new Error();
            return [field.path, value];
        }),
    );
}

export function useTrustedBindings() {
    const rows = ref<TrustedBinding[]>([]);
    const detail = ref<BindingDetail>();
    const active = ref<BindingValues>({});
    const draft = ref<BindingValues>({});
    const revision = ref(0);
    const busy = ref(false);
    const error = ref("");
    const notice = ref("");
    const selected = computed(() =>
        rows.value.find((item) => item.packageId === detail.value?.packageId),
    );
    const version = computed(() =>
        detail.value?.history.find(
            (entry) => entry.revision === revision.value,
        ),
    );
    const latest = computed(
        () => detail.value?.latestRevision === revision.value,
    );
    const dirty = computed(
        () =>
            !!detail.value?.fields.some(
                ({ path }) => draft.value[path] !== detail.value!.values[path],
            ),
    );
    const changes = computed(
        () =>
            detail.value?.fields.filter(
                ({ path }) => draft.value[path] !== active.value[path],
            ) ?? [],
    );
    const problem = computed(() => {
        for (const field of detail.value?.fields ?? []) {
            const reason = fieldProblem(field, draft.value[field.path]);
            if (reason) return field.label + " · " + reason;
        }
        return "";
    });
    const canApprove = computed(
        () =>
            latest.value &&
            !dirty.value &&
            !!version.value &&
            !version.value.approvedBy &&
            revision.value > detail.value!.activeRevision,
    );
    const canRestore = computed(
        () => version.value?.approvedAt != null && !latest.value,
    );

    function discard() {
        return confirmAdmin({
            title: "放弃受信绑定的未保存修改？",
            message:
                "切换后将重新读取模板，当前输入会丢失。已保存的修订保持不变。",
            confirmLabel: "放弃修改",
        });
    }

    async function perform(run: () => Promise<void>, switching = false) {
        if (busy.value) return;
        busy.value = true;
        try {
            if (switching && dirty.value && !(await discard())) return;
            error.value = notice.value = "";
            await run();
        } catch (reason) {
            if (authorizationDenied(reason))
                error.value = "无权限操作受信绑定，请核对管理员登录状态。";
            else if (requestErrorCode(reason) === "0010053")
                error.value =
                    "参数不完整或超出允许范围，请核对相对路径和版本条件。";
            else if (requestErrorCode(reason) === "0010051")
                error.value = "未找到可管理的受信绑定或修订，请刷新列表。";
            else if (revisionConflict(reason))
                error.value =
                    "修订或审批状态已改变。请保留需要的修改，重新载入最新修订后核对。";
            else
                error.value =
                    "操作未能确认，请检查字段格式和平台状态，刷新核对后再试。";
        } finally {
            busy.value = false;
        }
    }

    function refresh() {
        return perform(async () => {
            rows.value = [];
            detail.value = undefined;
            draft.value = active.value = {};
            const data = await listTrustedBindings();
            if (!data) throw new Error();
            rows.value = data;
        }, true);
    }

    async function show(
        row: TrustedBinding,
        data: BindingDetail | null,
        requested?: number,
    ) {
        if (!data || data.packageId !== row.packageId) throw new Error();
        const current = requested ?? data.latestRevision;
        if (!data.history.some((item) => item.revision === current))
            throw new Error();
        const values = pick(data, data.fields);
        let effective = values;
        if (current !== data.activeRevision) {
            const base = detail.value;
            if (
                base?.packageId === row.packageId &&
                base.activeRevision === data.activeRevision
            ) {
                effective = active.value;
            } else {
                const snapshot = await getTrustedBinding(
                    row.packageId,
                    data.activeRevision,
                );
                if (
                    !snapshot ||
                    snapshot.packageId !== row.packageId ||
                    snapshot.activeRevision !== data.activeRevision ||
                    snapshot.latestRevision !== data.latestRevision
                )
                    throw new Error();
                effective = pick(snapshot, data.fields);
            }
        }
        row.activeRevision = data.activeRevision;
        row.latestRevision = data.latestRevision;
        detail.value = { ...data, values };
        revision.value = current;
        active.value = effective;
        draft.value = { ...values };
    }

    function open(item: TrustedBinding, requested?: number) {
        const row = rows.value.find(
            (entry) => entry.packageId === item.packageId,
        );
        if (!row || !editable(row)) return;
        return perform(
            async () =>
                show(
                    row,
                    await getTrustedBinding(row.packageId, requested),
                    requested,
                ),
            true,
        );
    }

    function save() {
        const row = selected.value,
            data = detail.value;
        if (!row || !data || !latest.value || !dirty.value || problem.value)
            return;
        return perform(async () => {
            const result = await saveTrustedBinding(
                row.packageId,
                data.latestRevision,
                pick({ ...data, values: draft.value }, data.fields),
            );
            await show(row, result);
            notice.value = "已保存待审批修订。审批前继续使用原生效版本。";
        });
    }

    function approve() {
        const row = selected.value,
            data = detail.value;
        if (!row || !data || !canApprove.value) return;
        return perform(async () => {
            if (
                !(await confirmAdmin({
                    title: "批准并启用此修订？",
                    message:
                        row.packageId +
                        " · 修订 " +
                        data.latestRevision +
                        "，相对生效版变更 " +
                        changes.value.length +
                        " 项。请确认全部改动，审批通过后生效。",
                    confirmLabel: "批准并启用",
                }))
            )
                return;
            await show(
                row,
                await approveTrustedBinding(row.packageId, data.latestRevision),
            );
            notice.value = "修订 " + revision.value + " 已审批生效。";
        });
    }

    function restore() {
        const row = selected.value,
            data = detail.value;
        if (!row || !data || !canRestore.value) return;
        return perform(async () => {
            if (
                !(await confirmAdmin({
                    title: "以历史版本创建回滚草稿？",
                    message:
                        row.packageId +
                        " · 将复制修订 " +
                        revision.value +
                        " 的参数。最新修订会保留，回滚草稿需重新审批。",
                    confirmLabel: "创建回滚草稿",
                }))
            )
                return;
            const result = await restoreTrustedBinding(
                row.packageId,
                revision.value,
                data.latestRevision,
            );
            await show(row, result);
            notice.value = "已创建回滚草稿，审批通过后生效。";
        });
    }
    return {
        rows,
        detail,
        active,
        draft,
        revision,
        busy,
        error,
        notice,
        selected,
        version,
        latest,
        dirty,
        changes,
        problem,
        canApprove,
        canRestore,
        refresh,
        open,
        save,
        approve,
        restore,
    };
}
