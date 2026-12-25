import type {
    WorkflowCall,
    WorkflowKind,
    WorkflowStep,
} from "../api/upstreamWorkflow";
import type { LoopMode } from "../components/WorkflowLoopFields.vue";

export function inlineLoop(step?: WorkflowStep) {
    return Boolean(
        step?.call && !step.call.projectId && step.call.steps?.length,
    );
}

export function workflowDependsOn(
    step: WorkflowStep,
    id: string,
    steps: WorkflowStep[],
) {
    const pending = [...step.after];
    const seen = new Set<string>();
    while (pending.length) {
        const dependency = pending.pop()!;
        if (dependency === id) return true;
        if (seen.has(dependency)) continue;
        seen.add(dependency);
        pending.push(
            ...(steps.find((item) => item.id === dependency)?.after ?? []),
        );
    }
    return false;
}

export function loopBounds(steps: WorkflowStep[]) {
    return {
        entry: steps.find((step) => !step.after.length),
        exit: steps.find(
            (step) => !steps.some((next) => next.after.includes(step.id)),
        ),
    };
}

function copy(step: WorkflowStep): WorkflowStep {
    return JSON.parse(JSON.stringify(step));
}

function transferRoute(step: WorkflowStep, from: string, to: string) {
    step.after = step.after.map((id) => (id === from ? to : id));
    const outcome = step.conditions?.[from];
    if (step.conditions && outcome) {
        delete step.conditions[from];
        step.conditions[to] = outcome;
    }
}

export function makeLoopDraft(
    steps: WorkflowStep[],
    entry: WorkflowStep,
    exit: WorkflowStep,
    supportsLoop: (kind: WorkflowKind) => boolean,
    binds: (step: WorkflowStep, source: string) => boolean,
) {
    const members = steps.filter(
        (step) =>
            (step.id === entry.id ||
                workflowDependsOn(step, entry.id, steps)) &&
            (step.id === exit.id || workflowDependsOn(exit, step.id, steps)),
    );
    if (!members.length || members.some((step) => !supportsLoop(step.kind))) {
        throw new Error(
            "此范围包含当前循环不支持的节点。请先选择脚本、HTTP 或其他通用节点组成的路径。",
        );
    }
    const ids = new Set(members.map((step) => step.id));
    for (const step of steps) {
        const inside = ids.has(step.id);
        for (const predecessor of step.after) {
            if (ids.has(predecessor) === inside) continue;
            if (inside && step.id === entry.id && !binds(step, predecessor))
                continue;
            const outcome = step.conditions?.[predecessor];
            if (
                !inside &&
                predecessor === exit.id &&
                !binds(step, predecessor) &&
                !step.routing?.predicates?.[predecessor] &&
                outcome !== "TRUE" &&
                outcome !== "FALSE"
            )
                continue;
            throw new Error(
                "循环需要一个入口和一个出口。请先处理跨越循环范围的分支或数据绑定。",
            );
        }
    }
    const body = members.map((step) => {
        const item = copy(step);
        if (step.id === entry.id) {
            item.after = [];
            item.conditions = {};
            item.routing = null;
        }
        item.position = null;
        return item;
    });
    return { body, ids };
}

export function groupLoop(
    steps: WorkflowStep[],
    entry: WorkflowStep,
    exit: WorkflowStep,
    mode: LoopMode,
    call: WorkflowCall,
    ids: Set<string>,
    matrix = false,
) {
    const loop: WorkflowStep = {
        id: entry.id,
        kind: mode === "LIST" ? "FOR_EACH" : "REPEAT",
        name: "循环",
        value: matrix ? "SPK_MATRIX" : "",
        position: entry.position,
        after: [...entry.after],
        conditions: { ...entry.conditions },
        routing: entry.routing,
        call,
    };
    return steps.flatMap((step) => {
        if (step.id === entry.id) return [loop];
        if (ids.has(step.id)) return [];
        if (exit.id !== entry.id && step.after.includes(exit.id))
            transferRoute(step, exit.id, entry.id);
        return [step];
    });
}

export function ungroupLoop(steps: WorkflowStep[], loop: WorkflowStep) {
    const body = loop.call?.steps?.map(copy) ?? [];
    const { entry, exit } = loopBounds(body);
    if (!entry || !exit) return steps;
    entry.after = [...loop.after];
    entry.conditions = { ...loop.conditions };
    entry.routing = loop.routing;
    entry.position = loop.position;
    return steps.flatMap((step) => {
        if (step.id === loop.id) return body;
        if (step.after.includes(loop.id)) transferRoute(step, loop.id, exit.id);
        return [step];
    });
}
