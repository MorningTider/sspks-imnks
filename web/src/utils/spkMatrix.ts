import type { WorkflowCall, WorkflowStep } from "../api/upstreamWorkflow";
import { isSpkMatrix, matrixArchitectures } from "./acceptance";
import { validArchitecture } from "./dsmTarget";

// CPU 家族、INFO 实际覆盖范围、套件身份和版本由服务端按修订内容判定。
export function matrixCallError(call?: WorkflowCall | null) {
    const targets = call?.argument;
    if (
        !call ||
        call.projectId ||
        call.input ||
        !Array.isArray(targets) ||
        targets.length < 2 ||
        targets.length > 16 ||
        !targets.every(validArchitecture) ||
        new Set(targets).size !== targets.length
    )
        return "请填写 2 至 16 个不重复的目标架构，使用固定的 JSON 数组。";
    const parallelism = call.concurrency ?? 1;
    if (!Number.isInteger(parallelism) || parallelism < 1 || parallelism > 16)
        return "矩阵并发数应为 1 至 16 的整数。";
    const body = call.steps ?? [];
    if (body.filter((step) => step.kind === "PACKAGE_SPK").length !== 1)
        return "矩阵内须有且只有一个「生成 SPK」节点。";
    const exits = body.filter(
        (step) => !body.some((next) => next.after.includes(step.id)),
    );
    if (exits.length !== 1 || exits[0].kind !== "VERIFY_SPK")
        return "矩阵须以「校验套件」作为唯一终点。";
    for (const step of body) {
        if (
            step.kind === "VERIFY_SPK" &&
            (step.targetArchitecture || step.settings?.checks?.targetModel)
        )
            return "矩阵中的校验须继承当前架构，请重新应用循环属性。";
        if (step.kind !== "BUILD_APPLICATION" && step.kind !== "PACKAGE_SPK")
            continue;
        const variants = step.settings?.variants ?? [];
        if (
            variants.length !== targets.length ||
            targets.some(
                (arch) =>
                    !variants.some(
                        ({ architecture, revision }) =>
                            architecture === arch && revision?.trim(),
                    ),
            )
        )
            return "请为每个架构选择已审批的构建和组包配置，再应用循环属性。";
    }
    return "";
}

export function matrixError(step: WorkflowStep, steps: WorkflowStep[]) {
    if (!isSpkMatrix(step)) return "";
    const issue = matrixCallError(step.call);
    if (issue) return issue;
    const checks = steps.filter(
        (node) => node.kind === "DEVICE_ACCEPTANCE" && node.input === step.id,
    );
    if (!checks.length) return "";
    const missing = matrixArchitectures(step).filter(
        (arch) => !checks.some((node) => node.targetArchitecture === arch),
    );
    if (missing.length)
        return (
            "已启用实机验收，请补齐这些架构的验收节点：" + missing.join("、")
        );
    return "";
}

export interface MatrixTarget {
    architecture: string;
    artifactId: string;
    childRunId: string;
    verifierId: string;
    firmware: string;
    model?: string | null;
}

// 运行输出可以来自旧版流水线。仅为已核对结构的目标提供子运行入口。
export function readTargets(targets: unknown): MatrixTarget[] {
    if (!Array.isArray(targets)) return [];
    return targets.filter(
        (target): target is MatrixTarget =>
            validArchitecture(target?.architecture) &&
            [target.artifactId, target.childRunId, target.verifierId].every(
                (field) => typeof field === "string" && !!field,
            ) &&
            typeof target.firmware === "string" &&
            (target.model == null || typeof target.model === "string"),
    );
}
