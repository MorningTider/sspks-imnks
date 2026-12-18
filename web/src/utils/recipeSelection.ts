import type { RecipeCandidate } from "./recipeCandidates";

/** 首次授权时生成备用步骤。缓存标记只影响层导入和导出，保留所有固定输入。 */
export function recoveryPlan(
    command: string,
    primary: string,
    alternate?: string,
) {
    const marker = "# sspks-cache=project\n";
    if (
        command.startsWith(marker) &&
        /^python3 -I \/sspks-(?:native|compose)\.py /.test(
            command.slice(marker.length),
        )
    ) {
        return {
            environment: alternate || primary,
            command: command.slice(marker.length),
            cold: true,
        };
    }
    if (alternate && alternate !== primary)
        return { environment: alternate, command, cold: false };
}

interface Selection {
    item?: RecipeCandidate;
    reason: string;
}

/** 只在输入完整且入口明确时给出单一选择。不会将多服务清单拆成单个镜像。 */
export function chooseRecipe(
    items: RecipeCandidate[],
    composeFiles: string[],
    truncated: boolean,
): Selection {
    if (truncated)
        return { reason: "仓库扫描不完整，请核对未读取的文件并手动选择。" };
    const available = items.filter(
        (item) => !item.optional && !item.incomplete,
    );
    if (composeFiles.length) {
        const manifests = available.filter((item) => item.manifest);
        if (composeFiles.length !== 1 || manifests.length !== 1)
            return {
                reason: "存在多个清单、原生运行限制或未解决的服务配置，请核对后手动选择。",
            };
        const item = manifests[0];
        return {
            item,
            reason: "采用唯一的 Compose 清单，保留服务依赖、端口和卷。",
        };
    }
    const folders = new Set(items.map((item) => item.workDirectory));
    // 根清单已声明唯一完整原生服务时，子目录中的构建文件可属于该服务。
    const rootServices = available.filter(
        (item) =>
            item.launch &&
            item.workDirectory === "." &&
            item.runtime &&
            !item.compose,
    );
    if (
        folders.size > 1 &&
        rootServices.length === 1 &&
        items.every(
            (item) =>
                item.workDirectory === "." ||
                (!item.launch &&
                    item.executor !== "buildkit-shell" &&
                    !item.compose),
        )
    ) {
        return {
            item: rootServices[0],
            reason: "仓库根目录声明了唯一原生服务，子目录未声明独立服务。",
        };
    }
    if (folders.size > 1)
        return {
            reason: "存在多个项目目录，无法判断要打包的应用。请选择对应目录。",
        };
    const launches = available.filter((item) => item.launch);
    if (launches.length === 1)
        return {
            item: launches[0],
            reason: "已识别独立程序入口，优先生成原生服务并在构建时检查运行依赖。",
        };
    const source = available.filter(
        (item) => !item.compose && item.executor !== "buildkit-shell",
    );
    if (source.length === 1 && !launches.length)
        return {
            item: source[0],
            reason: "采用唯一的原生构建模板，请核对产物与启动方式。",
        };
    const exports = available.filter((item) => !item.compose && !item.launch);
    if (exports.length === 1 && !launches.length)
        return {
            item: exports[0],
            reason: "采用明确的原生导出阶段，启动命令需要单独配置。",
        };
    const runtime = available.filter((item) => item.compose);
    if (runtime.length === 1 && !exports.length && !launches.length)
        return {
            item: runtime[0],
            reason: "项目允许容器运行，使用唯一的镜像运行方案。",
        };
    return {
        reason: items.length
            ? "没有唯一且完整的构建入口，请查看候选的待核对项。"
            : "未匹配可用构建方案，请查看分析结果。",
    };
}
