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
    const example = /^(?:examples?|samples?|docs?|tests?)\//i;
    const primary = composeFiles.filter((path) => !example.test(path));
    if (
        primary.length === 1 &&
        composeFiles.length > 1 &&
        !primary[0].includes("/")
    ) {
        const roots = available.filter(
            (item) => item.manifest && item.manifestPath === primary[0],
        );
        if (roots.length === 1)
            return {
                item: roots[0],
                reason: "采用根目录唯一的 Compose 清单，略过示例、测试和文档目录中的清单。",
            };
    }
    const rootOnly = items.filter(
        (item) => !example.test(item.workDirectory + "/"),
    );
    if (
        !primary.length &&
        (composeFiles.length > 0 || rootOnly.length !== items.length) &&
        rootOnly.every((item) => item.workDirectory === ".")
    ) {
        const launch = rootOnly.filter(
            (item) =>
                !item.incomplete &&
                !item.optional &&
                item.launch &&
                !item.compose,
        );
        if (launch.length === 1)
            return {
                item: launch[0],
                reason: "根目录只有一个完整的原生入口，已排除示例、测试和文档目录。",
            };
    }
    if (composeFiles.length && !primary.length)
        return { reason: "只发现示例、测试或文档清单，请指定实际部署入口。" };
    if (composeFiles.length) {
        const manifests = available.filter(
            (item) => item.manifest && item.manifestPath === composeFiles[0],
        );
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
