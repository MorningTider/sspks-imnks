import type { AcceptanceModule } from "../types/autoAcceptance";
import type { ContainerInsight } from "./containerRecipes";
import type { RecipeCandidate } from "./recipeCandidates";

export interface ReviewSource {
    evidence?: string[];
    containers?: ContainerInsight[];
    analysisTruncated?: boolean;
    gitlinkCount?: number;
    buildLocations?: {
        workDirectory: string;
        templates: string[];
        entries?: string[];
        outputs?: string[];
        checks?: string[];
    }[];
}

interface Recommendation {
    modules: AcceptanceModule[];
    evidence: string;
}

const ecosystems: Record<string, string> = {
    npm: "Node.js",
    pnpm: "Node.js",
    yarn: "Node.js",
    pip: "Python",
    python: "Python",
    maven: "JVM",
    gradle: "JVM",
    cargo: "Rust",
    go: "Go",
    dotnet: ".NET",
    composer: "PHP",
    cmake: "CMake",
};
const apiDocuments = /^(?:swagger|openapi)\.(?:ya?ml|json)$/;

// 这里只产生可读建议。保存策略和执行检查都由自动验收模块负责。
export function onboardingReview(
    source: ReviewSource,
    recipe?: RecipeCandidate,
) {
    const locations = (source.buildLocations ?? []).filter(
        (location) =>
            !/^(?:examples?|samples?|docs?|tests?)\//i.test(
                location.workDirectory + "/",
            ),
    );
    const issues: string[] = [];
    if (source.analysisTruncated)
        issues.push("扫描不完整，请先核对未分析的目录和声明。");
    if (source.gitlinkCount)
        issues.push(
            "发现 " +
                source.gitlinkCount +
                " 个 Git 子模块。平台不自动拉取，请核对是否需要按锁定提交补充归档和解压路径。",
        );
    const stacks = new Set(
        locations.flatMap((item) =>
            item.templates
                .map((template) => ecosystems[template])
                .filter(Boolean),
        ),
    );
    if (recipe?.nodeEntry && !recipe.dependency)
        issues.push(
            "检测到 Node.js 独立入口 " +
                recipe.nodeEntry +
                "。请核实 DSM 启动环境能直接运行 node，或填写套件内的 Node.js 路径并重新分析。",
        );
    if (stacks.size > 1 && !recipe?.web)
        issues.push(
            "发现多种技术栈（" +
                [...stacks].join("、") +
                "）。请确认所选步骤包含所有必需产物，分开编译时请改用多步骤编排。",
        );
    for (const location of locations) {
        if (!location.templates.length)
            issues.push(
                location.workDirectory +
                    " 未匹配构建模板，请确认是否需要编译该目录。" +
                    (location.checks ?? []).join("。"),
            );
    }
    if (recipe?.template === "go" && !recipe.launch)
        issues.push(
            "未确认 Go 主程序。请检查是否为库或子目录程序，核对 go build 目标并填写实际服务启动命令。",
        );
    if (source.containers?.some((item) => item.checks?.length))
        issues.push(
            "容器声明有未解决项，请核对关联服务、构建参数和持久化路径。",
        );
    const checks: Recommendation[] = [
        {
            modules: ["archive"],
            evidence: "生成 SPK 后检查包结构、摘要和 DSM 兼容性。",
        },
    ];
    const containers = source.containers ?? [];
    if (
        recipe?.launch ||
        locations.some(
            ({ entries, outputs, templates }) =>
                entries?.some((entry) => !entry.startsWith("stage/")) ||
                (templates.includes("cargo") &&
                    outputs?.some((entry) =>
                        entry.startsWith("target/release/"),
                    )) ||
                (templates.includes("cmake") &&
                    outputs?.some((entry) => /^dist\/s?bin\//.test(entry))),
        ) ||
        containers.some((c) => c.nativeLaunch)
    )
        checks.push({
            modules: ["process", "restart"],
            evidence: "有程序入口线索，请核对是否常驻，并验证启动和重启。",
        });
    if (
        recipe?.port ||
        containers.some((c) =>
            c.ports?.some((port) => /^(?:\d+:)?\d+(?:\/tcp)?$/.test(port)),
        )
    )
        checks.push({
            modules: ["tcp"],
            evidence:
                "检测到端口声明。确认协议和实际监听地址后，HTTP 服务可另外配置健康路径。",
        });
    if (containers.some((c) => c.volumes?.length || c.dataMounts?.length))
        checks.push({
            modules: ["files", "backup", "upgrade"],
            evidence:
                "存在挂载声明，请区分配置文件与可写数据。容器卷需要单独验证备份与恢复。",
        });
    if (containers.some((c) => c.dependencies?.length))
        checks.push({
            modules: ["services"],
            evidence:
                "存在关联服务。核对各服务协议和版本，确认隔离环境能提供所需依赖。",
        });
    if (source.evidence?.some((name) => apiDocuments.test(name)))
        checks.push({
            modules: ["http", "api"],
            evidence:
                "发现接口描述文件。请确认哪些接口随包可用，再选择无副作用的探测请求。",
        });
    return { issues, checks };
}
