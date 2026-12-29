package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildProgressDto;
import com.morningtider.spk.build.dto.BuildReleaseAssetDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Source;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.dto.BuildTestReportDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.upstream.component.WorkflowPackageVersions;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueBinding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Variant;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.impl.WorkflowSnapshots.SourceSnapshot;
import jakarta.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 构建参数、版本预留和制品关联。事务边界由编排服务统一管理。
 */
@Component
class WorkflowBuilds {

    private static final Pattern REVISION_TAG = Pattern.compile("([0-9]+(?:[.][0-9]+)+)-r([0-9]{1,9})$");
    private static final Pattern TAG_VERSION = Pattern.compile("([0-9]+(?:[._-][0-9]+)+)$");

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private BuildTaskService builds;

    @Resource
    private BuildPipelineMapper recipes;

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private WorkflowPackageVersions packageVersions;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private WorkflowChangelogs changelogs;

    @Resource
    private WorkflowDefinitions flowDefinitions;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    String iterationArchitecture(UpstreamWorkflowRunDo run) {
        Map<String, JsonNode> parameters = flowSnapshots
            .source(run)
            .parameters();
        JsonNode item = parameters == null ? null : parameters.get("item");
        if (item == null ||
            !item.isTextual() ||
            !flowDefinitions.validArchitecture(item.asText())) {
            throw flowDefinitions.invalidCall();
        }
        return item.asText();
    }

    private String iterationRecipe(UpstreamWorkflowRunDo run, Step step) {
        if (step.settings() == null || step.settings().variants().isEmpty()) return step.value();
        String architecture = iterationArchitecture(run);
        return step
            .settings()
            .variants()
            .stream()
            .filter(item -> item.architecture().equals(architecture))
            .map(Variant::revision)
            .findFirst()
            .orElseThrow(flowDefinitions::invalidCall);
    }

    Slot build(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        boolean script = step.kind() == Kind.SCRIPT;
        SourceSnapshot source = flowSnapshots.source(run);
        UpstreamCheckDto checked =
            source.repository() == null
                ? projects.latestCheck(run.getProjectId())
                : new UpstreamCheckDto(source.candidate(),
                      null,
                      null,
                      source.repository(),
                      source.credentialId());
        BuildProgressDto observed =
            slot.buildId() == null ? null : builds.progress(slot.buildId());
        BuildTaskDto previous = observed == null ? null : observed.task();
        String fallback =
            step.settings() == null ? null : step.settings().fallbackRevision();
        boolean switchRecipe =
            previous != null && canRecover(previous, step.value(), fallback);
        if ((previous == null || switchRecipe) &&
            (checked == null ||
                !source
                    .candidate()
                    .commitSha()
                    .equals(checked.candidate().commitSha()))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
        }
        // 远程读取和摘要均在入队事务外进行，轮询已有任务时直接使用快照。
        WorkflowChangelogs.Resolution notes =
            previous == null
                ? changelogs.resolve(run.getProjectId(), step, source)
                : WorkflowChangelogs.Resolution.UNCHANGED;
        String detail = switchRecipe
            ? "主构建 " +
              previous.id() +
              " 在 " +
              previous.failureStage() +
              " 失败，自动切换到备用配方 " +
              fallback +
              "。"
            : notes.message() + "等待构建任务完成。";
        if (previous != null && !switchRecipe) return progress(step,
            slot,
            previous,
            observed.projectTests(),
            false,
            notes,
            detail);
        String recipe = script
            ? null
            : switchRecipe
              ? fallback
              : iterationRecipe(run, step);
        List<String> commands =
            step.kind() == Kind.BUILD_APPLICATION
                ? recipes
                      .findStages(recipe)
                      .stream()
                      .map(stage -> stage.command())
                      .filter(Objects::nonNull)
                      .toList()
                : List.of();
        UpstreamCheckDto buildInput = commands
            .stream()
            .anyMatch(BuildReleaseAssetDto::needsSnapshot)
            ? releaseInput(run, checked)
            : checked;
        Step versionStep = commands
            .stream()
            .anyMatch(command -> command.contains("SPK_PACKAGE_VERSION"))
            ? packageConsumer(run, step)
            : step;
        BuildTaskDto task = transactions.execute(status -> {
            if (runs.cancellation(run.getId()) != null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
            }
            BuildTaskDto queued = builds.enqueueWorkflow(run.getProjectId(),
                buildInput,
                recipe,
                workflowPackageVersion(run, source, versionStep),
                notes.changelog(),
                step.script(),
                script ? run.getId() + "/" + step.id() : null,
                step.files() != null && step.files().output(),
                step.files() == null
                    ? List.of()
                    : step
                          .files()
                          .inputs()
                          .stream()
                          .map(input ->
                              new Source(input.name(),
                                  nodes.get(input.stepId()).buildId()))
                          .toList(),
                script ? resolveValues(step, nodes, source.parameters()) : null,
                buildArchives(step, nodes),
                applicationTarget(run, step));
            if ("CANCELLING".equals(queued.state())) return queued;
            Map<String, Slot> snapshot = new LinkedHashMap<>(nodes);
            snapshot.put(step.id(),
                slot
                    .result("WAITING", null, queued.id(), detail)
                    .withIncoming(slot.incoming()));
            runs.saveRuntime(run.getId(), flowSnapshots.write(snapshot));
            return queued;
        });
        if ("CANCELLING".equals(task.state())) {
            return slot.result("WAITING",
                null,
                slot.buildId(),
                "等待上次构建退出后重新入队。");
        }
        BuildTestReportDto tests =
            "SUCCEEDED".equals(task.state()) || "FAILED".equals(task.state())
                ? builds.progress(task.id()).projectTests()
                : null;
        return progress(step, slot, task, tests, switchRecipe, notes, detail);
    }

    // 只将正式发行附件的公开校验信息交给配方，GitHub 凭证始终由平台解析。
    private UpstreamCheckDto releaseInput(UpstreamWorkflowRunDo run,
        UpstreamCheckDto checked) {
        UpstreamCandidateDto candidate = checked.candidate();
        UpstreamProjectDto project = flowSnapshots.project(run.getProjectId());
        if (checked.credentialId() != null ||
            !checked.repository().equals(project.repository()) ||
            !List.of("RELEASE", "TAG", "LATEST_TAG").contains(candidate.source())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        if ("RELEASE".equals(candidate.source()) &&
            !Boolean.TRUE.equals(project.includePrereleases())) return checked;
        UpstreamCandidateDto release = versions.stableRelease(checked.repository(),
            candidate.ref(),
            candidate.commitSha(),
            project.githubCredentialId());
        return new UpstreamCheckDto(new UpstreamCandidateDto(candidate.source(),
                candidate.ref(),
                candidate.commitSha(),
                release.assets()),
            checked.change(),
            checked.checkedAt(),
            checked.repository(),
            null);
    }

    // 需要填写应用清单的配方和后续组包节点在同一个预约键上取得版本。
    private Step packageConsumer(UpstreamWorkflowRunDo run, Step build) {
        List<Step> consumers = packageConsumers(run, build);
        if (consumers.size() != 1) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_REVISION_INVALID);
        return consumers.getFirst();
    }

    private List<Step> packageConsumers(UpstreamWorkflowRunDo run, Step build) {
        return flowSnapshots
            .readSteps(run.getStepsJson())
            .stream()
            .filter(step -> step.kind() == Kind.PACKAGE_SPK && step.values() != null)
            .filter(step ->
                step
                    .values()
                    .inputs()
                    .stream()
                    .anyMatch(input ->
                            "application".equals(input.name()) &&
                            input.binding() != null &&
                            build.id().equals(input.binding().stepId())))
            .toList();
    }

    // 分离式构建的应用配方没有 INFO。用矩阵和实际消费该归档的组包修订共同确定目标。
    private String applicationTarget(UpstreamWorkflowRunDo run, Step build) {
        if (build.kind() != Kind.BUILD_APPLICATION) return null;
        String target = null;
        if (build.settings() != null && !build.settings().variants().isEmpty()) {
            target = SpkArchitecture.buildPlatform(iterationArchitecture(run));
            if (target == null) throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
        }
        for (Step consumer : packageConsumers(run, build)) {
            BuildPipelineDo revision = recipes.findRevision(run.getProjectId(),
                iterationRecipe(run, consumer));
            if (revision == null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_REVISION_INVALID);
            String platform = SpkArchitecture.buildPlatform(BuildPackageInfo.inspect(revision.packageInfo()).get("arch"));
            if (platform == null || (target != null && !target.equals(platform))) {
                throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
            }
            target = platform;
        }
        return target;
    }

    private Slot progress(Step step,
        Slot slot,
        BuildTaskDto task,
        BuildTestReportDto tests,
        boolean switchRecipe,
        WorkflowChangelogs.Resolution notes,
        String detail) {
        boolean script = step.kind() == Kind.SCRIPT;
        String testResult =
            tests != null &&
            (step.kind() == Kind.BUILD_APPLICATION ||
                step.kind() == Kind.BUILD_SPK)
                ? " 项目测试" + tests.current().label() + "。"
                : "";
        Slot active =
            switchRecipe || !notes.message().isEmpty()
                ? slot.result("WAITING", null, task.id(), detail)
                : slot;
        return switch (task.state()) {
            case "SUCCEEDED" -> {
                if (step.kind() == Kind.BUILD_APPLICATION) {
                    Slot success = active.result("SUCCEEDED",
                        null,
                        task.id(),
                        "已生成应用归档。" + testResult);
                    yield new Slot(success.state(),
                        null,
                        success.buildId(),
                        success.message(),
                        success.attempts(),
                        success.readyAt(),
                        success.completedAt(),
                        success.log(),
                        null,
                        Map.of("archive",
                            mapper.valueToTree(builds.applicationOutput(task.id()))),
                        null);
                }
                yield active.result("SUCCEEDED",
                    task.artifactId(),
                    task.id(),
                    script ? "脚本执行成功。" : "已生成 SPK 草稿。" + testResult);
            }
            case "FAILED" -> active.result("FAILED",
                null,
                task.id(),
                (script
                    ? "脚本失败 · "
                    : step.kind() == Kind.PACKAGE_SPK
                      ? "组包失败 · "
                      : "构建失败 · ") +
                    switch (Objects.requireNonNullElse(task.failureStage(),
                            "查看构建日志")) {
                        case "fetch-source" -> "拉取源码，请核对仓库地址和固定提交";
                        case "prepare-archive" -> "读取应用归档，请检查上游产物绑定";
                        case "assemble-spk" -> "组装 SPK，请检查 INFO 和套件脚本";
                        case "validate-spk" -> "静态校验 SPK";
                        case "prepare-toolchain" -> "准备工具链，请核对已锁定的版本、目标架构和可信目录";
                        case "check-image" -> "检查构建镜像，请核对镜像及架构";
                        case "source-transient" -> "源码传输中断或超时";
                        case "source-auth" -> "源码访问授权失败，请检查 Git 凭证及仓库权限";
                        case "upload-spk" -> "平台拒绝接收 SPK，请查看回传记录";
                        default -> Objects.requireNonNullElse(task.failureStage(),
                            "查看构建日志");
                    } +
                    testResult);
            case "CANCELLED" -> active.result("FAILED",
                null,
                task.id(),
                "构建任务已取消。");
            case "TIMED_OUT" -> active.result("FAILED",
                null,
                task.id(),
                task.heartbeatAt() == null
                    ? "任务超时，未收到 Worker 心跳，请检查队列和节点能力。"
                    : "执行超时或 Worker 心跳中断。");
            case "OUTPUT_DELETED" -> active.result("FAILED",
                null,
                task.id(),
                "构建产物已删除，可重新构建。");
            default -> active.result("WAITING", null, task.id(), detail);
        };
    }

    /** 只有主配方的执行或镜像检查失败才切换一次，不绕过取源、校验、取消和发布策略。 */
    static boolean canRecover(BuildTaskDto task,
        String primary,
        String fallback) {
        return (fallback != null &&
            !fallback.equals(primary) &&
            "FAILED".equals(task.state()) &&
            Objects.equals(primary, task.pipelineRevisionId()) &&
            task.failureStage() != null &&
            task
                .failureStage()
                .matches("custom-stage-[0-9]+|check-image|build-application"));
    }

    private Map<String, String> buildArchives(Step step,
        Map<String, Slot> nodes) {
        return switch (step.kind()) {
            case SCRIPT -> Map.of();
            case PACKAGE_SPK -> Map.of(BuildClaimDto.APPLICATION_INPUT,
                resolveValues(step, nodes, null)
                    .inputs()
                    .get("application")
                    .get("sha256")
                    .asText());
            case BUILD_APPLICATION -> {
                Map<String, String> archives = new LinkedHashMap<>(archiveDigests(step, nodes));
                archives.put(BuildClaimDto.APPLICATION_BUILD, "0".repeat(64));
                yield archives;
            }
            default -> archiveDigests(step, nodes);
        };
    }

    private String workflowPackageVersion(UpstreamWorkflowRunDo run,
        SourceSnapshot source,
        Step step) {
        if (flowDefinitions.incrementsRevision(step)) {
            if (Boolean.TRUE.equals(step.versionFromTag())) {
                return packageVersions.reserveTag(run,
                    source.candidate().commitSha(),
                    step.value(),
                    versionFromTag(source.candidate().ref()));
            }
            return packageVersions.reserve(run,
                source.candidate().commitSha(),
                step.value());
        }
        if (Boolean.TRUE.equals(step.versionFromTag())) {
            return versionFromTag(source.candidate().ref());
        }
        if (step.kind() == Kind.PACKAGE_SPK && source.parameters() != null) {
            JsonNode version = source.parameters().get("localPackageVersion");
            return version == null ? null : version.asText();
        }
        return null;
    }

    private Map<String, String> archiveDigests(Step step,
        Map<String, Slot> nodes) {
        BuildScriptValuesDto values = resolveValues(step, nodes, null);
        if (values == null) return Map.of();
        return values
            .inputs()
            .entrySet()
            .stream()
            .collect(Collectors.toMap(Map.Entry::getKey, entry ->
                    entry.getValue().get("sha256").asText()));
    }

    BuildScriptValuesDto resolveValues(Step step,
        Map<String, Slot> nodes,
        Map<String, JsonNode> parameters) {
        if (step.values() == null) {
            return parameters == null || parameters.isEmpty()
                ? null
                : new BuildScriptValuesDto(parameters, List.of());
        }
        Map<String, JsonNode> inputs = new LinkedHashMap<>();
        if (parameters != null) inputs.putAll(parameters);
        Map<String, Map<String, JsonNode>> upstreamOutputs =
            new LinkedHashMap<>();
        for (ValueInput input : step.values().inputs()) {
            ValueBinding binding = input.binding();
            JsonNode value = input.literal();
            if (binding != null) {
                value = upstreamOutputs
                    .computeIfAbsent(binding.stepId(), id ->
                        flowSnapshots.outputs(nodes.get(id)))
                    .get(binding.output());
            }
            if (!input.type().accepts(value)) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_VALUES_INVALID);
            }
            inputs.put(input.name(), value);
        }
        return new BuildScriptValuesDto(inputs, step.values().outputs());
    }

    String versionFromTag(String tag) {
        tag = GitVersions.withoutMetadata(tag);
        Matcher revision = REVISION_TAG.matcher(tag);
        if (revision.find()) {
            long number = Long.parseLong(revision.group(2));
            if (number < 1 || revision.group(1).length() > 54) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TAG_VERSION);
            }
            return revision.group(1) + "-" + number;
        }
        Matcher matcher = TAG_VERSION.matcher(tag);
        if (!matcher.find() || matcher.group(1).length() > 64) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TAG_VERSION);
        }
        return matcher.group(1);
    }
}
