import type { BuildTask } from "../api/buildTasks";
import type {
    WorkflowKind,
    WorkflowRun,
    WorkflowNodeRun,
    WorkflowStep,
} from "../api/upstreamWorkflow";

export const workflowRunLabels: Record<WorkflowRun["state"], string> = {
    QUEUED: "排队中",
    RUNNING: "运行中",
    WAITING: "等待中",
    FAILED: "失败",
    CANCELLING: "取消中",
    CANCELLED: "已取消",
    SUCCEEDED: "完成",
};

// SUCCEEDED 只表示节点满足当时的放行策略。使用本次校验节点保存的说明，
// 不从组包状态或同一项目最近一份报告推断启动结果。
export function verificationSummaries(
    run: WorkflowRun,
    automatic?: ReadonlySet<string>,
) {
    const nodes = new Map(run.nodes.map((node) => [node.id, node]));
    const results: { id: string; message: string }[] = [];
    for (const { id, kind, value } of run.steps) {
        if (
            kind !== "VERIFY_SPK" &&
            !(kind === "BUILD_SPK" && automatic?.has(value))
        )
            continue;
        const node = nodes.get(id);
        if (!node) continue;
        if (node.state === "SKIPPED") {
            results.push({ id, message: "已跳过，未执行本节点验收。" });
        } else if (node.state === "SUCCEEDED" || node.state === "FAILED") {
            results.push({
                id,
                message:
                    node.message?.trim() ||
                    (node.state === "FAILED"
                        ? "校验失败，请查看节点日志。"
                        : "缺少验收说明，无法确认应用是否启动。"),
            });
        }
    }
    return results;
}

export function nodeFailureHint(
    kind: WorkflowKind | undefined,
    node: WorkflowNodeRun | undefined,
    task?: Pick<BuildTask, "id" | "state" | "failureStage">,
) {
    if (node?.state !== "FAILED") return "";
    if (kind === "PACKAGE_SPK") {
        // 构建详情异步返回，旧记录可能只有节点消息。不要混用其他节点或旧尝试的阶段。
        const stage =
            task && task.id === node.buildId && task.state === "FAILED"
                ? task.failureStage
                : null;
        if (
            stage
                ? stage === "validate-spk"
                : node.message === "组包失败 · 静态校验 SPK"
        ) {
            return "本次执行在组包后的静态校验阶段失败。请先查看校验日志，核对可执行文件架构、SPK 结构和元数据。重试通过后流程会继续，可能自动发布。";
        }
    }
    // 发布节点没有构建任务或单独的错误码，只匹配发布服务返回的依赖阻断消息。
    if (
        kind === "PUBLISH" &&
        (node.message?.startsWith("发布失败 · 依赖未满足 · ") ||
            node.message === "发布失败 · 必需依赖未满足，请查看依赖分析" ||
            node.message ===
                "发布失败 · 必需依赖缺失或无法核验，请检查目标架构、固件和可见套件源，详见依赖分析")
    ) {
        if (
            node.message?.includes("群晖下载中心不可用") ||
            node.message?.includes("群晖下载中心目录") ||
            node.message?.includes("群晖官方下载检查")
        ) {
            return "平台未能从群晖官方核实 DSM 运行依赖。请检查「服务连接与代理」中的外部套件源出口和目录时限。网络恢复后可只重试发布节点，无需重新构建。重试可能直接发布并继续后续流程。";
        }
        return "本次发布未通过 DSM 运行依赖检查。更换编译器无法补齐套件依赖，请核对目标架构、DSM 版本和可见套件源。重试可能直接发布并继续后续流程。";
    }
    return "";
}

export function rejectedNode(run: WorkflowRun, node: WorkflowNodeRun) {
    return (
        node.state === "SUCCEEDED" &&
        node.outputs?.approved === false &&
        run.steps.some(
            (step) =>
                step.id === node.id &&
                (step.kind === "APPROVAL" || step.kind === "GATE"),
        )
    );
}

// 同时存在多条分支时优先定位需要处理的节点，保留真实的审批结论。
export function traceNodeId(run: WorkflowRun) {
    const nodes = run.nodes;
    const current = run.steps[run.nextStep]?.id;
    const running = nodes.filter((n) => n.state === "RUNNING");
    return (
        nodes.find((n) => n.state === "FAILED")?.id ??
        nodes.find((n) => n.state === "WAITING")?.id ??
        running.find((n) => n.id === current)?.id ??
        running[0]?.id ??
        nodes.find((n) => rejectedNode(run, n))?.id ??
        (run.state === "SUCCEEDED"
            ? nodes.find(
                  (n) =>
                      n.buildId &&
                      run.steps.some(
                          (step) =>
                              step.kind === "BUILD_APPLICATION" &&
                              step.id === n.id,
                      ),
              )?.id
            : undefined) ??
        current ??
        run.steps.at(-1)?.id ??
        ""
    );
}

// 编排画布和运行页按同一份依赖关系分层，互不依赖的节点共用一列。
export function workflowLevels(steps: WorkflowStep[]) {
    const levels: WorkflowStep[][] = [];
    const depth = new Map<string, number>();
    const pending = [...steps];
    while (pending.length) {
        const ready = pending.findIndex((step) =>
            step.after.every((id) => depth.has(id)),
        );
        const [step] = pending.splice(Math.max(ready, 0), 1);
        const level =
            ready === -1
                ? levels.length
                : Math.max(-1, ...step.after.map((id) => depth.get(id) ?? -1)) +
                  1;
        depth.set(step.id, level);
        (levels[level] ??= []).push(step);
    }
    return levels;
}

const branchLabels = {
    TRUE: "成立",
    FALSE: "不成立",
    FAILED: "失败后",
    FINISHED: "结束后",
    WAITING_APPROVAL: "待审批",
    SUCCEEDED: "",
};

function branchName(from: WorkflowStep, to: WorkflowStep) {
    const condition = to.conditions?.[from.id];
    if (!condition) return "";
    if (["GATE", "APPROVAL"].includes(from.kind)) {
        if (condition === "TRUE") return "通过";
        if (condition === "FALSE") return "拒绝";
    }
    return branchLabels[condition];
}

function routeState(
    run: WorkflowRun["state"],
    node: WorkflowNodeRun["state"] | "REJECTED",
    taken: boolean,
    recorded: boolean,
) {
    if (node === "SKIPPED") return "unused";
    if (node === "PENDING") return "pending";
    if (!taken) return recorded ? "unused" : "unknown";
    if (node === "FAILED") return "failed";
    if (node === "RUNNING" && run === "RUNNING") return "running";
    if (node === "WAITING") return "waiting";
    if (node === "REJECTED") return "rejected";
    return "passed";
}

export function traceDiagram(run: WorkflowRun, available: number) {
    const levels = workflowLevels(run.steps);
    const rows = Math.max(1, ...levels.map((level) => level.length));
    const columns = Math.max(1, levels.length);
    const gap = 46,
        height = 56,
        pitch = height + 15,
        inset = 5;
    const width = Math.max(
        132,
        Math.min(
            216,
            Math.floor((available - inset * 2 + gap) / columns) - gap,
        ),
    );
    const extent = columns * (width + gap) - gap + inset * 2;
    const bottom = rows * pitch - 15 + inset;
    const results = new Map(run.nodes.map((n) => [n.id, n]));
    const nodes = levels.flatMap((level, column) =>
        level.map((step, row) => {
            const node = results.get(step.id);
            return {
                id: step.id,
                index: run.steps.indexOf(step),
                step,
                column,
                x: inset + column * (width + gap),
                y: inset + ((rows - level.length) / 2 + row) * pitch,
                state:
                    node && rejectedNode(run, node)
                        ? ("REJECTED" as const)
                        : (node?.state ?? "PENDING"),
                branch: "",
            };
        }),
    );
    const positions = new Map(nodes.map((n) => [n.id, n]));
    const lanes: number[] = [];
    const edges = nodes.flatMap((target) =>
        target.step.after.flatMap((parent) => {
            const source = positions.get(parent);
            if (!source) return [];
            const incoming = results.get(target.id)?.incoming;
            const taken = incoming?.includes(parent) === true;
            const branch = branchName(source.step, target.step);
            if (target.step.after.length === 1) target.branch = branch;
            // 历史快照未记录前序时，不能从源节点成功推断实际分支。
            const state = routeState(
                run.state,
                target.state,
                taken,
                incoming != null,
            );
            const x = source.x + width + 1,
                y = source.y + height / 2;
            const endX = target.x - 3,
                endY = target.y + height / 2;
            const mid = (x + endX) / 2;
            let d = `M ${x} ${y} C ${mid} ${y} ${mid} ${endY} ${endX} ${endY}`;
            // 跨列连线从卡片下方绕行，不穿过中间节点。
            if (target.column !== source.column + 1) {
                let lane = lanes.findIndex((last) => last < source.column);
                if (lane === -1) lane = lanes.length;
                lanes[lane] = target.column;
                const offset = bottom + 12 + lane * 9;
                d = `M ${x} ${y} h 11 V ${offset} H ${endX - 13} V ${endY} H ${endX}`;
            }
            return [{ from: parent, to: target.id, d, state, branch, taken }];
        }),
    );
    edges.sort((a, b) => Number(a.taken) - Number(b.taken));
    return {
        nodes,
        edges,
        width,
        height,
        extent,
        totalHeight: bottom + inset + (lanes.length ? lanes.length * 9 + 5 : 0),
    };
}
