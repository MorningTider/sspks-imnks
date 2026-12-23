<script setup lang="ts">
import {
    computed,
    nextTick,
    onBeforeUnmount,
    onMounted,
    ref,
    useId,
} from "vue";
import { workflowLevels } from "../utils/workflowTrace";
import ContextActionMenu, { type ContextAction } from "./ContextActionMenu.vue";
import { detectsGit, resourceModes } from "../utils/workflowResources";
import type {
    WorkflowBranch,
    WorkflowKind,
    WorkflowPosition,
    WorkflowStep,
} from "../api/upstreamWorkflow";

const props = defineProps<{
    steps: WorkflowStep[];
    active: string;
    editable: boolean;
    selectedLink?: Edge | null;
    traversedLinks?: string[];
    runningNodes?: string[];
    returnLink?: Edge | null;
    accepting?: boolean;
    nested?: boolean;
    canRemove?: boolean;
    trigger?: { detail: string; selected: boolean; title?: string };
    entries?: {
        id: string;
        title: string;
        detail: string;
        selected: boolean;
        enabled: boolean;
        roots: string[];
    }[];
    labels: Partial<
        Record<WorkflowKind, { name: string; output: string; color: string }>
    >;
    status: (index: number) => string;
}>();
const emit = defineEmits<{
    select: [id: string];
    selectTrigger: [id?: string];
    move: [id: string, position: WorkflowPosition];
    connect: [from: string, to: string, branch?: WorkflowBranch];
    disconnect: [from: string, to: string];
    moveLink: [link: Edge, point: WorkflowPosition];
    reconnect: [from: string, to: string];
    selectLink: [link: Edge | null];
    remove: [id: string];
    duplicate: [id: string];
    layout: [];
    addAt: [key: string, clientX: number, clientY: number];
    expandBuild: [id: string];
}>();

type Edge = { from: string; to: string };
type Side = "left" | "right" | "top" | "bottom";
type DiagramNode = WorkflowPosition & {
    width: number;
    inputSide: Side;
    outputSide: Side;
};

type Gesture = {
    mode: "move" | "wire" | "edge" | "reconnect";
    endpoint?: "from" | "to";
    edge?: Edge;
    branch?: WorkflowBranch;
    id: string;
    pointerId: number;
    start: WorkflowPosition;
    offset: WorkflowPosition;
    point: WorkflowPosition;
    moved: boolean;
};

const arrowId = useId();
const nodeWidth = 182;
const nodeHeight = 86;
const rowHeight = 120;
const columnWidth = 236;
const triggerHeight = 72;
const minZoom = 0.05;
const maxZoom = 1.75;
const triggers = computed(() => [
    ...(props.trigger
        ? [
              {
                  ...props.trigger,
                  id: "",
                  title: props.trigger.title || "触发节点",
                  enabled: true,
                  roots: null,
              },
          ]
        : []),
    ...(props.entries ?? []),
]);
const viewport = ref<HTMLDivElement>();
const surface = ref<HTMLDivElement>();
const viewportWidth = ref(0);
const viewportHeight = ref(0);
const zoom = ref(1);
const zoomDisplay = computed(() => Math.round(zoom.value * 100));
let initialSize = true;
const pan = ref<{
    pointer: number;
    start: WorkflowPosition;
    scroll: WorkflowPosition;
}>();
const gesture = ref<Gesture>();
const activeEdge = ref<Edge>();
const armed = ref<{ id: string; branch?: WorkflowBranch }>();
const context = ref<{
    x: number;
    y: number;
    id?: string;
    edge?: Edge;
    trigger?: string;
}>();
const contextActions = computed<ContextAction[]>(() => {
    const target = context.value;
    if (target?.edge)
        return [
            {
                id: "edit-edge",
                title: props.editable ? "编辑连线属性" : "查看连线属性",
            },
            {
                id: "remove-edge",
                title: "删除连线",
                disabled:
                    !props.editable || target.edge.from === target.edge.to,
                danger: true,
            },
        ];
    if (target?.trigger !== undefined)
        return [{ id: "trigger", title: "查看触发设置" }];
    if (target?.id) {
        const step = props.steps.find((item) => item.id === target.id);
        const kind = step?.kind;
        return [
            { id: "select", title: props.editable ? "配置节点" : "查看节点" },
            ...(props.editable ? [{ id: "connect", title: "添加连接线" }] : []),
            ...(props.editable && !props.nested
                ? [
                      {
                          id: "duplicate",
                          title: "复制节点",
                          disabled:
                              kind === "DETECT" ||
                              kind === "IMPORT_SPK" ||
                              Boolean(
                                  step?.call?.steps?.length &&
                                  !step.call.projectId,
                              ) ||
                              props.steps.length >= 24,
                      },
                      { id: "remove", title: "移除节点", danger: true },
                  ]
                : []),
        ];
    }
    if (props.nested)
        return [
            { id: "layout", title: "自动排列", disabled: !props.steps.length },
        ];
    return props.editable
        ? [
              {
                  id: "SCRIPT",
                  title: "在此添加脚本",
                  disabled: props.steps.length >= 24,
              },
              {
                  id: "IF",
                  title: "在此添加条件判断",
                  disabled: props.steps.length >= 24,
              },
              {
                  id: "layout",
                  title: "自动排列",
                  disabled: !props.steps.length,
              },
          ]
        : [{ id: "origin", title: "回到画布起点" }];
});
const outputBranches = [
    { id: "TRUE", label: "成立" },
    { id: "FALSE", label: "不成立" },
] as const;
let observer: ResizeObserver | undefined;

onMounted(() => {
    if (!viewport.value) return;
    observer = new ResizeObserver(([entry]) => {
        viewportWidth.value = entry.contentRect.width;
        viewportHeight.value = entry.contentRect.height;
        if (initialSize && viewportWidth.value > 0) {
            initialSize = false;
            const ratio = viewportWidth.value / diagram.value.width;
            zoom.value = Math.min(1, Math.max(0.78, ratio));
        }
    });
    observer.observe(viewport.value);
    window.addEventListener("pointermove", moveGesture);
    window.addEventListener("pointerup", finishGesture);
    window.addEventListener("pointercancel", cancelGesture);
    window.addEventListener("blur", cancelGesture);
});

onBeforeUnmount(() => {
    observer?.disconnect();
    window.removeEventListener("pointermove", moveGesture);
    window.removeEventListener("pointerup", finishGesture);
    window.removeEventListener("pointercancel", cancelGesture);
    window.removeEventListener("blur", cancelGesture);
});

const diagram = computed(() => {
    const levels = workflowLevels(props.steps);
    const offsets: number[] = [];
    let currentX = 26;
    for (let index = 0; index < levels.length; index++) {
        offsets.push(currentX);
        currentX += columnWidth;
    }
    const laneCount = Math.max(1, ...levels.map((level) => level.length));
    const nodes = levels.flatMap((level, column) =>
        level.map((step, row) => {
            const moving = gesture.value;
            const position =
                moving?.mode === "move" && moving.id === step.id && moving.moved
                    ? moving.point
                    : step.position;
            const index = props.steps.indexOf(step);
            const reverse = props.nested && Math.floor(index / 3) % 2 === 1;
            return {
                step,
                inputSide: (props.nested && index > 0 && index % 3 === 0
                    ? "top"
                    : reverse
                      ? "right"
                      : "left") as Side,
                outputSide: (props.nested &&
                index % 3 === 2 &&
                index + 1 < props.steps.length
                    ? "bottom"
                    : reverse
                      ? "left"
                      : "right") as Side,
                width: nodeWidth,
                x: position?.x ?? offsets[column],
                y:
                    position?.y ??
                    ((laneCount - level.length) / 2 + row) * rowHeight + 30,
            };
        }),
    );
    const byId = new Map(nodes.map((node) => [node.step.id, node]));
    const paths = nodes.flatMap((node) =>
        node.step.after.flatMap((id) => {
            const from = byId.get(id);
            if (!from) return [];
            const inputNames =
                node.step.values?.inputs
                    .filter((port) => port.binding?.stepId === id)
                    .map((port) => port.name) ?? [];
            const condition = node.step.conditions?.[id];
            const predicate = node.step.routing?.predicates?.[id];
            const join = node.step.routing?.join;
            const loop =
                !from.step.call?.projectId && from.step.call?.steps?.length;
            const label = predicate
                ? "判定"
                : join === "ANY"
                  ? "任一汇合"
                  : join === "ALL"
                    ? "全部汇合"
                    : loop
                      ? "循环退出"
                      : "";
            const conditionLabel =
                condition === "FAILED"
                    ? "失败后"
                    : condition === "WAITING_APPROVAL"
                      ? "待人工审批"
                      : condition === "FINISHED"
                        ? "结束后"
                        : condition === "TRUE"
                          ? branchLabel(from.step, "TRUE", "成立")
                          : condition === "FALSE"
                            ? branchLabel(from.step, "FALSE", "不成立")
                            : "";
            const start = output(
                from,
                condition === "TRUE" || condition === "FALSE"
                    ? condition
                    : undefined,
            );
            const end = input(node);
            const waypoint =
                gesture.value?.edge?.from === from.step.id &&
                gesture.value?.edge?.to === node.step.id &&
                gesture.value.moved
                    ? gesture.value.point
                    : node.step.routing?.waypoints?.[from.step.id];
            const route = waypoint
                ? {
                      path: `M ${start.x} ${start.y} L ${waypoint.x} ${waypoint.y} L ${end.x} ${end.y}`,
                      midpoint: waypoint,
                  }
                : props.nested
                  ? stageEdge(from, node, start, end)
                  : routeEdge(start, end, nodes);
            return [
                {
                    from: id,
                    to: node.step.id,
                    key: id + "/" + node.step.id,
                    label:
                        nodeTitle(from.step) +
                        " → " +
                        nodeTitle(node.step) +
                        (conditionLabel ? " · " + conditionLabel : "") +
                        (label ? " · " + label : "") +
                        (inputNames.length
                            ? " · 输入 " + inputNames.join("、")
                            : ""),
                    inputNames,
                    conditionLabel: [conditionLabel, label]
                        .filter(Boolean)
                        .join(" · "),
                    predicate,
                    join,
                    loop,
                    condition,
                    midpoint: route.midpoint,
                    start,
                    end,
                    d: route.path,
                },
            ];
        }),
    );
    const loops = props.nested
        ? props.returnLink
            ? [props.returnLink]
            : []
        : nodes
              .filter(
                  ({ step }) =>
                      !step.call?.projectId && step.call?.steps?.length,
              )
              .map(({ step }) => ({ from: step.id, to: step.id }));
    for (const loop of loops) {
        const returnFrom = byId.get(loop.from);
        const returnTo = byId.get(loop.to);
        if (!returnFrom || !returnTo) continue;
        const start = output(returnFrom);
        const end = input(returnTo);
        const level = Math.max(returnFrom.y, returnTo.y) + nodeHeight + 22;
        paths.push({
            ...loop,
            key: "loop/" + loop.from + "/" + loop.to,
            label:
                nodeTitle(returnFrom.step) +
                " → " +
                nodeTitle(returnTo.step) +
                " · 循环回线",
            inputNames: [],
            conditionLabel: "循环回线",
            predicate: undefined,
            join: undefined,
            loop: 1,
            condition: undefined,
            midpoint: { x: (start.x + end.x) / 2, y: level },
            start,
            end,
            d: `M ${start.x} ${start.y} h 12 V ${level} H ${Math.max(2, end.x - 12)} V ${end.y} H ${end.x}`,
        });
    }
    const origin = byId.get(gesture.value?.id ?? armed.value?.id ?? "");
    const pendingWire =
        gesture.value?.mode === "wire" && gesture.value.moved && origin
            ? curve(output(origin, gesture.value.branch), gesture.value.point)
            : "";
    return {
        width: Math.max(
            viewportWidth.value,
            triggers.value.length * 176,
            256,
            ...nodes.map((node) => node.x + node.width + 28),
            ...paths.map((line) => line.midpoint.x + 28),
        ),
        height: Math.max(
            150,
            ...paths.map((line) => line.midpoint.y + 32),
            ...nodes.map(
                (node) => node.y + nodeHeight + (loops.length ? 48 : 32),
            ),
        ),
        nodes,
        paths,
        pendingWire,
    };
});

const laneHeight = computed(() => (triggers.value.length ? triggerHeight : 0));
const worldWidth = computed(() => diagram.value.width * zoom.value);
const worldHeight = computed(
    () => (diagram.value.height + laneHeight.value) * zoom.value,
);
const worldLeft = computed(() =>
    Math.max(0, (viewportWidth.value - worldWidth.value) / 2),
);

const selectedEdge = computed(() => {
    const link = props.nested ? activeEdge.value : props.selectedLink;
    return diagram.value.paths.find(
        (edge) => edge.from === link?.from && edge.to === link?.to,
    );
});

function anchor(
    node: DiagramNode,
    side: Side,
    fraction = 0.5,
): WorkflowPosition {
    switch (side) {
        case "top":
            return { x: node.x + node.width * fraction, y: node.y };
        case "bottom":
            return {
                x: node.x + node.width * fraction,
                y: node.y + nodeHeight,
            };
        case "left":
            return { x: node.x, y: node.y + nodeHeight * fraction };
        case "right":
            return {
                x: node.x + node.width,
                y: node.y + nodeHeight * fraction,
            };
    }
}

function output(node: DiagramNode, branch?: WorkflowBranch) {
    return anchor(
        node,
        node.outputSide,
        branch === "TRUE" ? 0.25 : branch === "FALSE" ? 0.75 : 0.5,
    );
}

function input(node: DiagramNode) {
    return anchor(node, node.inputSide);
}

function stageEdge(
    from: DiagramNode,
    to: DiagramNode,
    start: WorkflowPosition,
    end: WorkflowPosition,
) {
    const midpoint = { x: (start.x + end.x) / 2, y: (start.y + end.y) / 2 };
    if (start.x === end.x || start.y === end.y)
        return {
            path: `M ${start.x} ${start.y} L ${end.x} ${end.y}`,
            midpoint,
        };
    const projected = (
        point: WorkflowPosition,
        side: Side,
        spacing: number,
    ) => {
        switch (side) {
            case "top":
                return { x: point.x, y: point.y - spacing };
            case "bottom":
                return { x: point.x, y: point.y + spacing };
            case "left":
                return { x: point.x - spacing, y: point.y };
            case "right":
                return { x: point.x + spacing, y: point.y };
        }
    };
    const out = projected(start, from.outputSide, 16);
    const entry = projected(end, to.inputSide, 16);
    const lane =
        from.y === to.y
            ? Math.max(6, from.y - 15)
            : (from.y + to.y + nodeHeight) / 2;
    return {
        path: `M ${start.x} ${start.y} L ${out.x} ${out.y} V ${lane} H ${entry.x} V ${entry.y} L ${end.x} ${end.y}`,
        midpoint: { x: midpoint.x, y: lane },
    };
}

function curve(from: WorkflowPosition, to: WorkflowPosition) {
    const bend = Math.min(100, Math.max(24, Math.abs(to.x - from.x) / 2));
    return `M ${from.x} ${from.y} C ${from.x + bend} ${from.y} ${to.x - bend} ${to.y} ${to.x} ${to.y}`;
}

function routeEdge(
    from: WorkflowPosition,
    to: WorkflowPosition,
    nodes: (WorkflowPosition & { width: number })[],
) {
    const side = 20;
    const blockers = nodes.filter(
        (node) =>
            node.x > from.x &&
            node.x + node.width < to.x &&
            node.y < Math.max(from.y, to.y) + 8 &&
            node.y + nodeHeight > Math.min(from.y, to.y) - 8,
    );
    if (!blockers.length && to.x >= from.x) {
        return {
            path: curve(from, to),
            midpoint: { x: (from.x + to.x) / 2, y: (from.y + to.y) / 2 },
        };
    }
    const lane = Math.max(
        6,
        Math.min(from.y, to.y, ...blockers.map((node) => node.y)) -
            nodeHeight / 2 -
            side,
    );
    const turnOut = from.x + side;
    const turnIn = to.x - side;
    return {
        path: `M ${from.x} ${from.y} H ${turnOut} V ${lane} H ${turnIn} V ${to.y} H ${to.x}`,
        midpoint: { x: (turnOut + turnIn) / 2, y: lane },
    };
}

const triggerPaths = computed(() => {
    const layout = diagram.value;
    if (triggers.value.length < 2) return [];
    return triggers.value.flatMap((trigger, index) =>
        layout.nodes
            .filter(
                (node) =>
                    !node.step.after.length &&
                    (!trigger.roots || trigger.roots.includes(node.step.id)),
            )
            .map((node) => ({
                id: trigger.id + "/" + node.step.id,
                enabled: trigger.enabled,
                selected: trigger.selected,
                path: `M ${index * 176 + 96} 0 V 14 H ${node.x - 13} V ${input(node).y} H ${node.x}`,
            })),
    );
});

function pointOnSurface(clientX: number, clientY: number) {
    const bounds = surface.value?.getBoundingClientRect();
    return {
        x: (clientX - (bounds?.left ?? 0)) / zoom.value,
        y: (clientY - (bounds?.top ?? 0)) / zoom.value,
    };
}

function changeZoom(factor: number) {
    return setZoom(zoom.value * factor);
}

function commitZoom(event: Event) {
    const input = event.target as HTMLInputElement;
    const percentage = input.valueAsNumber;
    if (Number.isFinite(percentage)) void setZoom(percentage / 100);
    input.value = String(zoomDisplay.value);
}

async function setZoom(value: number) {
    const scroll = viewport.value;
    if (!scroll) return;
    const centerX =
        Math.max(
            0,
            scroll.scrollLeft + scroll.clientWidth / 2 - worldLeft.value,
        ) / zoom.value;
    const centerY = (scroll.scrollTop + scroll.clientHeight / 2) / zoom.value;
    zoom.value = Math.max(minZoom, Math.min(maxZoom, value));
    await nextTick();
    scroll.scrollTo({
        left: worldLeft.value + centerX * zoom.value - scroll.clientWidth / 2,
        top: centerY * zoom.value - scroll.clientHeight / 2,
    });
}

async function fitView() {
    const scroll = viewport.value;
    if (!scroll) return;
    zoom.value = Math.max(
        minZoom,
        Math.min(
            1,
            scroll.clientWidth / diagram.value.width,
            (scroll.clientHeight - 44) /
                (diagram.value.height + laneHeight.value),
        ),
    );
    await nextTick();
    scroll.scrollTo({ left: 0, top: 0 });
}

function startPan(event: PointerEvent) {
    const scroll = viewport.value;
    if (
        !scroll ||
        event.button !== 0 ||
        !event.isPrimary ||
        !(event.target instanceof Element) ||
        event.target.closest("button, [data-edge-from]")
    )
        return;
    scroll.setPointerCapture(event.pointerId);
    pan.value = {
        pointer: event.pointerId,
        start: { x: event.clientX, y: event.clientY },
        scroll: { x: scroll.scrollLeft, y: scroll.scrollTop },
    };
}

function panCanvas(event: PointerEvent) {
    const active = pan.value;
    if (active?.pointer !== event.pointerId) return;
    viewport.value?.scrollTo({
        left: active.scroll.x + active.start.x - event.clientX,
        top: active.scroll.y + active.start.y - event.clientY,
    });
}

function stopPan() {
    pan.value = undefined;
}

function clampPosition(point: WorkflowPosition): WorkflowPosition {
    return {
        x: Math.round(Math.max(16, Math.min(12000, point.x))),
        y: Math.round(Math.max(20, Math.min(12000, point.y))),
    };
}

function dropPosition(
    clientX: number,
    clientY: number,
): WorkflowPosition | null {
    const bounds = viewport.value?.getBoundingClientRect();
    if (
        !bounds ||
        clientX < bounds.left ||
        clientX >= bounds.right ||
        clientY < bounds.top ||
        clientY >= bounds.bottom
    )
        return null;
    const point = pointOnSurface(clientX, clientY);
    if (point.y < 0) return null;
    return clampPosition({
        x: point.x - nodeWidth / 2,
        y: point.y - nodeHeight / 2,
    });
}

function suggestedPosition(): WorkflowPosition {
    const nodes = diagram.value.nodes;
    const current = nodes.find((node) => node.step.id === props.active);
    const beside = current && {
        x: current.x + current.width + columnWidth - nodeWidth,
        y: current.y,
    };
    if (
        beside &&
        beside.x + nodeWidth < viewportWidth.value &&
        !nodes.some(
            (node) =>
                Math.abs(node.x - beside.x) < nodeWidth + 16 &&
                Math.abs(node.y - beside.y) < nodeHeight + 16,
        )
    )
        return clampPosition(beside);
    return clampPosition({
        x: (viewportWidth.value - nodeWidth) / 2,
        y: Math.max(24, ...nodes.map((node) => node.y + rowHeight)),
    });
}

function snapshot(): Record<string, WorkflowPosition> {
    return Object.fromEntries(
        diagram.value.nodes.map((node) => [node.step.id, clampPosition(node)]),
    );
}

function reveal(id: string) {
    const card = Array.from(
        surface.value?.querySelectorAll<HTMLElement>("[data-workflow-node]") ??
            [],
    ).find((item) => item.dataset.workflowNode === id);
    card?.scrollIntoView({ block: "nearest", inline: "nearest" });
}

defineExpose({ dropPosition, suggestedPosition, snapshot, reveal, fitView });

function branchLabel(
    step: WorkflowStep,
    branch: WorkflowBranch,
    label: string,
) {
    return ["GATE", "APPROVAL"].includes(step.kind)
        ? branch === "TRUE"
            ? "通过"
            : "拒绝"
        : label;
}

function nodeTitle(step: WorkflowStep) {
    return step.name || props.labels[step.kind]?.name || step.kind;
}

function chooseNode(id: string) {
    activeEdge.value = undefined;
    emit("select", id);
}

function startGesture(
    event: PointerEvent,
    id: string,
    mode: Gesture["mode"],
    nodePosition: WorkflowPosition,
    branch?: WorkflowBranch,
) {
    if (!props.editable || event.button !== 0 || !event.isPrimary) return;
    if (mode === "move" && armed.value) return;
    const target = event.currentTarget as HTMLButtonElement;
    target.setPointerCapture(event.pointerId);
    const point = pointOnSurface(event.clientX, event.clientY);
    gesture.value = {
        mode,
        id,
        branch,
        pointerId: event.pointerId,
        start: { x: event.clientX, y: event.clientY },
        offset: { x: point.x - nodePosition.x, y: point.y - nodePosition.y },
        point: nodePosition,
        moved: false,
    };
    armed.value = undefined;
    chooseNode(id);
}

function startEdgeGesture(
    event: PointerEvent,
    edge: Edge,
    midpoint: WorkflowPosition,
) {
    if (
        !props.editable ||
        props.nested ||
        edge.from === edge.to ||
        event.button !== 0 ||
        !event.isPrimary
    )
        return;
    (event.currentTarget as SVGElement).setPointerCapture(event.pointerId);
    gesture.value = {
        mode: "edge",
        edge,
        id: edge.to,
        pointerId: event.pointerId,
        start: { x: event.clientX, y: event.clientY },
        offset: { x: 0, y: 0 },
        point: midpoint,
        moved: false,
    };
    selectEdge(edge);
}

function startReconnect(
    event: PointerEvent,
    edge: Edge,
    endpoint: "from" | "to",
) {
    if (!props.editable || event.button !== 0 || !event.isPrimary) return;
    (event.currentTarget as SVGElement).setPointerCapture(event.pointerId);
    const start = { x: event.clientX, y: event.clientY };
    gesture.value = {
        mode: "reconnect",
        edge,
        endpoint,
        id: edge.to,
        pointerId: event.pointerId,
        start,
        offset: { x: 0, y: 0 },
        point: pointOnSurface(event.clientX, event.clientY),
        moved: false,
    };
}

function moveGesture(event: PointerEvent) {
    const active = gesture.value;
    if (!active || active.pointerId !== event.pointerId) return;
    if (
        !active.moved &&
        Math.hypot(
            event.clientX - active.start.x,
            event.clientY - active.start.y,
        ) < 5
    )
        return;
    active.moved = true;
    const bounds = viewport.value?.getBoundingClientRect();
    if (bounds && viewport.value) {
        const scroll = viewport.value;
        if (event.clientX > bounds.right - 24 && event.clientX < bounds.right)
            scroll.scrollLeft += 18;
        if (event.clientX < bounds.left + 24 && event.clientX > bounds.left)
            scroll.scrollLeft -= 18;
        if (event.clientY > bounds.bottom - 24 && event.clientY < bounds.bottom)
            scroll.scrollTop += 18;
        if (event.clientY < bounds.top + 24 && event.clientY > bounds.top)
            scroll.scrollTop -= 18;
    }
    const point = pointOnSurface(event.clientX, event.clientY);
    active.point =
        active.mode === "move"
            ? clampPosition({
                  x: point.x - active.offset.x,
                  y: point.y - active.offset.y,
              })
            : active.mode === "edge"
              ? {
                    x: Math.max(0, Math.min(12000, Math.round(point.x))),
                    y: Math.max(
                        0,
                        Math.min(12000, Math.round(point.y - laneHeight.value)),
                    ),
                }
              : point;
}

function finishGesture(event: PointerEvent) {
    const active = gesture.value;
    if (!active || active.pointerId !== event.pointerId) return;
    gesture.value = undefined;
    if (active.mode === "edge" && active.edge) {
        if (active.moved) emit("moveLink", active.edge, active.point);
        return;
    }
    if (active.mode === "move") {
        if (active.moved) emit("move", active.id, active.point);
        return;
    }
    if (active.mode === "reconnect" && !active.moved) return;
    if (!active.moved) {
        armed.value = { id: active.id, branch: active.branch };
        return;
    }
    const target = document
        .elementFromPoint(event.clientX, event.clientY)
        ?.closest<HTMLElement>("[data-workflow-node]");
    if (
        target &&
        surface.value?.contains(target) &&
        target.dataset.workflowNode
    ) {
        const id = target.dataset.workflowNode;
        if (active.mode === "reconnect" && active.edge) {
            if (id !== active.edge[active.endpoint!])
                emit(
                    "reconnect",
                    active.endpoint === "from" ? id : active.edge.from,
                    active.endpoint === "to" ? id : active.edge.to,
                );
        } else {
            emit("connect", active.id, id, active.branch);
        }
    }
}

function cancelGesture() {
    gesture.value = undefined;
    armed.value = undefined;
}

function armConnection(id: string, branch?: WorkflowBranch) {
    chooseNode(id);
    armed.value =
        armed.value?.id === id && armed.value.branch === branch
            ? undefined
            : { id, branch };
}

function closeConnection(id: string) {
    if (!armed.value) {
        chooseNode(id);
        return;
    }
    emit("connect", armed.value.id, id, armed.value.branch);
    armed.value = undefined;
}

function openContextMenu(event: MouseEvent) {
    if (!(event.target instanceof Element)) return;
    const element = event.target;
    const link = element.closest<SVGElement>("[data-edge-from]");
    const id = element.closest<HTMLElement>("[data-workflow-node]")?.dataset
        .workflowNode;
    const edge =
        link?.dataset.edgeFrom && link.dataset.edgeTo
            ? { from: link.dataset.edgeFrom, to: link.dataset.edgeTo }
            : undefined;
    const rect = element.getBoundingClientRect();
    const fromKeyboard = event.clientX === 0 && event.clientY === 0;
    context.value = {
        x: fromKeyboard ? rect.left + 8 : event.clientX,
        y: fromKeyboard ? rect.top + 8 : event.clientY,
        id,
        edge,
        trigger: element.closest<HTMLElement>(".trigger-node")?.dataset.entryId,
    };
    if (id) chooseNode(id);
}

function closeContextMenu(restore: boolean) {
    context.value = undefined;
    if (restore) viewport.value?.focus({ preventScroll: true });
}

function runContextAction(action: string) {
    const target = context.value;
    if (!target) return;
    closeContextMenu(true);
    if (target.edge) {
        if (action === "remove-edge")
            emit("disconnect", target.edge.from, target.edge.to);
        else selectEdge(target.edge);
    } else if (target.id) {
        if (action === "duplicate") emit("duplicate", target.id);
        else if (action === "remove") emit("remove", target.id);
        else if (action === "connect") armConnection(target.id);
        else chooseNode(target.id);
    } else if (action === "trigger") {
        emit("selectTrigger", target.trigger);
    } else if (action === "layout") {
        emit("layout");
    } else if (action === "origin") {
        viewport.value?.scrollTo({ top: 0, left: 0 });
    } else {
        emit("addAt", action, target.x, target.y);
    }
}

function selectEdge(edge: Edge) {
    activeEdge.value = edge;
    if (!props.nested) emit("selectLink", edge);
    armed.value = undefined;
}

function removeEdge() {
    if (
        !selectedEdge.value ||
        selectedEdge.value.from === selectedEdge.value.to
    )
        return;
    emit("disconnect", selectedEdge.value.from, selectedEdge.value.to);
    activeEdge.value = undefined;
}

function canvasKey(event: KeyboardEvent) {
    if (!props.editable) return;
    if (event.key === "Escape") {
        cancelGesture();
        activeEdge.value = undefined;
        if (!props.nested) emit("selectLink", null);
    }
    if (event.key !== "Delete" && event.key !== "Backspace") return;
    if (selectedEdge.value) {
        event.preventDefault();
        removeEdge();
    } else if (props.active) {
        event.preventDefault();
        emit("remove", props.active);
    }
}
</script>

<template>
    <div class="graph-shell" @keydown="canvasKey">
        <ContextActionMenu
            :position="context"
            :actions="contextActions"
            label="画布快捷菜单"
            @select="runContextAction"
            @dismiss="closeContextMenu"
        />
        <div v-if="armed && editable" class="edge-action">
            <span role="status">请选择目标节点，按 Esc 取消</span>
            <button type="button" class="secondary" @click="cancelGesture">
                取消连线
            </button>
        </div>
        <div v-else-if="nested && selectedEdge && editable" class="edge-action">
            <span role="status">{{ selectedEdge.label }}</span>
            <button
                v-if="editable"
                type="button"
                class="secondary"
                @click="removeEdge"
            >
                删除连线
            </button>
        </div>
        <div
            ref="viewport"
            class="diagram-scroll"
            :class="{
                accepting,
                panning: pan,
                wiring: armed || gesture?.mode === 'wire',
            }"
            tabindex="0"
            aria-label="流水线画布"
            @contextmenu.prevent="openContextMenu"
            @pointerdown="startPan"
            @pointermove="panCanvas"
            @lostpointercapture="stopPan"
        >
            <div
                class="diagram-spacer"
                :style="{
                    width: worldWidth + 'px',
                    height: worldHeight + 44 + 'px',
                }"
            >
                <div
                    class="diagram-world"
                    :style="{
                        left: worldLeft + 'px',
                        transform: 'scale(' + zoom + ')',
                    }"
                >
                    <div
                        v-if="triggers.length"
                        class="trigger-lane"
                        :style="{
                            width: diagram.width + 'px',
                            height: laneHeight + 'px',
                            gridTemplateColumns:
                                'repeat(' + triggers.length + ', 176px)',
                        }"
                    >
                        <button
                            v-for="item in triggers"
                            :key="item.id"
                            type="button"
                            class="secondary trigger-node"
                            :class="{
                                selected: item.selected,
                                inactive: !item.enabled,
                            }"
                            :data-entry-id="item.id"
                            :aria-pressed="item.selected"
                            @click="emit('selectTrigger', item.id)"
                        >
                            <span>{{ item.title }}</span>
                            <small :title="item.detail">{{
                                item.detail
                            }}</small>
                        </button>
                    </div>
                    <div
                        ref="surface"
                        class="diagram"
                        :style="{
                            width: diagram.width + 'px',
                            height: diagram.height + 'px',
                        }"
                    >
                        <p v-if="!steps.length" class="empty-canvas">
                            从节点库拖入第一个节点
                        </p>
                        <svg :width="diagram.width" :height="diagram.height">
                            <defs>
                                <marker
                                    :id="arrowId"
                                    viewBox="0 0 10 10"
                                    refX="8"
                                    refY="5"
                                    markerWidth="6"
                                    markerHeight="6"
                                    orient="auto"
                                >
                                    <path
                                        d="M 1 1 L 8 5 L 1 9"
                                        fill="none"
                                        stroke="context-stroke"
                                        stroke-width="1.5"
                                    />
                                </marker>
                            </defs>
                            <path
                                v-for="line in triggerPaths"
                                :key="'trigger-' + line.id"
                                :d="line.path"
                                class="trigger-edge"
                                :class="{
                                    selected: line.selected,
                                    inactive: !line.enabled,
                                }"
                            />
                            <path
                                v-for="line in diagram.paths"
                                :key="line.key"
                                :d="line.d"
                                :marker-end="`url(#${arrowId})`"
                                class="edge"
                                :class="{
                                    selected: line.key === selectedEdge?.key,
                                    flowing:
                                        runningNodes?.includes(line.to) &&
                                        traversedLinks?.includes(line.key),
                                    traversed: traversedLinks?.includes(
                                        line.key,
                                    ),
                                    bypassed:
                                        traversedLinks &&
                                        !traversedLinks.includes(line.key),
                                    failure:
                                        line.condition === 'FAILED' ||
                                        line.condition === 'FALSE',
                                    'has-data': line.inputNames.length > 0,
                                    predicate:
                                        line.predicate ||
                                        line.condition === 'TRUE' ||
                                        line.condition === 'FALSE',
                                    merge: line.join,
                                    loop: line.loop,
                                    finished: line.condition === 'FINISHED',
                                }"
                            >
                                <title>{{ line.label }}</title>
                            </path>
                            <g
                                v-for="line in diagram.paths.filter(
                                    (item) => item.conditionLabel,
                                )"
                                :key="'condition-' + line.key"
                            >
                                <rect
                                    :x="
                                        line.midpoint.x -
                                        (line.conditionLabel.length * 7 + 8) / 2
                                    "
                                    :y="line.midpoint.y - 8"
                                    :width="line.conditionLabel.length * 7 + 8"
                                    height="16"
                                    rx="4"
                                    class="edge-label-background"
                                />
                                <text
                                    :x="line.midpoint.x"
                                    :y="line.midpoint.y"
                                    class="edge-label"
                                >
                                    {{ line.conditionLabel }}
                                </text>
                            </g>
                            <path
                                v-for="line in diagram.paths"
                                :key="'hit-' + line.key"
                                :d="line.d"
                                class="edge-hit"
                                :data-edge-from="line.from"
                                :data-edge-to="line.to"
                                role="button"
                                tabindex="0"
                                :aria-label="line.label"
                                @pointerdown.stop="
                                    startEdgeGesture(
                                        $event,
                                        line,
                                        line.midpoint,
                                    )
                                "
                                @click.stop="selectEdge(line)"
                                @keydown.enter.prevent="selectEdge(line)"
                                @keydown.space.prevent="selectEdge(line)"
                            >
                                <title>{{ line.label }}</title>
                            </path>
                            <g
                                v-if="
                                    editable &&
                                    !nested &&
                                    selectedEdge &&
                                    selectedEdge.from !== selectedEdge.to
                                "
                            >
                                <path
                                    v-if="
                                        gesture?.mode === 'reconnect' &&
                                        gesture.moved
                                    "
                                    :d="
                                        gesture.endpoint === 'from'
                                            ? curve(
                                                  {
                                                      x: gesture.point.x,
                                                      y:
                                                          gesture.point.y -
                                                          laneHeight,
                                                  },
                                                  selectedEdge.end,
                                              )
                                            : curve(selectedEdge.start, {
                                                  x: gesture.point.x,
                                                  y:
                                                      gesture.point.y -
                                                      laneHeight,
                                              })
                                    "
                                    class="edge preview"
                                />
                                <circle
                                    v-for="endpoint in ['from', 'to'] as const"
                                    :key="endpoint"
                                    :cx="
                                        endpoint === 'from'
                                            ? selectedEdge.start.x + 14
                                            : selectedEdge.end.x - 14
                                    "
                                    :cy="
                                        endpoint === 'from'
                                            ? selectedEdge.start.y
                                            : selectedEdge.end.y
                                    "
                                    r="5"
                                    class="edge-handle"
                                    :data-edge-from="selectedEdge.from"
                                    @pointerdown.stop="
                                        startReconnect(
                                            $event,
                                            selectedEdge,
                                            endpoint,
                                        )
                                    "
                                >
                                    <title>
                                        {{
                                            endpoint === "from"
                                                ? "拖动改接起点"
                                                : "拖动改接终点"
                                        }}
                                    </title>
                                </circle>
                            </g>
                            <path
                                v-if="diagram.pendingWire"
                                :d="diagram.pendingWire"
                                class="edge preview"
                            />
                        </svg>
                        <div
                            v-for="node in diagram.nodes"
                            :key="node.step.id"
                            class="node-card"
                            :class="{
                                active: active === node.step.id,
                                movable: editable,
                                'stage-node': nested,
                                'loop-region':
                                    !node.step.call?.projectId &&
                                    node.step.call?.steps?.length,
                                moving:
                                    gesture?.id === node.step.id &&
                                    gesture?.moved,
                            }"
                            :data-workflow-node="node.step.id"
                            :style="{
                                left: node.x + 'px',
                                top: node.y + 'px',
                                width: node.width + 'px',
                                height: nodeHeight + 'px',
                            }"
                        >
                            <button
                                type="button"
                                class="secondary workflow-node"
                                :data-color="labels[node.step.kind]?.color"
                                :aria-pressed="active === node.step.id"
                                @click="closeConnection(node.step.id)"
                                @pointerdown="
                                    startGesture(
                                        $event,
                                        node.step.id,
                                        'move',
                                        node,
                                    )
                                "
                            >
                                <span v-if="nested" class="stage-order">{{
                                    steps.indexOf(node.step) + 1
                                }}</span>
                                <strong :title="nodeTitle(node.step)">{{
                                    nodeTitle(node.step)
                                }}</strong>
                                <small>{{
                                    status(steps.indexOf(node.step)) ||
                                    (node.step.kind === "RESOURCE"
                                        ? resourceModes.find(
                                              (item) =>
                                                  item.value ===
                                                  node.step.value,
                                          )?.label
                                        : null) ||
                                    (!node.step.call?.projectId &&
                                    node.step.call?.steps?.length
                                        ? node.step.call.steps.length +
                                          " 个步骤 · 点击配置循环"
                                        : labels[node.step.kind]?.output)
                                }}</small>
                            </button>
                            <button
                                v-if="
                                    editable &&
                                    ['BUILD_SPK', 'BUILD_APPLICATION'].includes(
                                        node.step.kind,
                                    )
                                "
                                type="button"
                                class="node-expand"
                                aria-label="展开构建与测试"
                                title="展开构建与测试"
                                @click.stop="emit('expandBuild', node.step.id)"
                            >
                                ↗
                            </button>
                            <template v-if="editable">
                                <button
                                    v-if="canRemove !== false"
                                    type="button"
                                    class="node-remove"
                                    :aria-label="
                                        '删除节点 ' +
                                        (node.step.name ||
                                            labels[node.step.kind]?.name)
                                    "
                                    title="删除节点"
                                    @click.stop="emit('remove', node.step.id)"
                                >
                                    ×
                                </button>
                                <button
                                    v-if="!detectsGit(node.step)"
                                    type="button"
                                    class="port input-port"
                                    :data-side="node.inputSide"
                                    :aria-label="
                                        '连接到 ' +
                                        (node.step.name ||
                                            labels[node.step.kind]?.name)
                                    "
                                    title="输入连接点"
                                    @click.stop="closeConnection(node.step.id)"
                                ></button>
                                <template
                                    v-if="
                                        node.step.kind === 'IF' ||
                                        ['GATE', 'APPROVAL'].includes(
                                            node.step.kind,
                                        )
                                    "
                                >
                                    <button
                                        v-for="branch in outputBranches"
                                        :key="branch.id"
                                        type="button"
                                        class="port output-port branch-port"
                                        :data-branch="branch.id"
                                        :aria-label="
                                            branchLabel(
                                                node.step,
                                                branch.id,
                                                branch.label,
                                            ) +
                                            '分支 · ' +
                                            nodeTitle(node.step)
                                        "
                                        :title="
                                            branchLabel(
                                                node.step,
                                                branch.id,
                                                branch.label,
                                            ) + '时运行'
                                        "
                                        @pointerdown.stop="
                                            startGesture(
                                                $event,
                                                node.step.id,
                                                'wire',
                                                node,
                                                branch.id,
                                            )
                                        "
                                        @click.stop="
                                            $event.detail === 0 &&
                                            armConnection(
                                                node.step.id,
                                                branch.id,
                                            )
                                        "
                                    >
                                        {{
                                            branchLabel(
                                                node.step,
                                                branch.id,
                                                branch.label,
                                            )
                                        }}
                                    </button>
                                </template>
                                <button
                                    v-else
                                    type="button"
                                    class="port output-port"
                                    :data-side="node.outputSide"
                                    :aria-label="
                                        '从 ' +
                                        (node.step.name ||
                                            labels[node.step.kind]?.name) +
                                        ' 拉线'
                                    "
                                    title="拖动到后续节点"
                                    @pointerdown.stop="
                                        startGesture(
                                            $event,
                                            node.step.id,
                                            'wire',
                                            node,
                                        )
                                    "
                                    @click.stop="
                                        $event.detail === 0 &&
                                        armConnection(node.step.id)
                                    "
                                ></button>
                            </template>
                        </div>
                    </div>
                </div>
            </div>
        </div>
        <div class="view-controls" role="group" aria-label="画布视图">
            <button
                type="button"
                class="secondary"
                aria-label="缩小画布"
                title="缩小画布"
                :disabled="zoom <= minZoom"
                @click="changeZoom(0.8)"
            >
                −
            </button>
            <label class="zoom-input" title="输入缩放比例">
                <input
                    :value="zoomDisplay"
                    type="number"
                    min="5"
                    max="175"
                    aria-label="画布缩放百分比"
                    @change="commitZoom"
                    @keydown.enter.prevent="
                        ($event.target as HTMLInputElement).blur()
                    "
                />
                <span aria-hidden="true">%</span>
            </label>
            <button
                type="button"
                class="secondary"
                aria-label="放大画布"
                title="放大画布"
                :disabled="zoom >= maxZoom"
                @click="changeZoom(1.25)"
            >
                ＋
            </button>
            <button type="button" class="secondary" @click="fitView">
                适合画布
            </button>
        </div>
    </div>
</template>

<style scoped>
.graph-shell {
    position: relative;
    min-width: 0;
    height: 100%;
}
.trigger-lane {
    box-sizing: border-box;
    display: grid;
    justify-items: center;
    align-items: end;
    padding: 12px 0 0;
}
.trigger-lane .trigger-node {
    display: grid;
    gap: 2px;
    width: calc(100% - 12px);
    max-width: 11rem;
    padding: 7px 10px;
    min-width: 0;
    overflow-wrap: anywhere;
    text-align: center;
    border-style: solid;
    border-color: transparent;
    border-radius: 6px;
    background: #e8eef5;
    color: #354f68;
    font-weight: 500;
}
.trigger-node :is(span, small) {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}
.trigger-lane .trigger-node.inactive,
.trigger-edge.inactive {
    opacity: 0.55;
}
.trigger-edge.selected {
    stroke: #168374;
}
.trigger-lane .trigger-node.selected {
    border-style: solid;
    border-color: #237e72;
    outline: 2px solid #6bb1a365;
}
.trigger-node small {
    color: #506969;
    font-size: 0.76rem;
}
.trigger-edge {
    fill: none;
    stroke: #7ca69d;
    stroke-width: 1.5px;
    stroke-dasharray: 4 3;
}
.diagram-scroll {
    height: 100%;
    max-width: 100%;
    overflow: auto;
    background-color: #f5f7fa;
    background-image: radial-gradient(#bfcde0 0.75px, transparent 0.86px);
    background-size: 20px 20px;
    overscroll-behavior: contain;
    cursor: grab;
}
.diagram-scroll.panning {
    cursor: grabbing;
    user-select: none;
}
.diagram-scroll.accepting {
    box-shadow: inset 0 0 0 2px #258477;
}
.diagram-spacer {
    position: relative;
    min-width: 100%;
    overflow: clip;
}
.diagram-world {
    position: absolute;
    top: 0;
    transform-origin: top left;
}
.diagram {
    position: relative;
}
.diagram svg {
    position: absolute;
    pointer-events: none;
    color: #709391;
}
.edge {
    fill: none;
    stroke: currentColor;
    stroke-width: 1.6px;
}
.edge.has-data {
    stroke-width: 2.1px;
}
.edge.has-data:not(.failure):not(.predicate):not(.merge):not(.loop):not(
        .finished
    ) {
    stroke: #4070a0;
}
.edge.predicate {
    stroke: #8958ae;
    stroke-dasharray: 6 4;
}
.edge.failure {
    stroke: #b34440;
    stroke-dasharray: 6 4;
}
.edge.finished {
    stroke: #677786;
    stroke-dasharray: 2 4;
}
.edge.merge {
    stroke: #315d9e;
    stroke-width: 2.7;
    stroke-dasharray: 8 3 2 3;
}
.node-card.loop-region .workflow-node {
    border: 2px dashed #a36c1a;
    background-color: #fffaf1;
}
.edge.loop {
    stroke: #a36c1a;
    stroke-width: 2.5;
    stroke-dasharray: 9 4;
}
.edge-label-background {
    fill: #fff;
    stroke: #c1d5d2;
}
.edge-label {
    fill: #40595d;
    dominant-baseline: central;
    text-anchor: middle;
    font-size: 10px;
}
.edge.traversed {
    stroke-width: 3.5px;
}
.diagram .edge.traversed.flowing {
    stroke: #176ed0;
    stroke-dasharray: 9 5;
}
@media (prefers-reduced-motion: no-preference) {
    .edge.flowing {
        animation: flow-line 0.85s linear infinite;
    }
    @keyframes flow-line {
        to {
            stroke-dashoffset: -14;
        }
    }
}
.edge.bypassed:not(.selected) {
    opacity: 0.38;
}
.edge.selected {
    stroke-width: 3px;
    filter: drop-shadow(0 0 2px #087f7077);
}
.edge.preview {
    stroke: #087f70;
    stroke-width: 3px;
    stroke-dasharray: 5 4;
}
.edge-hit {
    fill: none;
    stroke: transparent;
    stroke-width: 14px;
    pointer-events: stroke;
    cursor: pointer;
}
.edge-handle {
    pointer-events: all;
    fill: #fff;
    stroke: #087e77;
    stroke-width: 2;
    cursor: grab;
    touch-action: none;
}
.edge-handle:active {
    cursor: grabbing;
}
.edge-hit {
    touch-action: none;
}
.edge-hit:focus-visible {
    outline: none;
    stroke: #087f7038;
}
.edge-action {
    position: absolute;
    top: 10px;
    right: 12px;
    z-index: 5;
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 8px;
    max-width: calc(100% - 24px);
    padding: 5px 8px;
    border: 1px solid #c4d9d9;
    border-radius: 8px;
    background: #fff;
    color: #36595e;
    font-size: 0.75rem;
    overflow-wrap: anywhere;
    box-shadow: 0 3px 12px #2447491a;
}
.edge-action button {
    padding: 6px 8px;
}
.view-controls {
    position: absolute;
    z-index: 5;
    bottom: 14px;
    left: 12px;
    display: flex;
    align-items: center;
    gap: 4px;
    border: 1px solid #c4d9d9;
    border-radius: 8px;
    padding: 4px;
    background: #fff;
    box-shadow: 0 3px 12px #2447491a;
}
.view-controls button {
    min-height: 28px;
    padding: 2px 7px;
    font-size: 0.75rem;
    border-color: transparent;
}
.zoom-input {
    display: flex;
    align-items: center;
    gap: 2px;
}
.zoom-input input {
    width: 44px;
    padding: 4px 2px;
    text-align: right;
    appearance: textfield;
}
.zoom-input input::-webkit-inner-spin-button {
    appearance: none;
}
.view-controls span {
    min-width: 3em;
    text-align: center;
    color: #506970;
    font-size: 0.75rem;
    font-variant-numeric: tabular-nums;
}
.node-card {
    position: absolute;
}
.node-card.active {
    z-index: 3;
}
.node-card.moving {
    z-index: 4;
}
.node-card .workflow-node {
    position: absolute;
    inset: 0;
    box-sizing: border-box;
    width: 100%;
    height: 100%;
    display: grid;
    align-content: center;
    justify-items: start;
    gap: 8px;
    padding: 11px 23px 10px 13px;
    text-align: left;
    border: 1px solid #cbd8e7;
    border-radius: 11px;
    background: #fff;
    box-shadow: 0 3px 0 #e7edf3;
}
.movable .workflow-node {
    cursor: grab;
    touch-action: none;
    user-select: none;
}
.moving .workflow-node {
    cursor: grabbing;
}
.workflow-node[data-color="teal"] {
    --node-dot: #087e73;
}
.workflow-node[data-color="amber"] {
    --node-dot: #a5681c;
}
.workflow-node[data-color="purple"] {
    --node-dot: #775caf;
}
.workflow-node strong {
    display: block;
    font-weight: 530;
    font-size: 0.93rem;
    color: #1d3044;
}
.workflow-node strong::before {
    content: "";
    display: inline-block;
    width: 8px;
    margin-inline-end: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--node-dot, #356bb6);
}
.workflow-node[aria-pressed="true"] {
    outline: 2px solid #087e73;
    background: #fff;
}
.workflow-node strong,
.workflow-node small {
    max-width: 100%;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
}
.workflow-node small {
    font-size: 0.77rem;
    font-weight: 450;
    color: #50677e;
}
.stage-node .workflow-node {
    grid-template-columns: 25px minmax(0, 1fr);
    align-items: center;
    column-gap: 7px;
    row-gap: 8px;
}
.stage-node .workflow-node strong::before {
    display: none;
}
.stage-node .workflow-node small {
    grid-column: 1 / -1;
}
.stage-order {
    display: grid;
    place-items: center;
    width: 25px;
    height: 25px;
    border-radius: 6px;
    background: #e6f3f0;
    color: #087e73;
    font-variant-numeric: tabular-nums;
    font-weight: 550;
}
.stage-node .workflow-node[aria-pressed="true"] {
    outline-color: #3469a6;
    background: #fff;
}
.stage-node .workflow-node[aria-pressed="true"] .stage-order {
    background: #e9f0fb;
    color: #3469a6;
}
.node-card .node-expand,
.node-card .node-remove,
.node-card .port {
    position: absolute;
    display: grid;
    place-items: center;
    padding: 0;
    min-width: 0;
    min-height: 0;
    background: #fff;
    border: 1px solid #b8cecd;
    color: #49676c;
}
.node-card .node-expand {
    right: 5px;
    bottom: 5px;
    width: 23px;
    height: 23px;
    border-radius: 6px;
    color: #087e73;
}
.node-card .node-remove {
    top: 5px;
    right: 5px;
    width: 22px;
    height: 22px;
    font-size: 1.12rem;
    line-height: 1;
    border-radius: 6px;
    opacity: 0;
}
.node-card:is(:hover, :focus-within, .active) .node-remove {
    opacity: 1;
}
@media (hover: none) {
    .node-card .node-remove {
        opacity: 1;
    }
}
.node-card .node-remove:hover {
    background: #fff2ef;
    border-color: #dba8a2;
    color: #8a3930;
}
.node-card .port {
    top: calc(50% - 5px);
    z-index: 1;
    width: 10px;
    height: 10px;
    border: 1.5px solid #659392;
    border-radius: 50%;
    cursor: crosshair;
    touch-action: none;
}
.node-card .port:hover,
.wiring .input-port {
    background: #d0f2e7;
    border-color: #087f70;
}
.input-port {
    left: -5px;
}
.output-port {
    right: -5px;
}
.node-card .port[data-side="right"] {
    right: -5px;
    left: auto;
}
.node-card .port[data-side="left"] {
    left: -5px;
    right: auto;
}
.node-card .port[data-side="top"] {
    left: calc(50% - 5px);
    top: -5px;
    right: auto;
}
.node-card .port[data-side="bottom"] {
    left: calc(50% - 5px);
    top: auto;
    bottom: -5px;
    right: auto;
}
.node-card .branch-port {
    top: 25%;
    right: -8px;
    width: auto;
    height: 20px;
    padding-inline: 5px;
    transform: translateY(-50%);
    border-width: 1px;
    border-radius: 5px;
    font-size: 0.7rem;
    white-space: nowrap;
    color: #16655a;
}
.node-card .branch-port[data-branch="FALSE"] {
    top: 75%;
    border-color: #c79b79;
    color: #85513b;
}
.empty-canvas {
    margin: 0;
    padding-top: 70px;
    text-align: center;
    color: #47666a;
}
</style>
