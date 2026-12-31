package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.SourcePlan;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 只改自动接入标记中的受限入口名，不把上游脚本写入 DSM 服务脚本。
 */
final class NativePlanAdaptation {

    private static final String GO_PREFIX = "# sspks-go=";
    private static final String GO_BUILD =
        "GOPROXY=\"${GOPROXY:-off}\" go build -mod=readonly -o dist/app ";
    private static final String NODE_PREFIX = "#!/bin/sh\n# sspks-node=";
    private static final Pattern COMMAND = Pattern.compile("cmd/[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}");
    private static final Pattern NODE = Pattern.compile("(?:dist|app/(?:dist|build))/(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}/){0,5}[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}[.](?:js|mjs|cjs)");

    private NativePlanAdaptation() {}

    /** 保留完整运行时路径、参数和就绪检查，只更新同一类产物目录内的入口。 */
    static String node(String script, SourcePlan plan) {
        if (script == null || !script.startsWith(NODE_PREFIX)) return script;
        int end = script.indexOf('\n', NODE_PREFIX.length());
        if (end < 0 ||
            plan == null ||
            plan.nodeEntry() == null ||
            !NODE.matcher(plan.nodeEntry()).matches()) throw changed();
        String previous = script.substring(NODE_PREFIX.length(), end);
        if (!NODE.matcher(previous).matches() ||
            previous.startsWith("app/") != plan.nodeEntry().startsWith("app/")) throw changed();
        if (previous.equals(plan.nodeEntry())) return script;
        Pattern command = Pattern.compile("(?m)^        nohup /bin/sh -c 'exec (?:/var/packages/[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}/target/(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}/){0,6})?node [.]/(" +
                Pattern.quote(previous) +
                ")' >> ");
        Matcher match = command.matcher(script);
        if (!match.find()) throw changed();
        int start = match.start(1);
        int finish = match.end(1);
        if (match.find()) throw changed();
        return (NODE_PREFIX +
            plan.nodeEntry() +
            script.substring(end, start) +
            plan.nodeEntry() +
            script.substring(finish));
    }

    /** 独立 cmd 程序可改名。多步计划只接受相同的嵌入目标，不能改变输入目录和绑定关系。 */
    static BuildPipelineStageDto go(BuildPipelineStageDto stage,
        SourcePlan plan) {
        String command = stage.command();
        if (!command.startsWith(GO_PREFIX)) return stage;
        if (plan == null || plan.goTarget() == null) throw changed();
        String target = plan.goTarget();
        String web = plan.webOutput();
        if (web != null) {
            if (command.startsWith(GO_PREFIX + target + ":" + web + "\n") &&
                stage.inputSteps().equals(List.of("web"))) return stage;
            throw changed();
        }
        int split = command.indexOf(":\n");
        if (split < GO_PREFIX.length() || !stage.inputSteps().isEmpty()) throw changed();
        String previous = command.substring(GO_PREFIX.length(), split);
        if (!COMMAND.matcher(previous).matches() ||
            !COMMAND.matcher(target).matches() ||
            !command.equals(GO_PREFIX + previous + ":\n" + GO_BUILD + "./" + previous)) throw changed();
        if (previous.equals(target)) return stage;
        return new BuildPipelineStageDto(stage.name(),
            stage.image(),
            stage.workDirectory(),
            GO_PREFIX + target + ":\n" + GO_BUILD + "./" + target,
            stage.artifactPath(),
            stage.executor(),
            stage.stepKey(),
            stage.inputSteps(),
            stage.dependencyArchiveSha256(),
            stage.dependencyInput(),
            stage.timeoutSeconds(),
            stage.cpuPercent(),
            stage.memoryMiB(),
            stage.pids(),
            stage.tmpMiB(),
            stage.fileMiB(),
            stage.autoToolchain(),
            stage.toolchainLock());
    }

    private static UpstreamException changed() {
        return new UpstreamException(UpstreamErrorCode.ADAPTATION_REQUIRED);
    }
}
