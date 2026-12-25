import { toolsByTemplate } from "./toolVersions";
import type { StepExecutor } from "../api/buildTasks";
import {
    containerCandidates,
    type ContainerInsight,
    type RecipeInputs,
} from "./containerRecipes";
import { request } from "../api/request";
import type { ToolRequirement } from "../api/toolchainResolution";

export interface RecipeCandidate {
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
interface RepositoryLayout {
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
        "dotnet restore --locked-mode && dotnet build --no-restore --configuration Release --output dist",
        "dist",
        "需准备离线 NuGet 依赖，并确认启动入口。",
    ],
    composer: [
        "shell",
        "COMPOSER_DISABLE_NETWORK=1 composer install --no-interaction --no-dev --no-scripts --no-plugins",
        "vendor",
        "请核对离线依赖和应用源码的组包目录。",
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
        "需提供可用的 install 规则和本机工具链。",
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
                if (!Object.hasOwn(choices, template)) return [];
                const [executor, command, artifactPath, hint] =
                    choices[template];
                return [
                    {
                        template,
                        tools: tools?.filter((tool) =>
                            toolsByTemplate[template].includes(tool.tool),
                        ),
                        executor,
                        workDirectory,
                        artifactPath,
                        incomplete:
                            Boolean(checks?.length) || template === "pip",
                        hint: [
                            hint,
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
        items: candidates(layout, options),
        notes: layout.unknowns,
        containers: layout.containers ?? [],
        composeFiles: layout.composeFiles ?? [],
        truncated: layout.analysisTruncated === true,
    };
}
