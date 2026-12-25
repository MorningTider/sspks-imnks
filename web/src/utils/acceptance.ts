import type {
    AcceptancePolicy,
    AcceptanceState,
    AcceptanceTask,
} from "../api/acceptance";
import type { Device } from "../api/devices";
import type { WorkflowStep } from "../api/upstreamWorkflow";

export const taskLabels: Record<AcceptanceState, string> = {
    AWAITING_AUTH: "待授权",
    QUEUED: "排队中",
    PREFLIGHT: "预检中",
    INSTALLING: "安装或升级中",
    RECONCILING: "核对设备状态",
    PASSED: "已通过",
    FAILED: "未通过",
    CANCELLED: "已取消",
    REVIEW: "待人工核实",
};

export function canCancel(state: AcceptanceState) {
    return [
        "AWAITING_AUTH",
        "QUEUED",
        "PREFLIGHT",
        "INSTALLING",
        "RECONCILING",
    ].includes(state);
}

export function canAuthorize(task: AcceptanceTask, now: number) {
    return (
        task.state === "AWAITING_AUTH" &&
        (task.deadline ?? task.createdAt + 86400000) > now
    );
}

export function guidance(state: AcceptanceState) {
    switch (state) {
        case "AWAITING_AUTH":
            return "每台测试设备单独授权。等待授权最长 24 小时，授权后才开始计算任务超时。";
        case "REVIEW":
            return "设备可能已经发生变更，发布已阻止。先核实已安装版本、服务、数据和备份，再决定如何恢复。请勿直接重复安装。";
        case "FAILED":
        case "CANCELLED":
            return "此任务未通过，相关制品不能继续发布。请检查设备、备份与失败原因，处理后新建流水线运行并重新授权。";
        case "PASSED":
            return "这台设备已通过。审批时会复核关联任务和候选摘要，全部符合要求才能放行。";
        default:
            return "任务正在处理。取消会阻止后续步骤，已开始的安装仍可能完成。";
    }
}

export function testTargets(devices: Device[]) {
    const available = (device: Device) =>
        device.enabled &&
        device.environment === "TEST" &&
        (device.acceptanceChannel === "AGENT" ||
            (device.acceptanceChannel !== "UNPAIRED" &&
                device.credentialConfigured &&
                !!device.fingerprint?.trim()));
    const eligible = devices.filter(available);
    const blocked = new Set(
        devices
            .filter((device) => !available(device))
            .map((device) => device.groupName),
    );
    const groups = [
        ...new Set(
            eligible
                .map((device) => device.groupName)
                .filter((group) => group && !blocked.has(group)),
        ),
    ];
    return { devices: eligible, groups };
}

export function defaultPolicy(): AcceptancePolicy {
    return {
        mode: "INSTALL",
        timeoutSeconds: 900,
        restart: false,
        dataPaths: [],
        checkMenu: false,
        checkBackup: false,
    };
}

export function readPolicy(value: string): AcceptancePolicy | null {
    try {
        const parsed = JSON.parse(value);
        if (!parsed || !["INSTALL", "UPGRADE"].includes(parsed.mode))
            return null;
        parsed.dataPaths ??= [];
        parsed.restart ??= false;
        parsed.checkMenu ??= false;
        parsed.checkBackup ??= false;
        if (
            !Array.isArray(parsed.dataPaths) ||
            !parsed.dataPaths.every(
                (value: unknown) => typeof value === "string",
            ) ||
            [
                parsed.deviceId,
                parsed.groupName,
                parsed.baseline,
                parsed.healthPath,
            ].some((value) => value != null && typeof value !== "string") ||
            [parsed.checkMenu, parsed.checkBackup, parsed.restart].some(
                (value) => typeof value !== "boolean",
            )
        )
            return null;
        return parsed;
    } catch {
        return null;
    }
}

export function isSpkMatrix(step?: WorkflowStep) {
    return step?.kind === "FOR_EACH" && step.value === "SPK_MATRIX";
}

export function matrixArchitectures(step?: WorkflowStep): string[] {
    const targets = step?.call?.argument;
    return isSpkMatrix(step) && Array.isArray(targets)
        ? targets.filter(
              (target): target is string => typeof target === "string",
          )
        : [];
}

export function verificationInputs(step: WorkflowStep, steps: WorkflowStep[]) {
    return steps.filter(
        (source) =>
            (source.kind === "VERIFY_SPK" || isSpkMatrix(source)) &&
            step.after.includes(source.id) &&
            (step.conditions?.[source.id] ?? "SUCCEEDED") === "SUCCEEDED" &&
            !step.routing?.predicates?.[source.id],
    );
}

// 仅为单一路径提供插入操作，保留自定义分支、路由和数据绑定。
export function simpleApproval(steps: WorkflowStep[], verified?: WorkflowStep) {
    if (!verified || (verified.kind !== "VERIFY_SPK" && !isSpkMatrix(verified)))
        return;
    const count = isSpkMatrix(verified)
        ? matrixArchitectures(verified).length
        : 1;
    if (!count || steps.length + count > 24) return;
    const next = steps.filter((node) => node.after.includes(verified.id));
    if (next.length !== 1) return;
    const approval = next[0];
    if (
        approval.kind !== "APPROVAL" ||
        approval.value === "WORKFLOW" ||
        approval.after.length !== 1 ||
        (approval.input && approval.input !== verified.id) ||
        approval.routing ||
        approval.values ||
        approval.conditions?.[verified.id]
    )
        return;
    return approval;
}

export function acceptanceError(step: WorkflowStep, steps: WorkflowStep[]) {
    const policy = readPolicy(step.value);
    if (!policy) return "验收配置格式无效，请检查配置或重置此节点。";
    const source = verificationInputs(step, steps).find(
        (item) => item.id === step.input,
    );
    if (!source)
        return "请直接连接校验套件节点或多架构矩阵，选择校验通过后提交的候选 SPK。";
    if (isSpkMatrix(source)) {
        if (
            !step.targetArchitecture ||
            !matrixArchitectures(source).includes(step.targetArchitecture)
        )
            return "请选择本节点验收的矩阵架构。";
    } else if (step.targetArchitecture)
        return "单包验收不能指定矩阵架构，请重新选择来源。";
    const scope = policy.groupName ?? policy.deviceId;
    if (
        (policy.groupName != null) === (policy.deviceId != null) ||
        !scope?.trim() ||
        scope.length > 128 ||
        /[\u0000-\u001f\u007f-\u009f]/.test(scope)
    )
        return "请选择一台测试设备或一个测试组。";
    if (
        !Number.isInteger(policy.timeoutSeconds) ||
        policy.timeoutSeconds < 120 ||
        policy.timeoutSeconds > 3600
    )
        return "验收超时应为 120 至 3600 的整数秒。";
    if (
        policy.mode === "UPGRADE" &&
        (!policy.baseline ||
            !/^[0-9]+(?:[._-][0-9]+)+$/.test(policy.baseline) ||
            policy.baseline.length > 128 ||
            !policy.dataPaths.length)
    )
        return "升级需指定有效的数字基准版本和至少一个不可变样本文件。";
    if (policy.mode === "INSTALL" && policy.baseline != null)
        return "全新安装无需基准版本。";
    if (
        policy.dataPaths.length > 16 ||
        new Set(policy.dataPaths).size !== policy.dataPaths.length ||
        policy.dataPaths.some(
            (path) =>
                path.length > 240 ||
                path.startsWith(".sspks-") ||
                path
                    .split("/")
                    .some(
                        (segment) =>
                            !/^[A-Za-z0-9_.-]+$/.test(segment) ||
                            segment === "." ||
                            segment === "..",
                    ),
        )
    )
        return "请填写 var 下不重复的相对路径，每段限英文、数字、点、下划线和连字符，每条最多 240 字符，共 16 条以内。";
    if ((policy.healthPort == null) !== (policy.healthPath == null))
        return "HTTP 健康检查需同时提供端口和路径。";
    if (
        policy.healthPort != null &&
        (!Number.isInteger(policy.healthPort) ||
            policy.healthPort < 1 ||
            policy.healthPort > 65535 ||
            !policy.healthPath ||
            !/^\/[A-Za-z0-9_./~-]{0,199}$/.test(policy.healthPath) ||
            policy.healthPath.includes("//") ||
            policy.healthPath.includes(".."))
    )
        return "请填写有效端口和以 / 开头的 HTTP 路径，不能包含查询参数、双斜杠或连续点。";
    return "";
}
