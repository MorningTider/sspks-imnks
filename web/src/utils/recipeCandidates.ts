import { templateTools, managedTool } from "./toolVersions";
import type { ReviewSource } from "./onboardingReview";
import type { StepExecutor } from "../api/buildTasks";
import {
    containerCandidates,
    type ContainerInsight,
    type RecipeInputs,
} from "./containerRecipes";
import { request } from "../api/request";
import type { ToolRequirement } from "../api/toolchainResolution";
import type { OnboardingRule, WorkflowScript } from "../api/upstreamWorkflow";

interface OnboardingMatch {
    id: string;
    name: string;
    script: WorkflowScript;
    onboarding: OnboardingRule;
}

export interface RecipeCandidate {
    node?: OnboardingMatch;
    template: string;
    tools?: ToolRequirement[];
    dependency?: string;
    runtime?: string;
    workDirectory: string;
    executor: StepExecutor;
    command: string;
    artifactPath: string;
    hint: string;
    compose?: boolean;
    manifest?: boolean;
    manifestPath?: string;
    optional?: boolean;
    convert?: boolean;
    launch?: string;
    incomplete?: boolean;
    port?: string;
}
interface RepositoryLayout extends ReviewSource {
    onboardingMatches?: OnboardingMatch[] | null;
    commitSha: string;
    buildLocations: {
        workDirectory: string;
        templates: string[];
        tools?: ToolRequirement[];
        dependencies?: string[];
        entries?: string[];
        outputs?: string[];
        checks?: string[];
    }[];
    containerBuildFiles: string[];
    composeFiles?: string[];
    analysisTruncated?: boolean;
    containerAllowed?: boolean;
    containers?: ContainerInsight[];
    unknowns: string[];
}

const choices: Record<string, [StepExecutor, string, string, string]> = {
    maven: ["maven", "", "target", "确认 target 中需要打包的 JAR 文件。"],
    npm: ["npm", "", "dist", "确认 package.json 中的 build 脚本和输出目录。"],
    pnpm: ["pnpm", "", "dist", "确认冻结锁文件和离线依赖。"],
    yarn: [
        "shell",
        "yarn install --offline --frozen-lockfile && yarn run build",
        "dist",
        "需准备与 Yarn 版本兼容的离线缓存。",
    ],
    dotnet: [
        "shell",
        "if [ -f packages.lock.json ]; then dotnet restore --locked-mode; else mkdir -p /tmp/sspks-empty-nuget && dotnet restore --source /tmp/sspks-empty-nuget; fi && dotnet build --no-restore --configuration Release --output dist",
        "dist",
        "匹配 .NET SDK，核对 NuGet 锁文件和启动入口。",
    ],
    composer: [
        "shell",
        "COMPOSER_DISABLE_NETWORK=1 composer install --no-interaction --no-dev --no-scripts --no-plugins",
        "vendor",
        "匹配 PHP 和 Composer，核对依赖来源和应用源码的组包目录。",
    ],
    python: ["python", "", "dist", "构建 wheel，运行时与服务入口需另行配置。"],
    pip: [
        "shell",
        'source=requirements.txt\nif [ -f requirements.lock ]; then source=requirements.lock; fi\npython3 -m pip wheel --no-index --find-links=/dependency-cache -r "$source" -w wheelhouse',
        "wheelhouse",
        "仅生成依赖包。还需要应用载荷和启动入口。",
    ],
    gradle: [
        "shell",
        "gradle --offline --no-daemon build",
        "build/libs",
        "需包含 Gradle、JDK 和已准备的缓存。",
    ],
    go: [
        "shell",
        'GOPROXY="${GOPROXY:-off}" go build -mod=readonly -o dist/app .',
        "dist",
        "默认当前目录为单个 main 包，使用离线模块缓存。",
    ],
    cargo: [
        "shell",
        "cargo build --locked --offline --release",
        "target/release",
        "需提供 Cargo.lock 和缓存，建议将产物路径改为具体二进制文件。",
    ],
    cmake: [
        "shell",
        'cmake -S . -B build -DCMAKE_BUILD_TYPE=Release\ncmake --build build\ncmake --install build --prefix "$PWD/dist"',
        "dist",
        "匹配编译器和 CMake，请确认项目提供 install 规则。",
    ],
};
export function candidates(
    layout: RepositoryLayout,
    options: RecipeInputs = {},
): RecipeCandidate[] {
    const native = layout.buildLocations.flatMap(
        ({
            workDirectory,
            templates,
            tools,
            entries,
            outputs,
            checks,
            dependencies,
        }) =>
            templates.flatMap((template) => {
                const registered = managedTool(template);
                if (!registered && !Object.hasOwn(choices, template)) return [];
                const selection: [StepExecutor, string, string, string] =
                    registered
                        ? [
                              "shell",
                              registered + " build",
                              "dist",
                              "平台登记的编译工具。请确认构建命令和输出目录。",
                          ]
                        : choices[template];
                const [executor, command, defaultArtifact, hint] = selection;
                const output =
                    templates.length === 1 &&
                    !entries?.length &&
                    !checks?.length &&
                    outputs?.length === 1
                        ? outputs[0]
                        : "";
                const binary =
                    template === "cargo"
                        ? output.match(
                              /^target\/release\/([a-zA-Z0-9_][a-zA-Z0-9_-]{0,79})$/,
                          )?.[1]
                        : undefined;
                const installed =
                    template === "cmake" &&
                    /^dist\/s?bin\/[a-zA-Z0-9_][a-zA-Z0-9_-]{0,79}$/.test(
                        output,
                    );
                const launch =
                    template === "go" &&
                    templates.length === 1 &&
                    !checks?.length &&
                    entries?.includes("func main()")
                        ? "./dist/app"
                        : binary
                          ? "./" + binary
                          : installed
                            ? "./" + output
                            : undefined;
                return [
                    {
                        template,
                        tools: tools?.filter((tool) =>
                            templateTools(template).includes(tool.tool),
                        ),
                        executor,
                        workDirectory,
                        artifactPath: binary ? output : defaultArtifact,
                        ...(launch && { launch }),
                        incomplete:
                            Boolean(checks?.length) || template === "pip",
                        hint: [
                            launch ? "启动命令 " + launch : hint,
                            ...(checks ?? []),
                            entries?.length ? "入口 " + entries.join("、") : "",
                            outputs?.length
                                ? "产物候选 " + outputs.join("、")
                                : "",
                            dependencies?.length
                                ? "已识别 " + dependencies.length + " 个依赖"
                                : "",
                        ]
                            .filter(Boolean)
                            .join(" · "),
                        command,
                    },
                ];
            }),
    );
    return [
        ...native,
        ...containerCandidates(
            layout.containers ?? [],
            layout.containerAllowed === true,
            options,
        ),
    ];
}
/** 与内置候选分开返回，节点库脚本始终需要核对后才能启用。 */
function nodeRecipe(node: OnboardingMatch): RecipeCandidate {
    const { script, onboarding } = node;
    return {
        node,
        template: "节点库 · " + node.name,
        workDirectory: script.workDirectory,
        executor: "shell",
        command: script.command,
        artifactPath: onboarding.artifactPath,
        launch: onboarding.startCommand,
        port: onboarding.port?.toString(),
        hint: "首次启用时将脚本和固定镜像复制到流水线，后续修改节点库不会影响已保存的流水线。",
    };
}
export async function analyzeCandidate(
    id: string,
    commit: string,
    options: RecipeInputs = {},
) {
    const layout = await request<RepositoryLayout>(
        "/api/admin/upstream/projects/" +
            encodeURIComponent(id) +
            "/analysis?" +
            new URLSearchParams({ commitSha: commit }),
        {
            method: "POST",
            ...(options.parameters?.length
                ? {
                      headers: { "Content-Type": "application/json" },
                      body: JSON.stringify(options.parameters),
                  }
                : {}),
        },
    );
    if (!layout || layout.commitSha !== commit)
        throw new Error("固定提交已变化，请重新获取候选。");
    return {
        layout,
        items: candidates(layout, options),
        nodes: layout.analysisTruncated
            ? []
            : (layout.onboardingMatches ?? []).map(nodeRecipe),
        notes: layout.unknowns,
        containers: layout.containers ?? [],
        composeFiles: layout.composeFiles ?? [],
        truncated: layout.analysisTruncated === true,
    };
}
