import type { RecipeCandidate } from "./recipeCandidates";
import type { ToolchainResolution } from "../api/toolchainResolution";
import { stageLimits, type PipelineStage } from "../api/buildTasks";
import { automaticPresetLock, fixedImage } from "./toolVersions";

/** 服务端只返回项目相对路径。命令始终由平台生成。 */
export interface SourcePlan {
    goTarget?: string | null;
    nodeEntry?: string | null;
    webDirectory?: string | null;
    webOutput?: string | null;
}

const nodeManagers = new Set(["npm", "pnpm", "yarn"]);
const nodeExecutable =
    /^\/var\/packages\/([a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127})\/target\/(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}\/){0,6}node$/;
const nodeEntry =
    /^(?:dist|app\/(?:dist|build))\/(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}\/){0,5}[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}\.(?:cjs|js|mjs)$/;
const goTarget = /^(?:\.|cmd\/[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63})$/;
const embedded = /^(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}\/){1,8}dist$/;

function webInput(output: string) {
    // 逐级检查目录，不允许借助仓库中的符号链接写入其他位置。
    const parts = output.split("/").slice(0, -1);
    const directories = parts.map(
        (_, i) => "./" + parts.slice(0, i + 1).join("/"),
    );
    return [
        ...directories.map(
            (path) => `test -d ${path} && test ! -L ${path} || exit 1`,
        ),
        `test ! -e ./${output} && test ! -L ./${output} || exit 1`,
        "test -d /stage-inputs/web/dist && test ! -L /stage-inputs/web/dist || exit 1",
        `cp -R -- /stage-inputs/web/dist ./${output}`,
    ];
}

/** 仅在完整的单个原生项目或前后端关系唯一时，合成自动接入候选。 */
export function sourceCandidates(
    native: RecipeCandidate[],
    locations: { workDirectory: string; plan?: SourcePlan | null }[],
    executable = "",
) {
    const result = [...native];
    for (const candidate of result) {
        if (candidate.incomplete || !candidate.tools?.length) continue;
        const plan = locations.find(
            (row) => row.workDirectory === candidate.workDirectory,
        )?.plan;
        if (!plan) continue;
        if (
            candidate.template === "go" &&
            plan.goTarget &&
            goTarget.test(plan.goTarget)
        ) {
            const target = plan.goTarget;
            const lines: string[] = [];
            if (plan.webDirectory || plan.webOutput) {
                if (
                    native.length !== 2 ||
                    !plan.webDirectory ||
                    !plan.webOutput ||
                    !embedded.test(plan.webOutput)
                )
                    continue;
                const prefix =
                    candidate.workDirectory === "."
                        ? ""
                        : candidate.workDirectory + "/";
                if (prefix + plan.webOutput !== plan.webDirectory + "/dist")
                    continue;
                const web = native.find(
                    (item) => item.workDirectory === plan.webDirectory,
                );
                if (
                    !web ||
                    web.incomplete ||
                    !web.tools?.length ||
                    !nodeManagers.has(web.template) ||
                    web.artifactPath !== "dist"
                )
                    continue;
                candidate.web = web;
                candidate.webOutput = plan.webOutput;
                lines.push(...webInput(plan.webOutput));
            }
            if (target !== "." || candidate.web) {
                candidate.command = [
                    "# sspks-go=" + target + ":" + (candidate.webOutput ?? ""),
                    ...lines,
                    'GOPROXY="${GOPROXY:-off}" go build -mod=readonly -o dist/app ' +
                        (target === "." ? "." : "./" + target),
                ].join("\n");
                candidate.launch = "./dist/app";
                candidate.hint =
                    "Go 程序入口 " + target + "/main.go，生成 dist/app。";
            }
            if (candidate.web) return [candidate];
        }
        if (
            nodeManagers.has(candidate.template) &&
            plan.nodeEntry &&
            ((candidate.artifactPath === "dist" &&
                plan.nodeEntry.startsWith("dist/")) ||
                (candidate.artifactPath === "app" &&
                    candidate.command === "sspks:app" &&
                    plan.nodeEntry.startsWith("app/"))) &&
            plan.nodeEntry.length <= 180 &&
            nodeEntry.test(plan.nodeEntry)
        ) {
            const path = nodeExecutable.exec(executable);
            if (executable && !path)
                throw new Error(
                    "请填写 DSM 套件内的 Node.js 可执行文件路径，以 /node 结尾。",
                );
            candidate.nodeEntry = plan.nodeEntry;
            candidate.launch =
                (path ? executable : "node") + " ./" + plan.nodeEntry;
            candidate.dependency = path?.[1];
            candidate.hint = path
                ? "使用 DSM 套件中的 Node.js，组包包含 " +
                  candidate.artifactPath +
                  "。"
                : "未指定 DSM 运行时，请核实套件启动环境中能找到 node，或在上方填写套件内的 Node.js 路径并重新分析。";
        }
    }
    return result;
}

export function webStage(
    web: RecipeCandidate,
    match: ToolchainResolution | undefined,
    platform: string,
): PipelineStage {
    const preset = match?.environment;
    if (
        !match ||
        match.template !== web.template ||
        match.platform !== platform ||
        !fixedImage.test(match.image) ||
        (preset &&
            (preset.executor !== web.executor ||
                preset.image !== match.image)) ||
        (!preset && !match.lock?.startsWith(platform + ";"))
    )
        throw new Error("前端工具链绑定已变化，请重新分析。");
    const stage: PipelineStage = {
        stepKey: "web",
        name: "构建前端",
        executor: web.executor,
        workDirectory: web.workDirectory,
        artifactPath: "dist",
        inputSteps: [],
        command: web.command,
        image: match.image,
        ...(preset
            ? automaticPresetLock(web.template, match.lock, preset.dependency)
            : { autoToolchain: web.template, toolchainLock: match.lock }),
        ...(preset?.dependency
            ? { dependencyArchiveSha256: preset.dependency }
            : {}),
    };
    for (const [key] of stageLimits) stage[key] = preset?.[key] ?? null;
    return stage;
}
