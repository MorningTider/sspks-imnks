import type { WorkflowRun, WorkflowNodeRun } from "../api/upstreamWorkflow";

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
