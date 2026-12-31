import type { BuildAttemptPhase } from "../api/buildTasks";

function sourceFailure(stage: string) {
    return ["source-transient", "source-auth", "source-integrity"].includes(
        stage,
    );
}

// Older workers appended an error category as a separate stage after the failed transfer.
export function combineSourceFailures(phases: BuildAttemptPhase[]) {
    const result: BuildAttemptPhase[] = [];
    for (const phase of phases) {
        const previous = result.at(-1);
        if (
            phase.state === "FAILED" &&
            sourceFailure(phase.stage) &&
            previous?.stage === "fetch-source" &&
            previous.attemptId === phase.attemptId
        ) {
            result[result.length - 1] = {
                ...phase,
                position: previous.position,
                durationMillis:
                    previous.durationMillis == null
                        ? phase.durationMillis
                        : previous.durationMillis + (phase.durationMillis ?? 0),
            };
        } else result.push(phase);
    }
    return result;
}

export function phaseOutput(
    outputs: Record<string, string> | undefined,
    stage: string,
) {
    if (sourceFailure(stage) && outputs?.["fetch-source"])
        return [outputs["fetch-source"], outputs[stage]]
            .filter(Boolean)
            .join("\n");
    return outputs?.[stage] ?? "";
}

// Worker 会打印 timeout 600s 等参数，只有实际异常才应引导定位。
export const failurePattern =
    /\b(?:fatal|err|errors?|failed|failures?|exception|traceback|timed out|[a-z_]+(?:error|exception))\b(?!\.[a-z0-9_])|(?:\btimeout\b|超时)(?![ \t:=]*\d)|\bexit(?: code| status)?[ :=]+[1-9]\d*\b|\b(?:enoent|eacces|econnrefused|etimedout|command not found|permission denied|no such file or directory)\b|失败|异常|错误/i;

export function isBuildInstruction(line: string) {
    // BuildKit 回显的 Dockerfile 可能含有错误处理脚本，实际输出另起一行。
    return /^\s*(?:#\d+|>)\s+\[[^\]]+\]\s+(?:RUN|COPY|ADD|ENV|CMD|ENTRYPOINT|ARG)\b/i.test(
        line,
    );
}

// BuildKit 在普通输出前加步骤编号和用时，在末尾重放时只保留用时。
function stepMessage(line: string) {
    return line.trim().replace(/^(?:#\d+\s+)?(?:\d+(?:\.\d+)?s?\s+)?/, "");
}

// CMake 以失败的探测选择兼容实现。仅匹配完整探测结果，保留 CMake Error 等实际构建错误。
function isBuildReport(line: string) {
    return (
        (line.includes("--") &&
            /^--\s+(?:Performing Test \S+|Check size of .+|Looking for .+) - (?:Failed|not found)$/i.test(
                stepMessage(line),
            )) ||
        // 静态资源大小清单中的文件名可能含有 errors、timeout 等单词。
        (line.includes("B") &&
            /^\S+\.[\w.-]+\s+[\d,.]+ [kMGT]?i?B(?:\s+[│|]\s+gzip:\s+[\d,.]+ [kMGT]?i?B)?$/.test(
                stepMessage(line),
            ))
    );
}

function isExitSummary(message: string) {
    return (
        /^Build \S+ stage=[\w.-]+ failed \(\w+\)$/.test(message) ||
        /^Build container failed: (?:true|false) \d+ \(docker start: \d+\)\.$/.test(
            message,
        ) ||
        /^(?:ERROR:\s*)?(?:failed to build:\s*)?(?:failed to solve:\s*)?process\b.*did not complete successfully:\s*exit code:?\s*\d+$/i.test(
            message,
        )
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
    if (isBuildReport(line)) return "info";
    // APT 的 W: 可能包含 Permission denied 等警告详情。
    if (line.includes("W:") && stepMessage(line).startsWith("W: "))
        return "warning";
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
    let transferStart = -1;
    // 归档流在执行时已写入原始阶段名。仅用本次失败的宿主摘要向前定位。
    let lastHeader = -1;
    const preparation =
        /^(?:source-archive|docker-(?:mount|transient)|dependency-(?:transient|auth|missing|integrity)|resource-exhausted)$/.test(
            phase,
        );
    for (let i = 0; i < lines.length; i++) {
        const match = /^--- ([a-z0-9-]+)(?: \(\d+ ms\))? ---\s*$/.exec(
            lines[i],
        );
        if (!match) {
            if (
                preparation &&
                lastHeader >= 0 &&
                lines[i].startsWith("Build ") &&
                lines[i].includes(" stage=" + phase + " failed (")
            )
                start = lastHeader;
            continue;
        }
        lastHeader = i;
        if (start >= 0) return [start, i];
        if (match[1] === phase) start = transferStart >= 0 ? transferStart : i;
        transferStart =
            sourceFailure(phase) && match[1] === "fetch-source" ? i : -1;
    }
    if (start < 0 && transferStart >= 0) start = transferStart;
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

export function preferredLogError(
    index: ReturnType<typeof indexBuildLog>,
    range?: { start: number; end: number },
) {
    let fallback: number | undefined;
    let stack = false;
    for (const position of index.errors) {
        const line = index.matches[position];
        if (range && line < range.start) continue;
        if (range && line >= range.end) break;
        const message = stepMessage(index.lines[line]);
        // 汇总和回溯仍可通过“下一处报错”查看。回溯中的源码也可能含有 timeout 等参数名。
        if (message === "Traceback (most recent call last):") stack = true;
        else if (
            !isExitSummary(message) &&
            (!stack || /^[\w.]*(?:Error|Exception):/.test(message))
        )
            return position;
        fallback ??= position;
    }
    return fallback;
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

const diagnostics: [RegExp, string, string][] = [
    [
        /\[worker-cause\] network-policy|无法核验本次任务的网络配置/i,
        "网络配置校验失败",
        "在「服务连接与代理」核对已登记出口和平台与 Worker 的共享目录。",
    ],
    [
        /\[worker-cause\] dependency-policy|无法核验依赖源，请检查 Worker 授权清单/i,
        "依赖源配置校验失败",
        "在「依赖源」核对目录修订、仓库授权和代理。",
    ],
    [
        /\[worker-cause\] acceptance-policy|无法核验平台验收参数/i,
        "验收配置校验失败",
        "核对 Worker 验收基线和已审批的规则修订。",
    ],
    [
        /\[worker-cause\] dependency-after-command/i,
        "后续步骤依赖传输中断",
        "已有命令执行，请确认已完成步骤的影响后再手动重试。",
    ],
    [
        /\[worker-cause\] process-timeout/i,
        "执行超时",
        "检查失败步骤的耗时和超时设置。",
    ],
    [
        /environment download: no_match|requires a compatible approved image/i,
        "没有匹配的可信工具版本",
        "同步可信目录，核对目标架构、版本范围和镜像变体。",
    ],
    [
        /environment download: timeout/i,
        "可信工具镜像下载超时",
        "核对镜像仓库的连接和下载时限，使用已授权来源再次预热。",
    ],
    [
        /environment download: rejected/i,
        "候选镜像下载或验证失败",
        "检查候选镜像的授权、摘要和架构，不放宽校验。",
    ],
    [
        /environment mismatch:|no compatible approved environment|incompatible tools:|requires-python|unsupported engine|requires a different python|invalid target release:|is not supported by the currently active rustc/i,
        "构建工具版本不兼容",
        "核对当前提交的工具声明、已锁版本和项目允许升级的范围。",
    ],
    [
        /command not found|no c compiler found|no make program found|cannot find compiler|executable file not found in \$path/i,
        "构建工具缺失",
        "检查执行镜像中的命令和 PATH，添加含所需编译器或解释器的候选。",
    ],
    [
        /cannot find -l|error while loading shared libraries|was not found in the pkg-config search path|fatal error:.*[.]h: no such file/i,
        "系统库或头文件缺失",
        "在候选环境中提供开发库，检查 pkg-config、头文件及链接路径。",
    ],
    [
        /ModuleNotFoundError:|cannot find module|no module named /i,
        "项目依赖缺失",
        "核对项目锁文件、依赖归档和当前解释器的依赖目录。",
    ],
    [
        /(?:unknown (?:option|switch)|未知选项).{0,20}mtime=/i,
        "Git 归档参数不兼容",
        "检查 Worker 宿主机的 Git 版本和固定时间戳导出能力，容器内的 Git 版本不影响此步骤。",
    ],
    [
        /bind source path does not exist|Docker cannot see the bind source|mounts denied|invalid mount config for type "bind"/i,
        "Docker 挂载失败",
        "检查 Docker 文件共享范围是否包含 Worker 的实际临时目录，确认目录对 Docker 服务可见。",
    ],
    [
        /ERROR: (?:Could not find a version that satisfies the requirement|No matching distribution found for) /i,
        "Python 依赖无匹配版本",
        "核对锁定版本、Python 版本、目标架构和索引可达性。索引没有返回候选时，请检查之前的下载日志。",
    ],
    [
        /Tool version mismatch|Missing or unusable locked tool|Could not verify version of|conflicts with the pinned source manifest/i,
        "工具版本不符",
        "在「构建资源 → 项目构建环境」核对该提交的版本要求、步骤锁和日志核验记录，修正预设或重新匹配工具后保存新修订。",
    ],
    [
        /Public toolchain discovery is disabled on this Worker|Unable to prepare the locked build image/i,
        "构建镜像不可用",
        "在「项目构建环境」核对锁定镜像和目标平台，检查 Worker 拉取权限、网络出口和镜像缓存。",
    ],
    [
        /\[worker-cause\] disk-full|ENOSPC|no space left|disk quota exceeded|磁盘空间不足/i,
        "磁盘不足",
        "检查 Worker 临时目录和 BuildKit 缓存可用空间。",
    ],
    [
        /\[worker-cause\] memory-full|out of memory|cannot allocate memory|内存不足/i,
        "内存不足",
        "核对宿主机和进程可用内存。",
    ],
    [
        /\b(?:EACCES|EPERM)\b|permission denied|read-only file system|权限不足/i,
        "文件权限",
        "检查工作目录的属主、挂载读写权限和执行权限。",
    ],
    [
        /unauthorized|authentication failed|invalid credentials|HTTP(?:\/[\d.]+)? (?:401|403)|认证失败/i,
        "身份验证",
        "核对仓库或镜像凭证的有效期、主机和访问范围。",
    ],
    [
        /rate limit exceeded|too many requests|HTTP(?:\/[\d.]+)? 429|触发限流/i,
        "上游限流",
        "查看上游配额和下次自动补查时间。",
    ],
    [
        /npm lock omits (?:resolved|integrity)|missing a supported integrity digest|Every pnpm package needs a public integrity digest|Automatic \S+ requires .* in the step directory|Provide a composer\.lock|Pin or constrain Python runtime dependency/i,
        "依赖锁不完整",
        "核对步骤工作目录，补交锁文件。npm 需记录下载地址和强摘要，Python 和 Composer 需提供有约束的版本。也可选用已核验的离线归档。",
    ],
    [
        /Only HTTPS tarballs from the public npm registry|Only standard pnpm tarballs|Unsupported pnpm package key/i,
        "依赖来源不支持",
        "检查锁文件中的 Git、自定义下载地址和摘要。特殊来源请准备经过核验的离线归档。",
    ],
    [
        /Cannot reach public registry/i,
        "依赖源连接失败",
        "检查 Worker 到该依赖站点的网络、代理和授权，恢复后重试依赖准备。也可使用已核验的离线归档。",
    ],
    [
        /ENOTCACHED|module lookup disabled by GOPROXY=off|Cannot access .+ in offline mode|ERR_PNPM_NO_OFFLINE_(?:META|TARBALL)/i,
        "离线依赖不完整",
        "核对依赖准备日志和当前提交的锁文件，补齐本次构建所需的模块、父工程和插件后再重试。",
    ],
    [
        /could not resolve host|ENOTFOUND|ECONN(?:RESET|REFUSED)|ETIMEDOUT|EAI_AGAIN|timed out|network is unreachable|TLS handshake|UNEXPECTED_EOF_WHILE_READING|EOF occurred in violation of protocol|连接超时/i,
        "网络连接",
        "检查 Worker 的域名解析、代理、出口规则和上游可用性。",
    ],
    [
        /EINTEGRITY|checksum mismatch|hash mismatch|integrity check failed|校验和不匹配/i,
        "依赖校验失败",
        "比较锁文件摘要和镜像源原始文件，确认来源后再刷新缓存。保留完整性校验。",
    ],
    [
        /ERESOLVE|ResolutionImpossible|incompatible dependencies|frozen-lockfile is out of date/i,
        "依赖冲突",
        "核对不兼容的依赖版本和锁文件，使用项目指定的包管理器重新解析。",
    ],
    [
        /could not resolve dependencies|module not found|cannot find module|no matching distribution|unable to locate package|ModuleNotFoundError|missing dependency|依赖缺失/i,
        "依赖解析",
        "核对锁文件、依赖源、离线归档和运行时版本。",
    ],
    [
        /compilation (?:failed|error)|syntaxerror|undefined reference|cannot find symbol|error (?:TS|CS)\d+|error\[E\d+\]|:\d+(?::\d+)?: (?:fatal )?error|\.go:\d+:\d+: (?:undefined:|cannot use |syntax error)|编译错误/i,
        "编译错误",
        "查看该行指向的源文件、编译参数和工具链版本。",
    ],
];

export function diagnoseLog(
    lines: string[],
    start: number,
    end: number,
    stage?: string,
) {
    if (stage === "resource-exhausted") {
        for (let i = end - 1; i > start; i--) {
            if (
                lines[i]?.trim() === "[worker-cause] docker-disk-full" &&
                lines[i - 1]?.includes(
                    " stage=resource-exhausted failed (CalledProcessError)",
                )
            ) {
                return {
                    line: i,
                    category: "Docker 存储空间不足",
                    suggestion:
                        "请核对 Docker 引擎的磁盘限额和可回收构建资源。",
                };
            }
            const evidence = /^\[worker-cause\] (container|builder)-oom$/.exec(
                lines[i]?.trim() ?? "",
            );
            if (
                !evidence ||
                !lines[i - 1]?.includes(
                    " stage=resource-exhausted failed (CalledProcessError)",
                )
            )
                continue;
            return {
                line: i,
                category:
                    evidence[1] === "container"
                        ? "构建容器内存超限"
                        : "BuildKit 容器内存超限",
                suggestion:
                    "Docker 已确认 OOMKilled。请核对容器额度，降低构建并发或改用内存充足的 Worker 后再手动重试。",
            };
        }
    }
    for (let i = start; i < end; i++) {
        const line = lines[i];
        if (!line) continue;
        const level = logLevel(line);
        if (level === "phase" || level === "success" || level === "warning")
            continue;
        if (level === "info" && isBuildReport(line)) continue;
        if (level === "error" && isExitSummary(stepMessage(line))) continue;
        const match = diagnostics.find(([rule]) => rule.test(line));
        if (match) return { line: i, category: match[1], suggestion: match[2] };
    }
}

export function cacheReport(lines: string[]) {
    let hits = 0,
        total = 0;
    for (const line of lines) {
        const match = /^#\d+\s+(CACHED|DONE)(?:\s|$)/.exec(line.trimStart());
        if (match) {
            total++;
            if (match[1] === "CACHED") hits++;
        }
    }
    return { hits, total };
}
