import type {
    MonitorGroup,
    WorkflowRun,
    WorkflowRunSummary,
} from "../api/upstreamWorkflow";

export function nodeDurations(run: WorkflowRun, now: number) {
    const rows = run.nodes.map((node) => {
        const startLine = node.log.find((line) =>
            /^\S+\s+节点开始执行 · 第 \d+ 次$/.test(line),
        );
        const first = startLine ?? node.log[0];
        const stamp =
            first && /^\d{4}-\d\d-\d\dT/.test(first)
                ? Date.parse(first.split(/\s/)[0])
                : NaN;
        const start = Number.isFinite(stamp) ? stamp : undefined;
        const end =
            node.completedAt ??
            (["WAITING", "RUNNING"].includes(node.state) ? now : undefined);
        const span =
            start != null &&
            end != null &&
            end >= start &&
            node.state !== "SKIPPED" &&
            (startLine || start !== end)
                ? end - start
                : undefined;
        return {
            id: node.id,
            state: node.state,
            start,
            end,
            span,
            estimate: !startLine,
        };
    });
    const start = Math.min(
        run.timing?.startedAt ?? run.createdAt,
        ...rows.map((i) => i.start ?? Infinity),
    );
    const end = Math.max(
        start + 1,
        run.timing?.completedAt ?? 0,
        ...rows.map((i) => i.end ?? 0),
    );
    return rows.map((row) => ({
        ...row,
        left: (100 * ((row.start ?? start) - start)) / (end - start),
        width: (100 * (row.span ?? 0)) / (end - start),
    }));
}

export function runSummary(runs: WorkflowRunSummary[]) {
    const finished = runs.filter((run) =>
        ["SUCCEEDED", "FAILED"].includes(run.state),
    );
    const rejected = finished.filter(
        (r) => r.outcome?.label === "审批拒绝",
    ).length;
    const failures = finished.filter((r) => r.state === "FAILED");
    const times = finished.flatMap((run) =>
        run.timing?.executionMs == null ? [] : [run.timing.executionMs],
    );
    const reasons = new Map<string, number>();
    for (const run of failures) {
        const key = run.outcome?.label || "未分类失败";
        reasons.set(key, (reasons.get(key) ?? 0) + 1);
    }
    return {
        count: finished.length,
        failed: failures.length,
        rejected,
        success: finished.filter(
            (r) => r.state === "SUCCEEDED" && r.outcome?.label !== "审批拒绝",
        ).length,
        average: times.length
            ? Math.round(times.reduce((a, b) => a + b, 0) / times.length)
            : undefined,
        reasons: [...reasons].sort((a, b) => b[1] - a[1]),
    };
}

const stepFailures: Record<string, string> = {
    BUILD_APPLICATION: "构建失败",
    BUILD_SPK: "构建失败",
    PACKAGE_SPK: "组包失败",
    VERIFY_SPK: "校验失败",
    DEVICE_ACCEPTANCE: "实机验收失败",
    CHECK_PACKAGE: "校验失败",
    PUBLISH: "发布失败",
    SCRIPT: "脚本失败",
    NOTIFY: "通知失败",
    DETECT: "版本检查失败",
    RESOLVE_RELEASE: "版本检查失败",
    PREPARE_NPM: "依赖准备失败",
    PREPARE_UV: "依赖准备失败",
    ENVIRONMENT: "环境准备失败",
    APPROVAL: "审批失败",
    FETCH_ARCHIVE: "获取资源失败",
    RELEASE_ARCHIVE: "获取资源失败",
};

/** 以完整筛选结果为准。按运行次数加权，单独计算有计时记录的样本。 */
export function summarizeGroups(groups: MonitorGroup[]) {
    const reasons = new Map<string, number>();
    const daily = new Map<
        string,
        {
            day: string;
            success: number;
            failed: number;
            rejected: number;
            count: number;
            timed: number;
            ms: number;
        }
    >();
    let success = 0,
        failed = 0,
        rejected = 0,
        timed = 0,
        ms = 0;
    for (const group of groups) {
        const { day, result, amount, reason } = group;
        if (!["FAILED", "SUCCEEDED", "REJECTED"].includes(result)) continue;
        const row = daily.get(day) ?? {
            day,
            success: 0,
            failed: 0,
            rejected: 0,
            count: 0,
            timed: 0,
            ms: 0,
        };
        row.count += amount;
        row.timed += group.timed;
        row.ms += group.executionMs;
        timed += group.timed;
        ms += group.executionMs;
        if (result === "FAILED") {
            failed += amount;
            row.failed += amount;
            const label = reason
                ? (stepFailures[reason] ??
                  (/^[A-Z_]+$/.test(reason) ? "节点失败" : reason))
                : "未分类失败";
            reasons.set(label, (reasons.get(label) ?? 0) + amount);
        } else if (result === "REJECTED") {
            rejected += amount;
            row.rejected += amount;
        } else {
            success += amount;
            row.success += amount;
        }
        daily.set(day, row);
    }
    return {
        success,
        failed,
        rejected,
        count: success + failed + rejected,
        timed,
        average: timed ? Math.round(ms / timed) : undefined,
        reasons: [...reasons].sort((a, b) => b[1] - a[1]),
        days: [...daily.values()]
            .sort((a, b) => a.day.localeCompare(b.day))
            .slice(-14),
    };
}

export function compareSteps(a: WorkflowRun, b: WorkflowRun) {
    const ids = new Set([...a.steps, ...b.steps].map((s) => s.id));
    return Array.from(ids, (id) => {
        const left = a.steps.find((s) => s.id === id),
            right = b.steps.find((s) => s.id === id);
        const before = a.nodes.find((n) => n.id === id),
            after = b.nodes.find((n) => n.id === id);
        const fields = !left
            ? ["新增"]
            : !right
              ? ["移除"]
              : (
                    [
                        "kind",
                        "name",
                        "after",
                        "conditions",
                        "value",
                        "input",
                        "settings",
                        "files",
                        "values",
                        "script",
                        "action",
                        "decision",
                        "call",
                        "routing",
                        "targetArchitecture",
                        "versionFromTag",
                    ] as const
                )
                    .filter(
                        (key) =>
                            JSON.stringify(left[key]) !==
                            JSON.stringify(right[key]),
                    )
                    .map(
                        (key) =>
                            ({
                                kind: "类型",
                                name: "名称",
                                after: "前序依赖",
                                conditions: "分支条件",
                                value: "配方或参数",
                                settings: "节点设置",
                                input: "输入",
                                files: "文件",
                                values: "变量",
                                script: "脚本",
                                action: "操作",
                                decision: "判断",
                                call: "子流程",
                                routing: "路由",
                                targetArchitecture: "架构",
                                versionFromTag: "版本规则",
                            })[key],
                    );
        return {
            id,
            name: right?.name || left?.name || id,
            fields,
            before,
            after,
        };
    });
}

// 保留顺序，跳过两端相同行，只展示首个变化区间的有限上下文。
export function changedLog(a: string, b: string) {
    const left = a.split(/\r?\n/),
        right = b.split(/\r?\n/);
    let offset = 0,
        common = 0;
    while (offset < left.length && left[offset] === right[offset]) offset++;
    while (
        common < Math.min(left.length, right.length) - offset &&
        left[left.length - 1 - common] === right[right.length - 1 - common]
    )
        common++;
    return {
        line: offset + 1,
        left: left.slice(offset, Math.min(offset + 12, left.length - common)),
        right: right.slice(
            offset,
            Math.min(offset + 12, right.length - common),
        ),
    };
}
