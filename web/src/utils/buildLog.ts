// Worker 会打印 timeout 600s 等参数，只有实际异常才应引导定位。
export const failurePattern =
    /\b(?:fatal|err|errors?|failed|failures?|exception|traceback|timed out|[a-z_]+(?:error|exception))\b(?!\.[a-z0-9_])|(?:\btimeout\b|超时)(?![ \t:=]*\d)|\bexit(?: code| status)?[ :=]+[1-9]\d*\b|\b(?:enoent|eacces|econnrefused|etimedout|command not found|permission denied|no such file or directory)\b|失败|异常|错误/i;

export function isBuildInstruction(line: string) {
    // BuildKit 回显的 Dockerfile 可能含有错误处理脚本，实际输出另起一行。
    return /^\s*#\d+\s+\[[^\]]+\]\s+(?:RUN|COPY|ADD|ENV|CMD|ENTRYPOINT|ARG)\b/i.test(
        line,
    );
}

const zeroResult =
    /\b(?:0|no)\s+(?:errors?|fail(?:ed|ures?)?|warnings?)\b|\b(?:errors?|failures?|warnings?)\s*[:=]\s*0\b|(?:(?<!\d)0\s*(?:个|项)?|没有|无)(?:错误|异常|失败|警告)|(?:失败|错误|异常|警告)\s*[:：=]?\s*0(?!\d)/gi;
export const warningPattern =
    /\b(?:warn(?:ings?)?|omitted|deprecated|retry(?:ing)?)\b|警告|告警|重试|已跳过|审批拒绝|已拒绝/i;
export const successPattern =
    /\b(?:done|succeeded|success(?:ful(?:ly)?)?|passed|cached)\b|成功|已发布|完成|通过/i;
export const levelNames = {
    error: "报错",
    warning: "警告",
    success: "成功",
    info: "信息",
    phase: "阶段",
};

export function logLevel(line: string): keyof typeof levelNames {
    if (/^--- .+ ---\s*$/.test(line) || isBuildInstruction(line))
        return "phase";
    const message = line.replace(zeroResult, "");
    if (failurePattern.test(message)) return "error";
    if (warningPattern.test(message)) return "warning";
    if (successPattern.test(message)) return "success";
    return "info";
}
export function literalSearch(query: string) {
    const term = query.trim();
    return term
        ? new RegExp(term.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"), "gi")
        : undefined;
}

export function markMatches(line: string, query: string) {
    const pattern = literalSearch(query);
    if (!pattern) return [line];
    return line.split(new RegExp("(" + pattern.source + ")", "gi"));
}

export function stageRange(lines: string[], phase: string) {
    let start = -1;
    for (let i = 0; i < lines.length; i++) {
        const match = /^--- ([a-z0-9-]+)(?: \(\d+ ms\))? ---\s*$/.exec(
            lines[i],
        );
        if (!match) continue;
        if (start >= 0) return [start, i];
        if (match[1] === phase) start = i;
    }
    return [start >= 0 ? start : lines.length, lines.length];
}

// 仅索引匹配行，保留上下文和原始行号。归档可能达到 8 MiB。
export function indexBuildLog(
    text: string,
    query: string,
    context = false,
    phase = "",
) {
    const lines = text ? text.replace(/\r?\n$/, "").split(/\r?\n/) : [];
    const needle = query.trim().toLowerCase();
    const matches: number[] = [];
    const errors: number[] = [];
    const warnings: number[] = [];
    const hits: number[] = [];
    const radius = needle && context ? 3 : 0;
    let count = 0;
    const [start, end] = phase ? stageRange(lines, phase) : [0, lines.length];
    let next = start;
    for (let i = start; i < end; i++) {
        if (needle && !lines[i].toLowerCase().includes(needle)) continue;
        count++;
        // 相邻的命中行共享上下文，每行只进入结果一次。
        next = Math.max(next, i - radius);
        while (next <= i + radius && next < end) {
            const line = lines[next];
            if (needle && (next === i || line.toLowerCase().includes(needle)))
                hits.push(matches.length);
            const level = logLevel(line);
            if (level === "warning") warnings.push(matches.length);
            if (level === "error") errors.push(matches.length);
            matches.push(next++);
        }
    }
    return { lines, matches, errors, warnings, hits, count };
}

export function nextLogError(
    errors: number[],
    current: number | undefined,
    direction: -1 | 1,
) {
    if (!errors.length) return;
    if (current === undefined)
        return direction === 1 ? errors[0] : errors.at(-1);
    const index = errors.indexOf(current);
    return errors[(index + direction + errors.length) % errors.length];
}
