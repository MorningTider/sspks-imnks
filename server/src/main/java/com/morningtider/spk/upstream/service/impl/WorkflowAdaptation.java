package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.build.toolchain.ToolchainCatalog.Resolution;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.Container;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FlowCall;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Settings;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Variant;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 只为明确允许自动适配的应用构建生成运行快照，不修改已保存编排和原审批记录。 */
@Component
class WorkflowAdaptation {

    private static final Pattern PLAN = Pattern.compile("(?:# sspks-cache=project\\n)?python3 -I /sspks-(native|compose)\\.py ([a-zA-Z0-9_.-]+) ([a-f0-9]{64})([^\\n]*)\\n# sspks-adapt=([a-f0-9]{40}):([a-f0-9]{64})");
    private static final Pattern PORT = Pattern.compile("(?m)^adminport=\"([0-9]+)\"$");
    private static final Pattern PARAMETER = Pattern.compile(" --set ([^ ]+)");

    @Resource
    private BuildPipelineMapper revisions;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private UpstreamAnalysisService analysis;

    @Resource
    private WorkflowSnapshots snapshots;

    @Resource
    private ToolchainCatalog tools;

    /** 只重算声明了自动工具链的修订，同一运行中的构建和组包共享同一份新锁。 */
    String adaptTools(String project, String commit, String original) {
        if (commit == null) return original;
        List<Step> steps = snapshots.readSteps(original);
        Set<String> ids = new LinkedHashSet<>();
        collectBuildRevisions(steps, ids);
        Map<String, String> replacements = new LinkedHashMap<>();
        UpstreamAnalysisDto report = null;
        for (String id : ids) {
            BuildPipelineDo revision = revisions.findRevision(project, id);
            if (revision == null ||
                revision.approvedBy() == null ||
                revision.packageStep() == null) continue;
            List<BuildPipelineStageDto> stages = revisions.findStages(id);
            if (!Integer.valueOf(BuildPipelineDto.AUTOMATIC_TOOLS).equals(revision.schemaVersion()) &&
                stages.stream().noneMatch(ToolchainCatalog::usesPreset)) continue;
            if (report == null) {
                report = analysis.preview(project, commit, List.of());
                if (report.analysisTruncated() ||
                    !commit.equals(report.commitSha())) throw changed();
            }
            BuildPipelineDto base = BuildPipelineDto.from(revision, stages);
            BuildPipelineDto next = relock(base, report);
            if (next != base) replacements.put(id, save(project, next, id));
        }
        if (replacements.isEmpty()) return original;
        return snapshots.write(rebindTools(project, steps, replacements));
    }

    /** 内联循环使用父项目的固定提交，其他项目的调用保留其独立快照。 */
    private void collectBuildRevisions(List<Step> steps, Set<String> ids) {
        for (Step step : steps) {
            FlowCall call = step.call();
            if (call != null && call.projectId() == null) collectBuildRevisions(call.steps(),
                ids);
            if (step.kind() != Kind.BUILD_APPLICATION &&
                step.kind() != Kind.BUILD_SPK) continue;
            Settings settings = step.settings();
            if (settings != null && !settings.variants().isEmpty()) {
                for (Variant variant : settings.variants())
                    ids.add(variant.revision());
            } else if (step.value() != null) {
                ids.add(step.value());
            }
            if (settings != null && settings.fallbackRevision() != null) ids.add(settings.fallbackRevision());
        }
    }

    private List<Step> rebindTools(String project,
        List<Step> steps,
        Map<String, String> replacements) {
        List<Step> result = new ArrayList<>();
        for (Step step : steps) {
            FlowCall call = step.call();
            if (call != null && call.projectId() == null) {
                List<Step> children = rebindTools(project,
                    call.steps(),
                    replacements);
                if (!children.equals(call.steps())) {
                    String revision = snapshots.runId(project,
                        snapshots.write(children));
                    FlowCall updated = new FlowCall(null,
                        revision,
                        call.input(),
                        call.argument(),
                        call.output(),
                        call.concurrency(),
                        call.times(),
                        call.untilTrue(),
                        children);
                    step = rebind(step, step.value(), step.settings(), updated);
                }
            } else if (step.kind() == Kind.BUILD_APPLICATION ||
                step.kind() == Kind.BUILD_SPK ||
                step.kind() == Kind.PACKAGE_SPK) {
                String id = replacements.getOrDefault(step.value(),
                    step.value());
                Settings settings = step.settings();
                if (settings != null &&
                    (!settings.variants().isEmpty() ||
                        settings.fallbackRevision() != null)) {
                    List<Variant> variants = settings
                        .variants()
                        .stream()
                        .map(item ->
                            new Variant(item.architecture(),
                                replacements.getOrDefault(item.revision(),
                                    item.revision())))
                        .toList();
                    String fallback = replacements.getOrDefault(settings.fallbackRevision(),
                        settings.fallbackRevision());
                    settings = new Settings(settings.dependencies(),
                        settings.confirmed(),
                        settings.approval(),
                        settings.checks(),
                        settings.notifications(),
                        variants,
                        settings.useCatalogDownloadToken(),
                        settings.resource(),
                        settings.incrementRevision(),
                        fallback,
                        settings.changelogMode());
                }
                step = rebind(step, id, settings);
            }
            result.add(step);
        }
        return result;
    }

    BuildPipelineDto relock(BuildPipelineDto base, UpstreamAnalysisDto report) {
        // 脚本及 BuildKit 使用固定客户端镜像，锁仅供 Worker 核验，不访问公共目录。
        if (base.stages().stream().anyMatch(ToolchainCatalog::usesClientTools)) return base;
        List<BuildPipelineStageDto> stages = new ArrayList<>();
        for (BuildPipelineStageDto old : base.stages()) {
            if (old.autoToolchain() == null) {
                stages.add(old);
                continue;
            }
            List<UpstreamAnalysisDto.BuildLocation> locations = report
                .buildLocations()
                .stream()
                .filter(location ->
                    old.workDirectory().equals(location.workDirectory()))
                .toList();
            if (locations.size() != 1) throw new UpstreamException(UpstreamErrorCode.ADAPTATION_DIRECTORY);
            List<String> templates = locations.getFirst().templates();
            String source = ToolchainCatalog.sourceTemplate(old);
            if (ToolDeclarations.NODE_MANAGERS.contains(source)) {
                List<String> managers = templates
                    .stream()
                    .filter(ToolDeclarations.NODE_MANAGERS::contains)
                    .toList();
                if (!managers.isEmpty() && !managers.equals(List.of(source))) throw new UpstreamException(UpstreamErrorCode.ADAPTATION_NODE_MANAGER);
            }
            if (!templates.contains(source)) throw new UpstreamException(UpstreamErrorCode.ADAPTATION_TEMPLATE);
            Resolution selected = tools.recheck(old,
                locations.getFirst().tools());
            stages.add(ToolchainCatalog.bind(old, selected));
        }
        if (stages.equals(base.stages())) return base;
        BuildPipelineStageDto output = stages
            .stream()
            .filter(stage -> base.packageStep().equals(stage.stepKey()))
            .findFirst()
            .orElseThrow(WorkflowAdaptation::changed);
        String info = base.packageInfoSource();
        return new BuildPipelineDto(null,
            base.projectId(),
            info.isEmpty() ? "application" : base.template(),
            output.image(),
            base.workDirectory(),
            base.artifactPath(),
            info,
            base.serviceScript(),
            null,
            base.preUpgrade(),
            base.postUpgrade(),
            base.cleanupAfterUpgrade(),
            base.upgradePolicy(),
            base.packageStep(),
            // 新预设可增加资源上限，由保存入口按实际步骤重新计算所需 Worker 协议。
            null,
            stages,
            null,
            base.payloadIconPath(),
            info);
    }

    String adapt(String project, String commit, String original) {
        if (commit == null || !original.contains("BUILD_APPLICATION")) return original;
        List<Step> steps = snapshots.readSteps(original);
        if (steps.size() != 6 ||
            steps.get(1).kind() != Kind.BUILD_APPLICATION ||
            steps.get(2).kind() != Kind.PACKAGE_SPK ||
            !steps.get(1).value().equals(steps.get(2).value())) return original;
        Step build = steps.get(1);
        BuildPipelineDto base = revision(project, build.value());
        if (base == null ||
            base.stages().isEmpty() ||
            base.stages().getFirst().command() == null ||
            base
                .stages()
                .stream()
                .anyMatch(stage -> stage.autoToolchain() != null)) return original;
        String command = base.stages().getFirst().command();
        Matcher plan = PLAN.matcher(command);
        if (!plan.matches() || commit.equals(plan.group(5))) return original;
        List<String> params = PARAMETER.matcher(plan.group(4))
            .results()
            .map(match -> match.group(1))
            .toList();
        UpstreamAnalysisDto current = analysis.preview(project, commit, params);
        if (current.analysisTruncated() || !commit.equals(current.commitSha())) throw changed();
        BuildPipelineDto next = derive(base, current);
        if (next == base) return original;
        Settings settings = build.settings();
        String fallback = settings == null ? null : settings.fallbackRevision();
        if (fallback != null) {
            BuildPipelineDto backup = revision(project, fallback);
            if (backup == null ||
                backup.stages().isEmpty() ||
                !withoutCache(backup.stages().getFirst().command()).equals(withoutCache(command))) throw changed();
            fallback = save(project, derive(backup, current), fallback);
            settings = new Settings(settings.dependencies(),
                settings.confirmed(),
                settings.approval(),
                settings.checks(),
                settings.notifications(),
                settings.variants(),
                settings.useCatalogDownloadToken(),
                settings.resource(),
                settings.incrementRevision(),
                fallback,
                settings.changelogMode());
        }
        String id = save(project, next, base.id());
        List<Step> result = new ArrayList<>(steps);
        result.set(1, rebind(build, id, settings));
        result.set(2, rebind(steps.get(2), id, steps.get(2).settings()));
        return snapshots.write(result);
    }

    private static String withoutCache(String command) {
        String marker = "# sspks-cache=project\n";
        return command.startsWith(marker)
            ? command.substring(marker.length())
            : command;
    }

    private BuildPipelineDto revision(String project, String id) {
        BuildPipelineDo revision = revisions.findRevision(project, id);
        if (revision == null || revision.approvedBy() == null) return null;
        return BuildPipelineDto.from(revision, revisions.findStages(id));
    }

    private String save(String project, BuildPipelineDto draft, String parent) {
        BuildPipelineDto saved = pipelines.create(project, draft);
        return pipelines.approve(project, saved.id(), "auto:" + parent).id();
    }

    static Step rebind(Step step, String id, Settings settings) {
        return rebind(step, id, settings, step.call());
    }

    private static Step rebind(Step step,
        String id,
        Settings settings,
        FlowCall call) {
        return new Step(step.kind(),
            id,
            step.versionFromTag(),
            step.id(),
            step.name(),
            step.after(),
            step.input(),
            step.targetArchitecture(),
            step.script(),
            step.position(),
            step.conditions(),
            step.files(),
            step.values(),
            step.decision(),
            call,
            step.action(),
            step.routing(),
            settings);
    }

    /** 从经过校验的结构化分析中替换文件摘要、入口和端口，保留原镜像、额度和脚本。 */
    static BuildPipelineDto derive(BuildPipelineDto base,
        UpstreamAnalysisDto report) {
        BuildPipelineStageDto first = base.stages().getFirst();
        Matcher plan = PLAN.matcher(first.command());
        if (!plan.matches()) throw changed();
        boolean compose = plan.group(1).equals("compose");
        String file =
            (".".equals(first.workDirectory())
                ? ""
                : first.workDirectory() + "/") + plan.group(2);
        List<Container> matches = report
            .containers()
            .stream()
            .filter(item -> file.equals(item.file()))
            .toList();
        if (matches.isEmpty() ||
            (compose && !report.containerAllowed()) ||
            (!compose &&
                report
                    .composeFiles()
                    .stream()
                    .anyMatch(path ->
                            !".".equals(first.workDirectory()) ||
                            !path.matches("(?i)(?:examples?|samples?|docs?|tests?)/.+")))) throw changed();
        Container item = matches.getFirst();
        if (plan.group(3).equals(item.digest())) return base;
        if (matches
                .stream()
                .anyMatch(c ->
                        !c.checks().isEmpty() ||
                        !plan.group(6).equals(c.adaptationDigest()))) throw changed();
        String options = plan
            .group(4)
            .replaceFirst(" --compatible [a-f0-9]{64}",
                " --compatible " + item.compatibleDigest());
        if (!compose) {
            UpstreamAnalysisDto.NativeLaunch entry = item.nativeLaunch();
            if (entry == null ||
                !options.contains(" --runtime " + entry.runtime()) ||
                !base.serviceScript().contains("./sspks-run")) throw changed();
            options =
                " " +
                entry.directory() +
                " " +
                entry.program() +
                options.substring(options.indexOf(" --runtime "));
        }
        String updated =
            first.command().substring(0, plan.start(3)) +
            item.digest() +
            options +
            "\n# sspks-adapt=" +
            report.commitSha() +
            ":" +
            item.adaptationDigest();
        List<BuildPipelineStageDto> stages = new ArrayList<>(base.stages());
        stages.set(0,
            new BuildPipelineStageDto(first.name(),
                first.image(),
                first.workDirectory(),
                updated,
                first.artifactPath(),
                first.executor(),
                first.stepKey(),
                first.inputSteps(),
                first.dependencyArchiveSha256(),
                first.dependencyInput(),
                first.timeoutSeconds(),
                first.cpuPercent(),
                first.memoryMiB(),
                first.pids(),
                first.tmpMiB(),
                first.fileMiB()));
        String info = base.packageInfoSource();
        String script = base.serviceScript();
        List<String> ports = matches
            .stream()
            .flatMap(c -> c.ports().stream())
            .filter(p -> !p.endsWith("/udp") && (!compose || p.contains(":")))
            .map(p -> p.split(":")[0])
            .distinct()
            .toList();
        Matcher previous = PORT.matcher(info);
        if (previous.find()) {
            if (ports.size() != 1) throw changed();
            String port = ports.getFirst();
            String old = previous.group(1);
            if (!old.equals(port) && Integer.parseInt(port) < 1024) throw changed();
            info = previous.replaceFirst("adminport=\"" + port + "\"");
            script = script.replaceAll("(PORT=|127[.]0[.]0[.]1:)" + old + "(?![0-9])",
                "$1" + port);
            if (!compose) {
                // 结构摘要已固定其余参数，只同步显式端口及其分隔符，保留启动脚本的其他内容。
                List<String> flags = item
                    .nativeLaunch()
                    .arguments()
                    .stream()
                    .filter(arg -> arg.startsWith("--port"))
                    .toList();
                if (flags.size() > 1) throw changed();
                if (!flags.isEmpty()) {
                    String flag = flags.getFirst();
                    if (!flag.matches("--port[= ]" + port)) throw changed();
                    Pattern original = Pattern.compile("(?<!\\S)--port[= ]" + old + "(?=\\s|'|$)");
                    if (!original.matcher(script).find()) throw changed();
                    script = original
                        .matcher(script)
                        .replaceFirst(Matcher.quoteReplacement(flag));
                }
            }
        } else if (!ports.isEmpty()) throw changed();
        return new BuildPipelineDto(null,
            base.projectId(),
            base.template(),
            base.image(),
            base.workDirectory(),
            base.artifactPath(),
            info,
            script,
            null,
            base.preUpgrade(),
            base.postUpgrade(),
            base.cleanupAfterUpgrade(),
            base.upgradePolicy(),
            base.packageStep(),
            base.schemaVersion(),
            stages,
            null,
            base.payloadIconPath(),
            info);
    }

    private static UpstreamException changed() {
        return new UpstreamException(UpstreamErrorCode.ADAPTATION_REQUIRED);
    }
}
