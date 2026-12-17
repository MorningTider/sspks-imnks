// Worker 会打印 timeout 600s 等参数，只有实际异常才应引导定位。
export const failurePattern =
    /\b(?:fatal|error|failed|failure|exception|traceback|timed out|[a-z_]+(?:error|exception))\b(?!\.[a-z0-9_])|(?:\btimeout\b|超时)(?![ \t:=]*\d)|\bexit(?: code| status)?[ :=]+[1-9]\d*\b|失败|异常|错误/i;

export function isBuildInstruction(line: string) {
    // BuildKit 回显的 Dockerfile 可能含有错误处理脚本，实际输出另起一行。
    return /^\s*#\d+\s+\[[^\]]+\]\s+(?:RUN|COPY|ADD|ENV|CMD|ENTRYPOINT|ARG)\b/i.test(
        line,
    );
}

// 仅索引匹配行，保留上下文和原始行号。归档可能达到 8 MiB。
export function indexBuildLog(text: string, query: string, context = false) {
    const lines = text ? text.replace(/\r?\n$/, "").split(/\r?\n/) : [];
    const needle = query.trim().toLowerCase();
    const matches: number[] = [];
    const errors: number[] = [];
    const radius = needle && context ? 3 : 0;
    let count = 0;
    let next = 0;
    for (let i = 0; i < lines.length; i++) {
        if (needle && !lines[i].toLowerCase().includes(needle)) continue;
        count++;
        // 相邻的命中行共享上下文，每行只进入结果一次。
        next = Math.max(next, i - radius);
        while (next <= i + radius && next < lines.length) {
            const line = lines[next];
            if (!isBuildInstruction(line) && failurePattern.test(line))
                errors.push(matches.length);
            matches.push(next++);
        }
    }
    return { lines, matches, errors, count };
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
