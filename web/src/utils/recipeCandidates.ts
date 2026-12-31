import { templateTools, managedTool } from "./toolVersions";
import { sourceCandidates, type SourcePlan } from "./sourcePlans";
import type { ReviewSource } from "./onboardingReview";
import type { StepExecutor } from "../api/buildTasks";
import {
    containerCandidates,
    type ContainerInsight,
    type RecipeInputs,
} from "./containerRecipes";
import { analyzeCommit } from "../api/buildTasks";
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
    web?: RecipeCandidate;
    webOutput?: string;
    nodeEntry?: string;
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
        packageMode?: string | null;
        plan?: SourcePlan | null;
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
/** 仅在模板与固定提交的目录证据一致时生成打包步骤。历史分析沿用原设置。 */
function packageSelection(
    template: string,
    mode: string | null | undefined,
    outputs: string[] | undefined,
    selected: [StepExecutor, string, string, string],
): [StepExecutor, string, string, string] {
    if (template === "npm" && mode === "NODE_PACKAGE") {
        return [
            "npm",
            "sspks:package",
            "app",
            "按 files 收集库和生产依赖。缺少锁文件时由 Worker 解析兼容版本，核对摘要后离线安装。",
        ];
    }
    if ((template === "npm" || template === "pnpm") && mode === "NODE_APP") {
        return [
            selected[0],
            "sspks:app",
            "app",
            "同时打包应用、编译输出和生产依赖。请在运行验证中检查后端和静态资源。",
        ];
    }
    if (
        mode === "NODE_LIBRARY" &&
        (template === "npm" || template === "pnpm")
    ) {
        return [
            selected[0],
            "build",
            "lib",
            "构建 package.json 中声明的 lib 库产物。",
        ];
    }
    if (
        template === "composer" &&
        mode === "PHP_LIBRARY" &&
        outputs?.length &&
        outputs.length <= 12 &&
        outputs.every(
            (path) =>
                /^[a-zA-Z0-9_][a-zA-Z0-9_-]{0,90}(?:[.]php)?$/.test(path) &&
                !["app", "vendor"].includes(path) &&
                !path.includes("\n"),
        )
    ) {
        const sources = outputs.join(" ");
        const command = [
            "set -eu",
            "unexpected=$(find " +
                sources +
                " -name '.*' -o ! -type d ! -name '*.php' -o -type l)",
            'test -z "$unexpected" || { echo "Unexpected files in PHP library source." >&2; exit 2; }',
            selected[1],
            "composer check-platform-reqs --no-dev --no-plugins --no-scripts",
            "mkdir app",
            "cp -R -- vendor composer.json " + sources + " app/",
            "php -r 'require \"app/vendor/autoload.php\";'",
        ].join("\n");
        return [
            "shell",
            command,
            "app",
            "收集自动加载声明中的类库源码和离线安装的运行依赖。",
        ];
    }
    return selected;
}

export function candidates(
    layout: RepositoryLayout,
    options: RecipeInputs & { sourcePlans?: boolean } = {},
): RecipeCandidate[] {
    const native = layout.buildLocations.flatMap(
        ({
            workDirectory,
            templates,
            packageMode,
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
                const [executor, command, defaultArtifact, hint] =
                    packageSelection(template, packageMode, outputs, selection);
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
        ...(options.sourcePlans &&
        !layout.analysisTruncated &&
        !layout.gitlinkCount &&
        !layout.composeFiles?.length &&
        !layout.containerBuildFiles?.length &&
        !layout.containers?.length
            ? sourceCandidates(
                  native,
                  layout.buildLocations,
                  options.executable,
              )
            : native),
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
    options: RecipeInputs & { sourcePlans?: boolean; stored?: boolean } = {},
) {
    const layout = await analyzeCommit<RepositoryLayout>(
        id,
        commit,
        options.parameters,
        options.stored,
    );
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
