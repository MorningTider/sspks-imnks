package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkCompatibilityDto;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkRuntimeCheckService;
import com.morningtider.spk.artifact.support.Ds920Compatibility;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.auth.entity.AdminAccountDo;
import com.morningtider.spk.auth.mapper.AdminAccountMapper;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Source;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.ValueType;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.build.service.BuildLockedDependencyService;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildScriptSyntaxService;
import com.morningtider.spk.build.service.BuildScriptValuesService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.upstream.component.UpstreamSourceValue;
import com.morningtider.spk.upstream.component.UpstreamWorkflowApproval;
import com.morningtider.spk.upstream.component.UpstreamWorkflowCalendar;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp.Response;
import com.morningtider.spk.upstream.component.UpstreamWorkflowPorts;
import com.morningtider.spk.upstream.component.UpstreamWorkflowSpkSources;
import com.morningtider.spk.upstream.component.WorkflowStagedFiles;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowActionDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto.Frequency;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalArtifact;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalRuntimeCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalStaticCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalTask;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Checks;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChildRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Decision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Dependency;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FlowCall;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Join;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.MonitoredRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.NodeRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Notification;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Outcome;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.PendingApproval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ResourcePreview;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunSummary;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.RunTiming;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ScheduleCheck;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Settings;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueBinding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Variant;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto.Mode;
import com.morningtider.spk.upstream.dto.WorkflowNotificationResult.Code;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowEntryDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowScheduleDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowEntryMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper.MonitorFilter;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleCheckMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleCheckMapper.RetrySource;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 编排已有检测、构建、导入和发布服务，持久化等待节点与可重试状态。
 */
@Slf4j
@Service
public class UpstreamWorkflowServiceImpl implements UpstreamWorkflowService {

    @Resource
    private PlatformEventService platformEvents;

    @Resource
    private WorkflowStagedFiles stagedFiles;

    private static final int MAX_ITERATIONS = 256;
    private static final int MAX_PARALLEL = 16;
    private static final int MAX_CHILD_RUNS = 512;

    private static final Pattern TAG_VERSION = Pattern.compile("([0-9]+(?:[._-][0-9]+)+)$");

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private UpstreamWorkflowHttp http;

    @Resource
    private UpstreamWorkflowApproval approvalRules;

    @Resource
    private WorkflowNotificationService notifications;

    @Resource
    private AdminAccountMapper accounts;

    @Value("${platform.repository-base-url:}")
    private String publicBase;

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private BuildDependencyArchiveService dependencyArchives;

    @Resource
    private BuildLockedDependencyService lockedDependencies;

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private GitCredentialService credentials;

    @Resource
    private UpstreamWorkflowEntryMapper entries;

    @Resource
    private UpstreamWorkflowScheduleMapper calendars;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private UpstreamWorkflowScheduleCheckMapper scheduleChecks;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private UpstreamScheduleService schedules;

    @Resource
    private UpstreamAssetImportService imports;

    @Resource
    private UpstreamWorkflowSpkSources spkSources;

    @Resource
    private BuildTaskService builds;

    @Resource
    private BuildScriptValuesService scriptValues;

    @Resource
    private BuildScriptSyntaxService syntax;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private PackageStore packages;

    @Resource
    private SpkRuntimeCheckService runtimeChecks;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private TransactionTemplate transactions;

    @Value("${platform.storage}")
    private String storage;

    @Resource
    private UpstreamResourceService reusableResources;

    @Override
    public UpstreamWorkflowDto configuration(String projectId) {
        UpstreamProjectDto project = project(projectId);
        int interval = schedules.schedule(projectId).intervalMinutes();
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow != null) {
            return new UpstreamWorkflowDto(workflow.isScheduled(),
                workflow.getRevision(),
                readSteps(workflow.getStepsJson()),
                interval,
                calendarView(calendars.selectById(projectId)),
                entries.list(projectId).stream().map(this::entryView).toList());
        }
        if (UpstreamCandidateDto.WORKSPACE.equals(project.source())) {
            return new UpstreamWorkflowDto(false, null, List.of(), interval);
        }
        boolean releaseAsset =
            "RELEASE".equals(project.source()) &&
            project.releaseAssetSuffix() != null &&
            project
                .releaseAssetSuffix()
                .toLowerCase(Locale.ROOT)
                .endsWith(".spk");
        List<Step> steps = new ArrayList<>(UpstreamWorkflowGraph.withDependencies(releaseAsset
                    ? List.of(new Step(Kind.RESOURCE, "PROJECT_RELEASE"),
                          new Step(Kind.VERIFY_SPK,
                              Ds920Compatibility.ACCEPTANCE_FIRMWARE),
                          new Step(Kind.APPROVAL, ""),
                          new Step(Kind.PUBLISH, ""))
                    : List.of(new Step(Kind.RESOURCE, "GIT"),
                          new Step(Kind.BUILD_APPLICATION, ""),
                          new Step(Kind.PACKAGE_SPK,
                              "",
                              taggedSource(project.source())),
                          new Step(Kind.VERIFY_SPK,
                              Ds920Compatibility.ACCEPTANCE_FIRMWARE),
                          new Step(Kind.APPROVAL, ""),
                          new Step(Kind.PUBLISH, ""))));
        if (releaseAsset) {
            Step resource = steps.getFirst();
            steps.set(0,
                new Step(resource.kind(),
                    resource.value(),
                    null,
                    resource.id(),
                    null,
                    resource.after(),
                    null,
                    null,
                    null,
                    null,
                    Map.of(),
                    null,
                    new UpstreamWorkflowDto.ScriptValues(List.of(new ValueInput("suffix",
                                ValueType.STRING,
                                TextNode.valueOf(project.releaseAssetSuffix()),
                                null)),
                        List.of()),
                    null,
                    null,
                    null,
                    null,
                    null));
        } else {
            Step pack = steps.get(2);
            steps.set(2,
                new Step(pack.kind(),
                    pack.value(),
                    pack.versionFromTag(),
                    pack.id(),
                    pack.name(),
                    pack.after(),
                    null,
                    null,
                    null,
                    null,
                    Map.of(),
                    null,
                    new UpstreamWorkflowDto.ScriptValues(List.of(new ValueInput("application",
                                ValueType.ARCHIVE,
                                null,
                                new ValueBinding(steps.get(1).id(), "archive"))),
                        List.of()),
                    null,
                    null,
                    null,
                    null,
                    null));
        }
        return new UpstreamWorkflowDto(false, null, steps, interval);
    }

    @Override
    @Transactional
    public void deleteConfiguration(String projectId) {
        project(projectId);
        if (workflows.deleteIdleConfiguration(projectId) == 0) {
            if (workflows.selectById(projectId) != null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CONFIGURATION_IN_USE);
            }
            return;
        }
        schedules.setInterval(projectId, 0);
    }

    @Override
    @Transactional
    public UpstreamWorkflowDto save(String projectId,
        UpstreamWorkflowDto draft) {
        UpstreamWorkflowDo existing = workflows.selectById(projectId);
        List<Step> steps = prepareDraft(project(projectId), draft, existing);
        if (draft.scheduled() && steps.stream().anyMatch(this::localApplication)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        int interval =
            draft.calendar() != null &&
            draft.calendar().frequency() == Frequency.PLATFORM
                ? schedules.setInterval(projectId, 0)
                : draft.intervalMinutes() == null
                  ? schedules.schedule(projectId).intervalMinutes()
                  : schedules.setInterval(projectId, draft.intervalMinutes());
        boolean enabling =
            draft.scheduled() && (existing == null || !existing.isScheduled());
        if (existing != null) {
            List<Step> previous = readSteps(existing.getStepsJson());
            if (previous
                    .stream()
                    .map(Step::withoutPosition)
                    .toList()
                    .equals(steps.stream().map(Step::withoutPosition).toList())) {
                if (existing.isScheduled() != draft.scheduled() ||
                    !previous.equals(steps)) {
                    existing.setScheduled(draft.scheduled());
                    existing.setStepsJson(write(steps));
                    workflows.updateById(existing);
                }
                return new UpstreamWorkflowDto(existing.isScheduled(),
                    existing.getRevision(),
                    steps,
                    interval,
                    saveCalendar(projectId, draft.calendar(), enabling),
                    saveEntries(projectId, draft.entries(), steps));
            }
        }
        UpstreamWorkflowDo workflow = new UpstreamWorkflowDo();
        workflow.setProjectId(projectId);
        workflow.setScheduled(draft.scheduled());
        workflow.setRevision(UUID.randomUUID().toString());
        workflow.setStepsJson(write(steps));
        if (existing == null) {
            workflows.insert(workflow);
        } else {
            workflows.updateById(workflow);
        }
        return new UpstreamWorkflowDto(workflow.isScheduled(),
            workflow.getRevision(),
            steps,
            interval,
            saveCalendar(projectId, draft.calendar(), enabling),
            saveEntries(projectId, draft.entries(), steps));
    }

    private List<UpstreamWorkflowEntryDto> saveEntries(String projectId,
        List<UpstreamWorkflowEntryDto> drafts,
        List<Step> steps) {
        List<UpstreamWorkflowEntryDo> previous = entries.list(projectId);
        Set<String> rootIds = new HashSet<>();
        for (Step step : steps) {
            if (step.after().isEmpty()) rootIds.add(step.id());
        }
        if (drafts == null) {
            List<UpstreamWorkflowEntryDto> current = previous
                .stream()
                .map(this::entryView)
                .toList();
            if (current
                    .stream()
                    .anyMatch(entry -> !rootIds.containsAll(entry.roots()))) throw invalidEntry();
            return current;
        }
        if (drafts.size() > 24) throw invalidEntry();
        Map<String, UpstreamWorkflowEntryDo> stored = new LinkedHashMap<>();
        for (UpstreamWorkflowEntryDo entry : previous)
            stored.put(entry.getId(), entry);
        Set<String> seen = new HashSet<>();
        for (UpstreamWorkflowEntryDto draft : drafts) {
            if (draft == null ||
                draft.id() == null ||
                !draft.id().matches("[a-zA-Z0-9_-]{1,64}") ||
                !seen.add(draft.id()) ||
                draft.name() == null ||
                draft.name().isBlank() ||
                draft.name().length() > 80 ||
                draft.name().chars().anyMatch(Character::isISOControl) ||
                draft.mode() == null ||
                draft.roots() == null ||
                draft.roots().isEmpty() ||
                !rootIds.containsAll(draft.roots()) ||
                (draft.mode() == Mode.CRON && draft.calendar() == null)) {
                throw invalidEntry();
            }
            UpstreamWorkflowCalendarDto calendar =
                draft.mode() == Mode.CRON
                    ? UpstreamWorkflowCalendar.compile(draft.calendar())
                    : null;
            UpstreamWorkflowEntryDto rule = new UpstreamWorkflowEntryDto(draft.id(),
                draft.name().strip(),
                draft.mode(),
                draft.enabled(),
                draft.roots().stream().distinct().sorted().toList(),
                draft.newVersionOnly(),
                calendar,
                null,
                null);
            UpstreamWorkflowEntryDo old = stored.get(rule.id());
            UpstreamWorkflowEntryDo row = new UpstreamWorkflowEntryDo();
            row.setProjectId(projectId);
            row.setId(rule.id());
            row.setRuleJson(write(rule));
            if (calendar != null && rule.enabled()) {
                UpstreamWorkflowEntryDto oldRule =
                    old == null ? null : entryView(old);
                row.setNextAt(oldRule != null &&
                        oldRule.nextAt() != null &&
                        Objects.equals(oldRule.calendar(), calendar)
                        ? oldRule.nextAt()
                        : UpstreamWorkflowCalendar.next(calendar,
                              System.currentTimeMillis()));
            }
            entries.save(row);
        }
        for (UpstreamWorkflowEntryDo row : previous) {
            if (!seen.contains(row.getId())) entries.remove(projectId,
                row.getId());
        }
        return entries.list(projectId).stream().map(this::entryView).toList();
    }

    private UpstreamWorkflowEntryDto entryView(UpstreamWorkflowEntryDo row) {
        UpstreamWorkflowEntryDto rule = read(row.getRuleJson(),
            new TypeReference<UpstreamWorkflowEntryDto>() {});
        return new UpstreamWorkflowEntryDto(rule.id(),
            rule.name(),
            rule.mode(),
            rule.enabled(),
            rule.roots(),
            rule.newVersionOnly(),
            rule.calendar(),
            row.getNextAt(),
            row.getLastCheckedAt());
    }

    private UpstreamException invalidEntry() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_ENTRY_INVALID);
    }

    private FlowCall pinCall(String projectId, Step step, Step prior) {
        FlowCall call = step.call();
        if (!step.kind().invokesWorkflow() ||
            call == null ||
            projectId.equals(call.projectId())) {
            if (!step.kind().invokesWorkflow() && call == null) return null;
            throw invalidCall();
        }
        FlowCall previous = prior == null ? null : prior.call();
        String revision;
        List<Step> children;
        if (call.projectId() == null) {
            if (step.kind() == Kind.CALL ||
                call.steps() == null ||
                call.steps().isEmpty() ||
                call
                    .steps()
                    .stream()
                    .anyMatch(child ->
                            child == null ||
                            child.kind() == null ||
                            !child.inlineBodySupported())) {
                throw invalidCall();
            }
            UpstreamProjectDto owner = project(projectId);
            children = prepareDraft(owner,
                new UpstreamWorkflowDto(false, null, call.steps()),
                null,
                true);
            Set<String> internalSources = children
                .stream()
                .flatMap(child -> child.after().stream())
                .collect(Collectors.toSet());
            if (children
                    .stream()
                    .filter(child -> child.after().isEmpty())
                    .count() != 1 ||
                children
                    .stream()
                    .filter(child -> !internalSources.contains(child.id()))
                    .count() != 1) {
                throw invalidCall();
            }
            revision = runId(projectId, write(children));
        } else if (previous != null &&
            call.projectId().equals(previous.projectId()) &&
            previous.revision().equals(call.revision())) {
            revision = previous.revision();
            children = previous.steps();
        } else {
            UpstreamWorkflowDo target = workflows.selectById(call.projectId());
            if (target == null ||
                !UpstreamCandidateDto.WORKSPACE.equals(project(call.projectId()).source()) ||
                (call.revision() != null &&
                    !target.getRevision().equals(call.revision()))) {
                throw invalidCall();
            }
            revision = target.getRevision();
            children = readSteps(target.getStepsJson());
        }
        if (nestedInvocationCount(children, projectId, 1) > MAX_CHILD_RUNS ||
            (call.projectId() != null &&
                children.stream().anyMatch(child -> !child.kind().generic()))) {
            throw invalidCall();
        }
        int times =
            step.kind() == Kind.REPEAT && call.times() != null
                ? call.times()
                : 1;
        int concurrency =
            step.kind() == Kind.FOR_EACH && call.concurrency() != null
                ? call.concurrency()
                : 1;
        boolean stop = step.kind() == Kind.REPEAT && call.untilTrue();
        if (times < 1 ||
            times > MAX_ITERATIONS ||
            concurrency < 1 ||
            concurrency > MAX_PARALLEL ||
            (step.kind() == Kind.FOR_EACH &&
                call.input() == null &&
                (call.argument() == null ||
                    !call.argument().isArray() ||
                    call.argument().size() > MAX_ITERATIONS)) ||
            (call.argument() != null &&
                write(call.argument()).getBytes(StandardCharsets.UTF_8).length >
                    64 * 1024)) {
            throw invalidCall();
        }
        if (call.projectId() == null &&
            children
                .stream()
                .anyMatch(child ->
                    List.of(Kind.BUILD_APPLICATION,
                        Kind.PACKAGE_SPK,
                        Kind.VERIFY_SPK).contains(child.kind()))) {
            List<Step> ends = children
                .stream()
                .filter(child ->
                    children
                        .stream()
                        .noneMatch(next -> next.after().contains(child.id())))
                .toList();
            if (step.kind() != Kind.FOR_EACH ||
                call.input() != null ||
                ends.size() != 1 ||
                ends.getFirst().kind() != Kind.VERIFY_SPK ||
                ends.getFirst().targetArchitecture() != null) throw invalidCall();
            Set<String> architectures = new LinkedHashSet<>();
            for (JsonNode item : call.argument()) {
                if (!item.isTextual() ||
                    !validArchitecture(item.asText()) ||
                    !architectures.add(item.asText())) throw invalidCall();
            }
            if (architectures.isEmpty() ||
                children
                    .stream()
                    .filter(child ->
                            child.kind() == Kind.BUILD_APPLICATION ||
                            child.kind() == Kind.PACKAGE_SPK)
                    .anyMatch(child ->
                            !variantArchitectures(child).equals(architectures))) throw invalidCall();
        }
        ValueBinding output = call.output();
        if ((stop && output == null) ||
            (output != null &&
                children
                    .stream()
                    .filter(child -> child.id().equals(output.stepId()))
                    .flatMap(child ->
                        UpstreamWorkflowGraph.outputPorts(child).stream())
                    .noneMatch(port ->
                            port.name().equals(output.output()) &&
                            (!stop || port.type() == ValueType.BOOLEAN)))) {
            throw invalidCall();
        }
        FlowCall pinned = new FlowCall(call.projectId(),
            revision,
            call.input(),
            call.input() == null ? call.argument() : null,
            output,
            concurrency,
            times,
            stop,
            children);
        if (maximumChildren(step.kind(), pinned, projectId, 1) > MAX_CHILD_RUNS) throw invalidCall();
        return pinned;
    }

    private long nestedInvocationCount(List<Step> steps,
        String projectId,
        int depth) {
        return steps
            .stream()
            .filter(step -> step.call() != null)
            .mapToLong(step ->
                maximumChildren(step.kind(), step.call(), projectId, depth + 1))
            .sum();
    }

    private long maximumChildren(Kind kind,
        FlowCall call,
        String projectId,
        int depth) {
        if (depth > 4 || projectId.equals(call.projectId())) throw invalidCall();
        long iterations =
            kind == Kind.FOR_EACH
                ? call.input() == null
                    ? call.argument().size()
                    : call.projectId() == null
                      ? MAX_ITERATIONS
                      : 64
                : call.times();
        return (iterations *
            (1 + nestedInvocationCount(call.steps(), projectId, depth)));
    }

    private UpstreamException invalidCall() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_CALL_INVALID);
    }

    private UpstreamWorkflowCalendarDto saveCalendar(String id,
        UpstreamWorkflowCalendarDto draft,
        boolean enabling) {
        if (draft != null && draft.frequency() == Frequency.PLATFORM) {
            calendars.deleteById(id);
            return null;
        }
        UpstreamWorkflowScheduleDo saved = calendars.selectById(id);
        if (draft == null && saved == null) {
            return null;
        }
        UpstreamWorkflowCalendarDto rule =
            draft == null
                ? calendarRule(saved)
                : UpstreamWorkflowCalendar.compile(draft);
        String json = write(rule);
        if (saved == null) {
            saved = new UpstreamWorkflowScheduleDo();
            saved.setProjectId(id);
            saved.setRuleJson(json);
            saved.setNextCheckAt(UpstreamWorkflowCalendar.next(rule, System.currentTimeMillis()));
            calendars.insert(saved);
        } else if (enabling || !json.equals(saved.getRuleJson())) {
            saved.setRuleJson(json);
            saved.setNextCheckAt(UpstreamWorkflowCalendar.next(rule, System.currentTimeMillis()));
            calendars.updateById(saved);
        }
        return calendarView(saved);
    }

    private UpstreamWorkflowCalendarDto calendarRule(UpstreamWorkflowScheduleDo saved) {
        return read(saved.getRuleJson(),
            new TypeReference<UpstreamWorkflowCalendarDto>() {});
    }

    private UpstreamWorkflowCalendarDto calendarView(UpstreamWorkflowScheduleDo saved) {
        if (saved == null) {
            return null;
        }
        UpstreamWorkflowCalendarDto rule = calendarRule(saved);
        return new UpstreamWorkflowCalendarDto(rule.frequency(),
            rule.hour(),
            rule.minute(),
            rule.weekdays(),
            rule.monthDay(),
            rule.zone(),
            rule.cron(),
            saved.getNextCheckAt());
    }

    private void validate(UpstreamProjectDto project,
        List<Step> steps,
        boolean inline,
        boolean preview) {
        boolean workspace = UpstreamCandidateDto.WORKSPACE.equals(project.source());
        if (workspace &&
            steps
                .stream()
                .anyMatch(step ->
                        !step.kind().supportsWorkspace() ||
                        (step.kind() == Kind.SCRIPT &&
                            (step.script() == null ||
                                !".".equals(step.script().workDirectory()))))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_WORKSPACE_STEP_INVALID);
        }
        String detectionId = steps
            .stream()
            .filter(Step::detectsSource)
            .map(Step::id)
            .findFirst()
            .orElse(null);
        for (Binding node : UpstreamWorkflowGraph.resolve(steps)) {
            Step step = node.step();
            String value = step.value();
            if (step.kind().callsService() && step.action() != null) {
                http.validate(step.action(), step.kind() == Kind.NOTIFY);
            }
            if (step.kind() == Kind.NOTIFY && step.settings() != null) {
                notifications.validate(step.settings().notifications());
            }
            if (step.kind() == Kind.APPROVAL && step.settings() != null) {
                Approval approval = step.settings().approval();
                approvalRules.validate(approval, !step.workflowApproval());
                if (approval != null) {
                    if (approval.approver() != null &&
                        !approval.approver().isBlank() &&
                        !accounts.exists(Wrappers.lambdaQuery(AdminAccountDo.class).eq(AdminAccountDo::getUsername,
                                approval.approver()))) {
                        throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_INPUT);
                    }
                    if (approval.notification() != null) {
                        if (approval.approver() == null ||
                            approval.approver().isBlank()) {
                            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_INPUT);
                        }
                        notifications.validate(List.of(approval.notification()));
                    }
                }
            }
            if (step.kind() == Kind.SCRIPT && step.script() != null) {
                step.script().validate();
                syntax.requireValid(step.script().runtime(),
                    step.script().command());
            }
            boolean valid = switch (step.kind()) {
                case RESOURCE -> validResource(project, step, preview);
                case ENVIRONMENT -> value.isEmpty();
                case DOWNLOAD_SPK -> "RELEASE".equals(project.source()) &&
                    (value.isEmpty() ||
                        value.matches("[A-Za-z0-9._+-]{1,180}"));
                case USE_SPK -> value.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
                case FETCH_SPK, CATALOG_SPK -> "CONFIRMED".equals(value);
                case
                    BUILD_SPK,
                    BUILD_APPLICATION,
                    PACKAGE_SPK -> (!Boolean.TRUE.equals(step.versionFromTag()) ||
                    taggedSource(project.source())) &&
                    recipesMatch(project, step, inline) &&
                    (step.kind() == Kind.PACKAGE_SPK ||
                        inline ||
                        (workspace
                            ? step.values() == null ||
                              step
                                  .values()
                                  .inputs()
                                  .stream()
                                  .noneMatch(input ->
                                      BuildClaimDto.SOURCE_ARCHIVE_INPUT.equals(input.name()))
                            : detectionId != null &&
                              node.ancestors().contains(detectionId)));
                case VERIFY_SPK -> (value.isEmpty() ||
                    value.matches("7[.][0-9]{1,3}-[0-9]{1,10}")) &&
                    (step.targetArchitecture() == null ||
                        List.of("geminilake", "x86_64", "armv8").contains(step.targetArchitecture()));
                case SCRIPT -> step.script() != null && value.isEmpty();
                case GATE -> value.length() <= 500;
                case APPROVAL -> value.isEmpty() || "WORKFLOW".equals(value);
                case MERGE -> value.isEmpty() ||
                    "ALL".equals(value) ||
                    "ANY".equals(value);
                case CHECK_PACKAGE -> value.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}");
                default -> value.isEmpty();
            };
            if (!valid) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
            }
            if (step.kind() == Kind.USE_SPK) {
                packages.find(value, false);
            }
        }
    }

    private boolean recipesMatch(UpstreamProjectDto project,
        Step step,
        boolean inline) {
        List<Variant> variants =
            step.settings() == null ? List.of() : step.settings().variants();
        if (!variants.isEmpty() && !inline) return false;
        Set<String> revisions = variants.isEmpty()
            ? Set.of(step.value())
            : variants
                  .stream()
                  .map(Variant::revision)
                  .collect(Collectors.toSet());
        return (pipelines
                .list(project.id())
                .stream()
                .filter(revision ->
                        revisions.contains(revision.id()) &&
                        revision.approvedBy() != null)
                .filter(revision ->
                        switch (step.kind()) {
                            case PACKAGE_SPK -> !revision
                                .packageInfo()
                                .isBlank();
                            case BUILD_APPLICATION -> !"package".equals(revision.template()) &&
                                revision.schemaVersion() >=
                                    BuildPipelineDto.STEP_SCHEMA_VERSION &&
                                archiveInputsMatch(step, revision.stages());
                            case BUILD_SPK -> !"package".equals(revision.template()) &&
                                !revision.packageInfo().isBlank() &&
                                (!UpstreamCandidateDto.WORKSPACE.equals(project.source()) ||
                                    revision.schemaVersion() >= 4) &&
                                archiveInputsMatch(step, revision.stages());
                            default -> false;
                        })
                .count() == revisions.size());
    }

    private boolean validArchitecture(String architecture) {
        return List.of("geminilake", "x86_64", "armv8").contains(architecture);
    }

    private Set<String> variantArchitectures(Step step) {
        return step.settings() == null
            ? Set.of()
            : step
                  .settings()
                  .variants()
                  .stream()
                  .map(Variant::architecture)
                  .collect(Collectors.toSet());
    }

    @Override
    public UpstreamWorkflowDto previewDraft(String projectId,
        UpstreamWorkflowDto draft) {
        List<Step> steps = prepareDraft(project(projectId),
            draft,
            null,
            false,
            true);
        return new UpstreamWorkflowDto(false,
            null,
            steps,
            null,
            null,
            List.of());
    }

    private List<Step> prepareDraft(UpstreamProjectDto project,
        UpstreamWorkflowDto draft,
        UpstreamWorkflowDo existing) {
        return prepareDraft(project, draft, existing, false);
    }

    private List<Step> prepareDraft(UpstreamProjectDto project,
        UpstreamWorkflowDto draft,
        UpstreamWorkflowDo existing,
        boolean inline) {
        return prepareDraft(project, draft, existing, inline, false);
    }

    private List<Step> prepareDraft(UpstreamProjectDto project,
        UpstreamWorkflowDto draft,
        UpstreamWorkflowDo existing,
        boolean inline,
        boolean preview) {
        String projectId = project.id();
        if (draft == null ||
            draft.steps() == null ||
            draft.steps().isEmpty() ||
            draft.steps().size() > 24 ||
            draft
                .steps()
                .stream()
                .anyMatch(step -> step == null || step.kind() == null)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        Map<String, Step> priorSteps = new LinkedHashMap<>();
        if (existing != null) {
            for (Step prior : readSteps(existing.getStepsJson())) {
                priorSteps.put(prior.id(), prior);
            }
        }
        List<Step> steps = draft
            .steps()
            .stream()
            .map(step -> reusableResources.pin(step, priorSteps.get(step.id())))
            .map(step ->
                new Step(step.kind(),
                    step.value() == null ? "" : step.value().trim(),
                    step.kind() == Kind.BUILD_SPK ||
                        step.kind() == Kind.PACKAGE_SPK
                        ? Boolean.TRUE.equals(step.versionFromTag())
                        : null,
                    step.id(),
                    step.name() == null ? null : step.name().strip(),
                    step.after(),
                    step.input() == null || step.input().isBlank()
                        ? null
                        : step.input(),
                    step.targetArchitecture() == null ||
                        step.targetArchitecture().isBlank()
                        ? null
                        : step.targetArchitecture(),
                    step.kind() == Kind.SCRIPT ? step.script() : null,
                    step.position(),
                    step.conditions(),
                    step.files(),
                    step.values(),
                    step.decision(),
                    pinCall(projectId, step, priorSteps.get(step.id())),
                    step.action(),
                    step.routing(),
                    step.settings()))
            .toList();
        if (steps.stream().anyMatch(step -> !validSettings(step))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        steps = UpstreamWorkflowGraph.compile(steps);
        validate(project, steps, inline, preview);
        if (nestedInvocationCount(steps, projectId, 0) > MAX_CHILD_RUNS) throw invalidCall();
        return steps;
    }

    private boolean validSettings(Step step) {
        UpstreamWorkflowDto.Settings settings = step.settings();
        if (settings == null) return step.kind() != Kind.ENVIRONMENT;
        if ((!settings.dependencies().isEmpty() &&
                step.kind() != Kind.ENVIRONMENT) ||
            (settings.confirmed() != null && step.kind() != Kind.RESOURCE) ||
            (settings.approval() != null && step.kind() != Kind.APPROVAL) ||
            (settings.checks() != null && step.kind() != Kind.VERIFY_SPK) ||
            (!settings.notifications().isEmpty() &&
                step.kind() != Kind.NOTIFY) ||
            (!settings.variants().isEmpty() &&
                !List.of(Kind.BUILD_APPLICATION, Kind.PACKAGE_SPK).contains(step.kind()))) return false;
        if (!settings.variants().isEmpty() &&
            (settings
                .variants()
                .stream()
                .anyMatch(item ->
                        item.architecture() == null ||
                        !validArchitecture(item.architecture()) ||
                        item.revision() == null ||
                        item.revision().isBlank()) ||
                variantArchitectures(step).size() != settings.variants().size())) return false;
        if (step.kind() == Kind.ENVIRONMENT) {
            if (settings.dependencies().isEmpty() ||
                settings.dependencies().size() > 6) return false;
            Set<String> names = new HashSet<>();
            return settings
                .dependencies()
                .stream()
                .allMatch(item ->
                        item.name() != null &&
                        item.name().matches("[a-zA-Z][a-zA-Z0-9_]{0,14}") &&
                        item.kind() != null &&
                        names.add(item.name()));
        }
        Checks expected = settings.checks();
        return (expected == null ||
            ((expected.packageId() == null ||
                expected
                    .packageId()
                    .matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")) &&
                (expected.sha256() == null ||
                    expected.sha256().matches("[A-Fa-f0-9]{64}"))));
    }

    private boolean validResource(UpstreamProjectDto project,
        Step step,
        boolean preview) {
        return switch (step.value()) {
            case "GIT" -> !UpstreamCandidateDto.WORKSPACE.equals(project.source());
            case "LOCAL_APPLICATION" -> UpstreamCandidateDto.WORKSPACE.equals(project.source());
            case "PROJECT_RELEASE" -> "RELEASE".equals(project.source());
            case "UPLOAD", "ARCHIVE", "BINARY", "SOURCE_ARCHIVE", "STORED_ARCHIVE" -> true;
            case
                "RELEASE",
                "WEBSITE",
                "WEBSITE_RELEASE",
                "DIRECT",
                "CATALOG" -> preview ||
                (step.settings() != null &&
                    Boolean.TRUE.equals(step.settings().confirmed()));
            default -> false;
        };
    }

    private boolean archiveInputsMatch(Step step,
        List<BuildPipelineStageDto> stages) {
        Set<String> required = stages
            .stream()
            .map(BuildPipelineStageDto::dependencyInput)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        return step.values() == null
            ? required.isEmpty()
            : required.equals(step
                      .values()
                      .inputs()
                      .stream()
                      .map(ValueInput::name)
                      .filter(name ->
                              !BuildClaimDto.SOURCE_ARCHIVE_INPUT.equals(name))
                      .collect(Collectors.toSet()));
    }

    @Override
    public boolean enqueueScheduled(String projectId, UpstreamCheckDto check) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null) {
            return false;
        }
        if (workflow.isScheduled() && check.candidate().commitSha() != null) {
            String scheduledId = UpstreamCandidateDto.WORKSPACE.equals(check.candidate().source())
                ? runId(projectId, "schedule:" + check.checkedAt())
                : null;
            enqueue(workflow, check, scheduledId, null, "CRON");
        }
        return true;
    }

    @Override
    public boolean checkPlatformSchedule(String projectId, long scheduledAt) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null || !workflow.isScheduled()) return false;
        String id = scheduleCheckId(projectId, null, scheduledAt);
        if (beginScheduleCheck(id, projectId, null, scheduledAt)) {
            checkSchedule(id, projectId, null, scheduledAt, false);
        }
        return true;
    }

    @Override
    @Transactional
    public void dispatchWorkspaceSchedules(long now) {
        for (String projectId : workflows.dueWorkspaceSchedules(now)) {
            if (workflows.claimWorkspaceSchedule(projectId, now) == 1) {
                String id = scheduleCheckId(projectId, null, now);
                if (beginScheduleCheck(id, projectId, null, now)) {
                    finishScheduleCheck(id,
                        projectId,
                        null,
                        now,
                        workspaceCheck(now));
                }
            }
        }
    }

    @Override
    public void dispatchCalendarSchedules(long now) {
        dispatchEntries(now);
        for (UpstreamWorkflowScheduleDo schedule : calendars.due(now)) {
            String projectId = schedule.getProjectId();
            long scheduledAt = schedule.getNextCheckAt();
            String id = scheduleCheckId(projectId, null, scheduledAt);
            try {
                long next = UpstreamWorkflowCalendar.next(calendarRule(schedule),
                    now);
                boolean workspace = UpstreamCandidateDto.WORKSPACE.equals(project(projectId).source());
                if (Boolean.TRUE.equals(transactions.execute(status ->
                                calendars.advance(schedule, next) == 1 &&
                                beginScheduleCheck(id,
                                    projectId,
                                    null,
                                    scheduledAt)))) {
                    checkSchedule(id, projectId, null, scheduledAt, workspace);
                }
            } catch (RuntimeException failure) {
                log.warn("项目 {} 日历调度失败（{}）",
                    projectId,
                    failure.getClass().getSimpleName());
            }
        }
    }

    private void dispatchEntries(long now) {
        for (UpstreamWorkflowEntryDo row : entries.due(now)) {
            String projectId = row.getProjectId();
            try {
                UpstreamWorkflowEntryDto entry = entryView(row);
                long next = UpstreamWorkflowCalendar.next(entry.calendar(),
                    now);
                long scheduledAt = row.getNextAt();
                String id = scheduleCheckId(projectId, entry, scheduledAt);
                boolean workspace = UpstreamCandidateDto.WORKSPACE.equals(project(projectId).source());
                if (Boolean.TRUE.equals(transactions.execute(status ->
                                entries.advance(row, next, now) == 1 &&
                                beginScheduleCheck(id,
                                    projectId,
                                    entry,
                                    scheduledAt)))) {
                    checkSchedule(id, projectId, entry, scheduledAt, workspace);
                }
            } catch (RuntimeException failure) {
                log.warn("项目 {} 触发节点 {} 调度失败（{}）",
                    projectId,
                    row.getId(),
                    failure.getClass().getSimpleName());
            }
        }
    }

    private UpstreamCheckDto workspaceCheck(long time) {
        return new UpstreamCheckDto(UpstreamCandidateDto.workspace(),
            "UNCHANGED",
            Instant.ofEpochMilli(time).toString(),
            "",
            null);
    }

    private String scheduleCheckId(String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt) {
        return runId(projectId,
            "schedule-check:" +
                (entry == null ? "" : entry.id()) +
                ":" +
                scheduledAt);
    }

    private boolean beginScheduleCheck(String id,
        String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt) {
        return (scheduleChecks.begin(id,
                projectId,
                entry == null ? "" : entry.id(),
                entry == null ? null : entry.name(),
                scheduledAt,
                System.currentTimeMillis()) == 1);
    }

    private void checkSchedule(String id,
        String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt,
        boolean workspace) {
        try {
            UpstreamCheckDto check = workspace
                ? workspaceCheck(scheduledAt)
                : projects.check(projectId);
            transactions.executeWithoutResult(status ->
                finishScheduleCheck(id, projectId, entry, scheduledAt, check));
        } catch (RuntimeException failure) {
            String detail = "上游检查或提交运行失败，请查看平台日志。";
            if (failure instanceof ServiceException expected) {
                detail = expected.getMessage();
            }
            scheduleChecks.finish(id, "FAILED", detail, null, null);
            throw failure;
        }
    }

    private void finishScheduleCheck(String id,
        String projectId,
        UpstreamWorkflowEntryDto entry,
        long scheduledAt,
        UpstreamCheckDto check) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        String ref = check.candidate().ref();
        if (workflow == null || (entry == null && !workflow.isScheduled())) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "触发检查期间流水线已停用。",
                ref,
                null);
            return;
        }
        if (entry != null) {
            UpstreamWorkflowEntryDo current = entries.read(projectId,
                entry.id());
            if (current == null || !entryView(current).enabled()) {
                scheduleChecks.finish(id,
                    "SKIPPED",
                    "触发检查期间该入口已停用或移除。",
                    ref,
                    null);
                return;
            }
        }
        if (check.candidate().commitSha() == null) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "没有找到可构建的上游版本。",
                ref,
                null);
            return;
        }
        String execution =
            entry != null
                ? entry.newVersionOnly() &&
                  !UpstreamCandidateDto.WORKSPACE.equals(check.candidate().source())
                    ? null
                    : runId(projectId, "cron:" + entry.id() + ":" + scheduledAt)
                : UpstreamCandidateDto.WORKSPACE.equals(check.candidate().source())
                  ? runId(projectId, "schedule:" + scheduledAt)
                  : null;
        EnqueuedRun queued = enqueueRun(workflow,
            check,
            execution,
            entry,
            "CRON");
        scheduleChecks.finish(id,
            queued.created() ? "STARTED" : "SKIPPED",
            queued.created() ? "已加入运行队列。" : "该版本已存在运行记录。",
            ref,
            queued.run().getId());
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<ScheduleCheck> scheduleHistory(String projectId,
        String entry,
        String keyword,
        String outcome,
        int page,
        int pageSize) {
        long cutoff = scheduleCutoff();
        return ListPage.read(page,
            pageSize,
            scheduleChecks.count(projectId, entry, keyword, outcome, cutoff),
            (offset, limit) ->
                scheduleChecks.page(projectId,
                    entry,
                    keyword,
                    outcome,
                    cutoff,
                    offset,
                    limit));
    }

    private long scheduleCutoff() {
        return System.currentTimeMillis() - Duration.ofMinutes(10).toMillis();
    }

    @Override
    public void retrySchedule(String projectId, String checkId) {
        RetrySource source = scheduleChecks.retrySource(projectId,
            checkId,
            scheduleCutoff());
        if (source == null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCHEDULE_RETRY_CONFLICT);
        String id = UUID.randomUUID().toString();
        transactions.executeWithoutResult(status -> {
            scheduleChecks.begin(id,
                projectId,
                source.entryId(),
                source.entryName(),
                source.scheduledAt(),
                System.currentTimeMillis());
            if (scheduleChecks.attachRetry(id, checkId) != 1) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCHEDULE_RETRY_CONFLICT);
            }
        });
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        UpstreamWorkflowEntryDo row = source.entryId().isEmpty()
            ? null
            : entries.read(projectId, source.entryId());
        UpstreamWorkflowEntryDto entry = row == null ? null : entryView(row);
        if (workflow == null ||
            (source.entryId().isEmpty()
                ? !workflow.isScheduled()
                : entry == null || !entry.enabled())) {
            scheduleChecks.finish(id,
                "SKIPPED",
                "触发入口已停用或移除。",
                null,
                null);
            return;
        }
        checkSchedule(id,
            projectId,
            entry,
            source.scheduledAt(),
            UpstreamCandidateDto.WORKSPACE.equals(project(projectId).source()));
    }

    @Override
    public Run start(String projectId) {
        return startForEvent(projectId,
            UUID.randomUUID().toString(),
            "MANUAL",
            false);
    }

    @Override
    public Run startIntegration(String projectId, String event) {
        return startForEvent(projectId, event, "MANUAL", true);
    }

    @Override
    public Run startApplication(String projectId,
        String packageVersion,
        String expectedSha256,
        InputStream content,
        long size) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null ||
            !UpstreamCandidateDto.WORKSPACE.equals(project(projectId).source()) ||
            packageVersion == null ||
            packageVersion.length() > 64 ||
            !packageVersion.matches("[0-9]+(?:[._-][0-9]+)+")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        List<Step> steps = readSteps(workflow.getStepsJson());
        if (steps.stream().noneMatch(this::localApplication) ||
            steps.stream().noneMatch(step -> step.kind() == Kind.PACKAGE_SPK)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        BuildDependencyArchiveDto archive = dependencyArchives.uploadApplication(content,
            size,
            expectedSha256);
        Map<String, JsonNode> parameters = Map.of("localApplication",
            mapper.valueToTree(archive),
            "localPackageVersion",
            TextNode.valueOf(packageVersion));
        return toRun(enqueueRun(workflow,
                    workspaceCheck(System.currentTimeMillis()),
                    UUID.randomUUID().toString(),
                    null,
                    "MANUAL",
                    parameters).run());
    }

    private boolean localApplication(Step step) {
        return step.kind() == Kind.RESOURCE && "LOCAL_APPLICATION".equals(step.value());
    }

    @Override
    public Run startForEvent(String projectId, String event) {
        return startForEvent(projectId, event, "WEBHOOK", false);
    }

    private Run startForEvent(String projectId,
        String event,
        String trigger,
        boolean fixedRunId) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        List<Step> steps = readSteps(workflow.getStepsJson());
        if (steps.stream().anyMatch(this::localApplication)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
        }
        boolean scriptsOnly = steps
            .stream()
            .allMatch(step -> step.kind().generic() || step.detectsSource());
        String executionId =
            fixedRunId ||
            scriptsOnly ||
            UpstreamCandidateDto.WORKSPACE.equals(project(projectId).source())
                ? runId(projectId, event)
                : null;
        if (executionId != null) {
            UpstreamWorkflowRunDo previous = runs.selectById(executionId);
            if (previous != null) {
                return toRun(previous);
            }
        }
        UpstreamCheckDto check = projects.check(projectId);
        if (check.candidate().commitSha() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
        }
        return toRun(enqueue(workflow, check, executionId, null, trigger));
    }

    @Override
    public Run startEntry(String projectId,
        String entryId,
        String event,
        boolean webhook) {
        UpstreamWorkflowEntryDo row = entries.read(projectId, entryId);
        if (row == null) throw invalidEntry();
        UpstreamWorkflowEntryDto entry = entryView(row);
        if (webhook && (!entry.enabled() || entry.mode() != Mode.WEBHOOK)) throw invalidEntry();
        String runId = runId(projectId, "entry:" + entryId + ":" + event);
        UpstreamWorkflowRunDo existing = runs.selectById(runId);
        if (existing != null) return toRun(existing);
        UpstreamCheckDto check = projects.check(projectId);
        if (check.candidate().commitSha() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
        }
        return toRun(enqueue(workflows.selectById(projectId),
                check,
                runId,
                entry,
                webhook ? "WEBHOOK" : "MANUAL"));
    }

    @Override
    public Run readRun(String projectId, String runId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        return toRun(run);
    }

    private String runId(String projectId, String event) {
        return UUID.nameUUIDFromBytes((projectId + "\n" + event).getBytes(StandardCharsets.UTF_8)).toString();
    }

    @Override
    public List<Run> recent(String projectId) {
        return runs.recent(projectId).stream().map(this::toRun).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<RunSummary> history(String projectId,
        String keyword,
        String state,
        String trigger,
        String entry,
        int page,
        int pageSize) {
        return ListPage.read(page,
            pageSize,
            runs.countHistory(projectId, keyword, state, trigger, entry),
            (offset, limit) ->
                runs
                    .history(projectId,
                        keyword,
                        state,
                        trigger,
                        entry,
                        offset,
                        limit)
                    .stream()
                    .map(this::summary)
                    .toList());
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<MonitoredRun> monitored(MonitorFilter filter,
        int page,
        int size) {
        return ListPage.read(page,
            size,
            runs.countMonitored(filter),
            (offset, limit) -> {
                List<UpstreamWorkflowRunDo> rows = runs.monitored(filter,
                    offset,
                    limit);
                if (rows.isEmpty()) return List.of();
                List<String> ids = rows
                    .stream()
                    .map(UpstreamWorkflowRunDo::getId)
                    .toList();
                Map<String, List<PendingApproval>> approvals = runs
                    .pendingForRuns(ids)
                    .stream()
                    .collect(Collectors.groupingBy(PendingApproval::runId));
                return rows
                    .stream()
                    .map(run ->
                        new MonitoredRun(run.getProjectId(),
                            run.getProjectName(),
                            summary(run),
                            approvals.getOrDefault(run.getId(), List.of())))
                    .toList();
            });
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<PendingApproval> assigned(String actor,
        String keyword,
        int page,
        int size) {
        return ListPage.read(page,
            size,
            runs.countAssigned(actor, keyword),
            (offset, limit) -> runs.assigned(actor, keyword, offset, limit));
    }

    private RunSummary summary(UpstreamWorkflowRunDo run) {
        SourceSnapshot snapshot = source(run);
        EntrySnapshot entry = snapshot.entry();
        RunTiming timing = timing(run);
        return new RunSummary(run.getId(),
            run.getRevision(),
            snapshot.candidate().ref(),
            runStatus(run),
            run.getArtifactId(),
            run.getBuildId(),
            run.getMessage(),
            run.getCreatedAt(),
            timing.completedAt(),
            entry == null ? null : entry.name(),
            entry == null ? null : entry.trigger(),
            timing);
    }

    private RunTiming timing(UpstreamWorkflowRunDo run) {
        Long finished = List.of("SUCCEEDED", "FAILED").contains(run.getState())
            ? Objects.requireNonNullElse(run.getCompletedAt(),
                  run.getAvailableAt())
            : null;
        Long started = run.getStartedAt();
        if (started == null) return new RunTiming(null,
            finished,
            null,
            null,
            null);
        long now = System.currentTimeMillis();
        long approval =
            run.getApprovalMs() +
            (run.getApprovalSince() == null
                ? 0
                : Math.max(0, now - run.getApprovalSince()));
        long active =
            run.getActiveMs() +
            (run.getActiveSince() == null
                ? 0
                : Math.max(0, now - run.getActiveSince()));
        return new RunTiming(started,
            finished,
            Math.max(0, started - run.getCreatedAt()),
            Math.max(0, active - approval),
            approval);
    }

    @Override
    @Transactional
    public void deleteRun(String projectId, String runId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        List<String> ids = runs.familyIds(projectId, runId);
        if (runs.deleteFinished(projectId, runId) == 0) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_DELETE_INELIGIBLE);
        }
        stagedFiles.delete(ids);
        platformEvents.record("WORKFLOW", runId, "RUN_DELETED", null);
    }

    @Override
    @Transactional
    public Run cancel(String projectId, String runId, String actor) {
        UpstreamWorkflowRunDo run = runs.withTiming(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if (run.getCancelRequestedAt() != null) return toRun(run);
        if (!List.of("QUEUED", "RUNNING", "WAITING").contains(run.getState())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
        }
        long now = System.currentTimeMillis();
        runs.requestCancellation(runId, actor, now);
        runs.dropApprovalNotifications(runId, now);
        return toRun(run);
    }

    private String runStatus(UpstreamWorkflowRunDo run) {
        if (run.getCancelledAt() != null) return "CANCELLED";
        if (run.getCancelRequestedAt() != null) return "CANCELLING";
        return run.getState();
    }

    private void closeCancellation(UpstreamWorkflowRunDo run, long now) {
        Map<String, Slot> slots = nodes(run,
            UpstreamWorkflowGraph.resolve(readSteps(run.getStepsJson())));
        Set<String> buildIds = slots
            .values()
            .stream()
            .map(Slot::buildId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        if (run.getBuildId() != null) buildIds.add(run.getBuildId());
        boolean waitingForWorker = false;
        for (String buildId : buildIds) {
            if (!runs.activeBuildConsumer(run.getId(),
                    run.getProjectId(),
                    buildId)) {
                waitingForWorker |= builds.cancelIfActive(buildId);
            }
        }
        if (waitingForWorker) {
            runs.deferCancellation(run.getId(),
                now + Duration.ofSeconds(5).toMillis());
            return;
        }
        if (runs.closeCancellation(run.getId(), now) != 1) return;
        slots.replaceAll((id, slot) ->
            slot.terminal()
                ? slot
                : slot
                      .result("SKIPPED",
                          slot.artifactId(),
                          slot.buildId(),
                          "运行已取消。")
                      .withIncoming(slot.incoming()));
        runs.saveRuntime(run.getId(), write(slots));
        runs.updateTiming(run.getId(), now, false, true);
        runs.completeCancellation(run.getId(), now);
    }

    @Override
    @Transactional
    public Run retry(String projectId, String runId, String nodeId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if ("RUNNING".equals(run.getState()) || runs.cancellation(runId) != null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE);
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(readSteps(run.getStepsJson()));
        Map<String, Slot> nodes = nodes(run, graph);
        Binding failed = graph
            .stream()
            .filter(node ->
                    (nodeId == null || nodeId.equals(node.step().id())) &&
                    "FAILED".equals(nodes.get(node.step().id()).state()))
            .findFirst()
            .orElseThrow(() ->
                new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE));
        Slot previous = nodes.get(failed.step().id());
        if (graph
                .stream()
                .anyMatch(node ->
                        node.ancestors().contains(failed.step().id()) &&
                        nodes.get(node.step().id()).attempts() > 0)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE);
        }
        if ((failed.step().kind() == Kind.BUILD_SPK ||
                failed.step().kind() == Kind.BUILD_APPLICATION ||
                failed.step().kind() == Kind.PACKAGE_SPK ||
                failed.step().kind() == Kind.SCRIPT) &&
            previous.buildId() != null) {
            builds.retry(previous.buildId());
        }
        if (failed.source() != null &&
            failed.draft() == null &&
            !failed.source().equals(failed.step().id()) &&
            failed.step().kind() != Kind.DOWNLOAD_SPK &&
            List.of("SUCCEEDED", "STALE").contains(nodes.get(failed.source()).state()) &&
            !Files.exists(stagedFile(run, failed.source()))) {
            Slot download = nodes.get(failed.source());
            nodes.put(failed.source(), download.requeue());
        }
        nodes.put(failed.step().id(),
            previous.requeue(failed.step().kind() == Kind.NOTIFY));
        for (Binding dependent : graph) {
            Slot state = nodes.get(dependent.step().id());
            if (dependent.ancestors().contains(failed.step().id()) &&
                "SKIPPED".equals(state.state())) {
                nodes.put(dependent.step().id(), state.requeue());
            }
        }
        persist(run, graph, nodes, run.getState(), run.getAvailableAt());
        return toRun(runs.selectById(runId));
    }

    @Override
    public List<ChildRun> children(String projectId,
        String runId,
        String nodeId) {
        Run parent = readRun(projectId, runId);
        List<String> ids = parent
            .nodes()
            .stream()
            .filter(node -> node.id().equals(nodeId))
            .findFirst()
            .map(NodeRun::children)
            .orElse(List.of());
        if (ids.isEmpty()) return List.of();
        Map<String, String> states = new LinkedHashMap<>();
        for (String id : ids) {
            UpstreamWorkflowRunDo child = runs.withTiming(id);
            if (child != null) states.put(id, runStatus(child));
        }
        List<ChildRun> children = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            String state = states.get(id);
            if (state != null) children.add(new ChildRun(id, i + 1, state));
        }
        return children;
    }

    @Override
    @Transactional
    public Run decide(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision) {
        if (decision == null ||
            decision.approved() == null ||
            (decision.note() != null &&
                (decision.note().length() > 500 ||
                    decision.note().chars().anyMatch(Character::isISOControl)))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_INPUT);
        }
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if ("RUNNING".equals(run.getState()) ||
            runs.cancellation(runId) != null ||
            !List.of("WAITING", "QUEUED").contains(run.getState())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(readSteps(run.getStepsJson()));
        Map<String, Slot> nodes = nodes(run, graph);
        Slot slot = nodes.get(nodeId);
        if (slot == null ||
            !"WAITING".equals(slot.state()) ||
            graph
                .stream()
                .noneMatch(node ->
                        node.step().id().equals(nodeId) &&
                        List.of(Kind.GATE, Kind.APPROVAL).contains(node.step().kind()))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        Approval approval = approvalConfiguration(graph, nodeId);
        if (approval != null &&
            approval.approver() != null &&
            !approval.approver().isBlank() &&
            !approval.approver().equals(actor)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_FORBIDDEN);
        }
        if (Boolean.TRUE.equals(decision.approved())) {
            approveArtifacts(artifactIds(slot), actor);
        }
        nodes.put(nodeId,
            slot.review(decision, actor).withIncoming(slot.incoming()));
        skipUnmatched(graph, nodes);
        persist(run, graph, nodes, run.getState(), run.getAvailableAt());
        return toRun(runs.selectById(runId));
    }

    private Approval approvalConfiguration(List<Binding> graph, String nodeId) {
        return graph
            .stream()
            .map(Binding::step)
            .filter(step -> step.id().equals(nodeId) && step.kind() == Kind.APPROVAL)
            .findFirst()
            .map(Step::settings)
            .map(Settings::approval)
            .orElse(null);
    }

    @Override
    public ApprovalTask approvalTask(String projectId,
        String runId,
        String nodeId,
        String actor) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(readSteps(run.getStepsJson()));
        Approval approval = requireAssignedApproval(graph, nodeId, actor);
        if (runs.cancellation(runId) != null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        Map<String, Slot> results = nodes(run, graph);
        Slot slot = results.get(nodeId);
        if (slot.decision() == null && !"WAITING".equals(slot.state())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        Binding approvalNode = graph
            .stream()
            .filter(item -> item.step().id().equals(nodeId))
            .findFirst()
            .orElseThrow();
        Set<String> reached = reachedPredecessors(nodeId, graph, results);
        List<ApprovalArtifact> artifacts = artifactIds(slot)
            .stream()
            .map(id ->
                approvalArtifact(id, approvalNode, graph, results, reached))
            .toList();
        Step step = approvalNode.step();
        return new ApprovalTask(project(projectId).name(),
            step.name(),
            candidate(run).ref(),
            slot.artifactId(),
            approval.instructions(),
            slot.decision() == null
                ? "WAITING"
                : slot.decision()
                  ? "APPROVED"
                  : "REJECTED",
            outputs(slot)
                .getOrDefault("reviewer", TextNode.valueOf(""))
                .asText(),
            slot.completedAt(),
            outputs(slot).getOrDefault("note", TextNode.valueOf("")).asText(),
            artifacts);
    }

    private Set<String> reachedPredecessors(String id,
        List<Binding> graph,
        Map<String, Slot> results) {
        Set<String> reached = new HashSet<>();
        reached.add(id);
        for (Binding binding : graph.reversed()) {
            String key = binding.step().id();
            if (!reached.contains(key)) continue;
            Slot result = results.get(key);
            reached.addAll(result.incoming() == null
                    ? binding.step().after()
                    : result.incoming());
        }
        return reached;
    }

    private ApprovalArtifact approvalArtifact(String id,
        Binding approval,
        List<Binding> graph,
        Map<String, Slot> results,
        Set<String> reached) {
        try {
            SpkArtifactDto artifact = packages.find(id, false);
            SpkCompatibilityDto compatibility = packages.compatibility(id);
            List<ApprovalStaticCheck> staticChecks = new ArrayList<>();
            for (Binding candidate : graph) {
                Step step = candidate.step();
                Slot result = results.get(step.id());
                if (!reached.contains(step.id()) ||
                    result.completedAt() == null ||
                    "SKIPPED".equals(result.state())) continue;
                boolean sameArtifact = id.equals(result.artifactId());
                boolean sameSource =
                    result.artifactId() == null &&
                    approval.source() != null &&
                    approval.source().equals(candidate.source());
                if (step.kind() == Kind.VERIFY_SPK &&
                    (sameArtifact || sameSource)) {
                    staticChecks.add(new ApprovalStaticCheck(step.name(),
                            step.value(),
                            result.state(),
                            result.completedAt()));
                } else if (step.loopVerification() != null &&
                    result.succeeded() &&
                    artifactIds(result).contains(id)) {
                    Step verifier = step.loopVerification();
                    staticChecks.add(new ApprovalStaticCheck(verifier.name(),
                            verifier.value(),
                            "SUCCEEDED",
                            result.completedAt()));
                }
            }
            List<ApprovalRuntimeCheck> physical = runtimeChecks
                .list(id)
                .stream()
                .filter(check ->
                    artifact.getSha256().equalsIgnoreCase(check.sha256()))
                .map(check ->
                    new ApprovalRuntimeCheck(check.firmware(),
                        check.result(),
                        check.checkedAt()))
                .toList();
            return new ApprovalArtifact(id,
                artifact.getPackageId(),
                artifact.getDisplayName(),
                artifact.getVersion(),
                artifact.getArch(),
                compatibility.minimumDsm(),
                compatibility.maximumDsm(),
                artifact.getSha256(),
                true,
                staticChecks,
                physical);
        } catch (ArtifactException missing) {
            if (!ArtifactErrorCode.SPK_NOT_FOUND.getCode().equals(missing.getErrorCode())) throw missing;
            return new ApprovalArtifact(id,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                List.of(),
                List.of());
        }
    }

    @Override
    @Transactional
    public void decideAssigned(String projectId,
        String runId,
        String nodeId,
        String actor,
        ApprovalDecision decision) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        requireAssignedApproval(UpstreamWorkflowGraph.resolve(readSteps(run.getStepsJson())),
            nodeId,
            actor);
        decide(projectId, runId, nodeId, actor, decision);
    }

    private Approval requireAssignedApproval(List<Binding> graph,
        String nodeId,
        String actor) {
        Approval approval = approvalConfiguration(graph, nodeId);
        if (approval == null || !actor.equals(approval.approver())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_FORBIDDEN);
        }
        return approval;
    }

    private UpstreamWorkflowRunDo enqueue(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId,
        UpstreamWorkflowEntryDto entry,
        String trigger) {
        return enqueueRun(workflow, checked, executionId, entry, trigger).run();
    }

    private record EnqueuedRun(UpstreamWorkflowRunDo run, boolean created) {}

    private EnqueuedRun enqueueRun(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId,
        UpstreamWorkflowEntryDto entry,
        String trigger) {
        return enqueueRun(workflow, checked, executionId, entry, trigger, null);
    }

    private EnqueuedRun enqueueRun(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId,
        UpstreamWorkflowEntryDto entry,
        String trigger,
        Map<String, JsonNode> parameters) {
        UpstreamCandidateDto candidate = checked.candidate();
        UpstreamCandidateDto pinned = new UpstreamCandidateDto(candidate.source(),
            candidate.ref(),
            candidate.commitSha(),
            candidate
                .assets()
                .stream()
                .sorted(Comparator.comparing(UpstreamAssetDto::name).thenComparing(UpstreamAssetDto::downloadUrl))
                .toList());
        String candidateJson = write(pinned);
        String key = String.join("\n",
            workflow.getProjectId(),
            workflow.getRevision(),
            candidateJson);
        String id =
            executionId == null
                ? UUID.nameUUIDFromBytes((entry == null ? key : key + "\n" + entry.id()).getBytes(StandardCharsets.UTF_8)).toString()
                : executionId;
        if (executionId != null && runs.wasDeleted(id)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        UpstreamWorkflowRunDo run = new UpstreamWorkflowRunDo();
        run.setId(id);
        run.setProjectId(workflow.getProjectId());
        run.setRevision(workflow.getRevision());
        run.setStepsJson(workflow.getStepsJson());
        run.setCandidateJson(write(new SourceSnapshot(pinned,
                    checked.repository(),
                    checked.credentialId(),
                    parameters,
                    null,
                    entry == null
                        ? new EntrySnapshot(null, List.of(), null, trigger)
                        : new EntrySnapshot(entry.name(),
                              entry.roots(),
                              entry.id(),
                              trigger),
                    notifications.configuration(workflow.getProjectId()))));
        run.setState("QUEUED");
        run.setNextStep(0);
        long now = System.currentTimeMillis();
        run.setCreatedAt(now);
        run.setAvailableAt(now);
        int inserted = runs.enqueue(run);
        return new EnqueuedRun(runs.selectById(id), inserted == 1);
    }

    @Override
    public void executeNext() {
        long now = System.currentTimeMillis();
        UpstreamWorkflowRunDo cancelled = runs.nextCancellation(now);
        if (cancelled != null) {
            transactions.executeWithoutResult(status ->
                closeCancellation(cancelled, now));
            return;
        }
        UpstreamWorkflowRunDo run = runs.next(now);
        long until = now + Duration.ofMinutes(20).toMillis();
        if (run == null ||
            !Boolean.TRUE.equals(transactions.execute(status -> {
                    if (runs.claim(run.getId(), now, until) != 1) return false;
                    boolean first =
                        "QUEUED".equals(run.getState()) &&
                        runs.runtime(run.getId()) == null;
                    runs.startTiming(run.getId(), now, first);
                    return true;
                }))) {
            return;
        }
        List<Binding> graph = UpstreamWorkflowGraph.resolve(readSteps(run.getStepsJson()));
        Map<String, Slot> nodes = nodes(run, graph);
        Binding ready = runnable(graph, nodes)
            .stream()
            .filter(node -> nodes.get(node.step().id()).readyAt() <= now)
            .findFirst()
            .orElse(null);
        if (ready != null) {
            String id = ready.step().id();
            Slot previous = nodes.get(id);
            Slot slot = previous.begin();
            List<String> incoming =
                previous.incoming() == null
                    ? incomingFor(ready.step(), nodes)
                    : previous.incoming();
            try {
                nodes.put(id,
                    executeStep(run, graph, ready, nodes, slot).withIncoming(incoming));
            } catch (Exception failure) {
                String message =
                    failure instanceof ServiceException serviceError
                        ? serviceError.getMessage()
                        : "节点执行失败，请检查服务日志。";
                boolean resume =
                    Set.of(Kind.RELEASE_ARCHIVE,
                        Kind.RESOURCE,
                        Kind.ENVIRONMENT).contains(ready.step().kind()) &&
                    slot.attempts() < 3 &&
                    failure instanceof UpstreamException upstreamFailure &&
                    UpstreamErrorCode.UPSTREAM_ASSET_TRANSFER_INTERRUPTED.getCode().equals(upstreamFailure.getErrorCode());
                Slot failed = resume
                    ? slot.retryTransfer(message)
                    : slot.result("FAILED", null, slot.buildId(), message);
                nodes.put(id, failed.withIncoming(incoming));
                if (failure instanceof ServiceException serviceError &&
                    UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY.getCode().equals(serviceError.getErrorCode()) &&
                    ready.source() != null &&
                    !ready.source().equals(id) &&
                    !Files.exists(stagedFile(run, ready.source()))) {
                    Slot origin = nodes.get(ready.source());
                    nodes.put(ready.source(),
                        origin.result("STALE",
                            null,
                            null,
                            "暂存附件需要重新下载。"));
                }
                log.warn("流水线运行 {} 节点 {} 失败（{}）",
                    run.getId(),
                    id,
                    failure.getClass().getSimpleName());
            }
        }
        skipUnmatched(graph, nodes);
        if (!Boolean.TRUE.equals(transactions.execute(status -> {
                    if (runs.cancellation(run.getId()) != null) {
                        String artifact = nodes
                            .values()
                            .stream()
                            .map(Slot::artifactId)
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse(null);
                        String build = nodes
                            .values()
                            .stream()
                            .map(Slot::buildId)
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse(null);
                        if (runs.yieldCancellation(run.getId(),
                                until,
                                System.currentTimeMillis(),
                                artifact,
                                build) == 1) {
                            runs.saveRuntime(run.getId(), write(nodes));
                        }
                        return false;
                    }
                    persist(run, graph, nodes, "RUNNING", until);
                    return true;
                }))) return;
        if (nodes
                .values()
                .stream()
                .allMatch(slot -> slot.succeeded() || "SKIPPED".equals(slot.state()))) {
            for (Binding node : graph) {
                if (node.step().kind() == Kind.DOWNLOAD_SPK) {
                    try {
                        Files.deleteIfExists(stagedFile(run, node.source()));
                    } catch (IOException failure) {
                        log.warn("无法清除流水线 {} 节点 {} 的暂存附件",
                            run.getId(),
                            node.step().id());
                    }
                }
            }
        }
    }

    private List<Binding> runnable(List<Binding> graph,
        Map<String, Slot> nodes) {
        return graph
            .stream()
            .filter(node -> {
                Slot slot = nodes.get(node.step().id());
                return (List.of("PENDING", "WAITING").contains(slot.state()) &&
                    dependenciesReady(node.step(), nodes) &&
                    !publicationBlocked(graph, node, nodes) &&
                    (node.step().kind().generic() ||
                        graph
                            .stream()
                            .filter(ancestor ->
                                node.ancestors().contains(ancestor.step().id()))
                            .allMatch(ancestor ->
                                    nodes
                                        .get(ancestor.step().id())
                                        .succeeded() ||
                                    (ancestor.step().kind().generic() &&
                                        "SKIPPED".equals(nodes
                                                .get(ancestor.step().id())
                                                .state())))));
            })
            .sorted(Comparator.comparingLong(node ->
                    nodes.get(node.step().id()).readyAt()))
            .toList();
    }

    private List<String> incomingFor(Step step, Map<String, Slot> nodes) {
        List<String> matched = step
            .after()
            .stream()
            .filter(id -> matches(step, id, nodes))
            .toList();
        if (configuredJoin(step) != Join.ANY) return matched;
        return matched
            .stream()
            .min(Comparator.comparingLong(id -> {
                    Long completed = nodes.get(id).completedAt();
                    return completed == null ? Long.MIN_VALUE : completed;
                }))
            .map(List::of)
            .orElseGet(List::of);
    }

    private boolean dependenciesReady(Step step, Map<String, Slot> nodes) {
        if (configuredJoin(step) == Join.ANY) {
            return step
                .after()
                .stream()
                .anyMatch(id -> matches(step, id, nodes));
        }
        if (legacyMergeAny(step)) {
            return (inputsFinished(step, nodes) &&
                step
                    .after()
                    .stream()
                    .anyMatch(id -> matches(step, id, nodes)));
        }
        if (configuredJoin(step) == Join.ALL) {
            return (inputsFinished(step, nodes) &&
                step
                    .after()
                    .stream()
                    .anyMatch(id -> matches(step, id, nodes)) &&
                step
                    .after()
                    .stream()
                    .allMatch(id ->
                            inactiveInput(step, id, nodes) ||
                            matches(step, id, nodes)));
        }
        return step
            .after()
            .stream()
            .allMatch(id -> matches(step, id, nodes));
    }

    private Join configuredJoin(Step step) {
        return step.routing() == null ? null : step.routing().join();
    }

    private boolean legacyMergeAny(Step step) {
        return step.kind() == Kind.MERGE && !"ALL".equals(step.value());
    }

    private boolean inputsFinished(Step step, Map<String, Slot> nodes) {
        return step
            .after()
            .stream()
            .allMatch(id -> nodes.get(id).terminal());
    }

    private Decision predicate(Step step, String predecessor) {
        return step.routing() == null
            ? null
            : step.routing().predicates().get(predecessor);
    }

    private boolean inactiveInput(Step step,
        String id,
        Map<String, Slot> nodes) {
        if (bindsRequiredInput(step, id)) return false;
        if ("SKIPPED".equals(nodes.get(id).state())) return true;
        Outcome outcome = step.conditions().get(id);
        return (nodes.get(id).succeeded() &&
            (predicate(step, id) != null ||
                outcome == Outcome.TRUE ||
                outcome == Outcome.FALSE) &&
            !matches(step, id, nodes));
    }

    private boolean bindsRequiredInput(Step step, String source) {
        return ((step.values() != null &&
                step
                    .values()
                    .inputs()
                    .stream()
                    .anyMatch(input ->
                            input.binding() != null &&
                            source.equals(input.binding().stepId()))) ||
            (step.files() != null &&
                step
                    .files()
                    .inputs()
                    .stream()
                    .anyMatch(input -> source.equals(input.stepId()))) ||
            (step.decision() != null &&
                source.equals(step.decision().source().stepId())) ||
            (step.action() != null &&
                step.action().input() != null &&
                source.equals(step.action().input().stepId())) ||
            (step.call() != null &&
                step.call().input() != null &&
                source.equals(step.call().input().stepId())) ||
            source.equals(step.input()));
    }

    private boolean matches(Step step,
        String predecessor,
        Map<String, Slot> nodes) {
        Slot result = nodes.get(predecessor);
        Decision predicate = predicate(step, predecessor);
        if (predicate != null) {
            return result.succeeded() && compare(predicate, nodes, false);
        }
        return switch (step.conditions().getOrDefault(predecessor, Outcome.SUCCEEDED)) {
            case SUCCEEDED -> result.succeeded() &&
                (result.outputs() == null ||
                    !BooleanNode.FALSE.equals(result.outputs().get("approved")));
            case FAILED -> "FAILED".equals(result.state());
            case FINISHED -> result.succeeded() ||
                "FAILED".equals(result.state());
            case TRUE -> result.succeeded() &&
                Boolean.TRUE.equals(result.decision());
            case FALSE -> result.succeeded() &&
                Boolean.FALSE.equals(result.decision());
            case WAITING_APPROVAL -> "WAITING".equals(result.state());
        };
    }

    private void skipUnmatched(List<Binding> graph, Map<String, Slot> nodes) {
        for (Binding node : graph) {
            Step step = node.step();
            Slot slot = nodes.get(step.id());
            if (!"PENDING".equals(slot.state())) continue;
            if (publicationBlocked(graph, node, nodes) &&
                inputsFinished(step, nodes)) {
                nodes.put(step.id(),
                    slot.result("SKIPPED",
                        null,
                        null,
                        "本次运行未通过安装包审批。"));
                continue;
            }
            boolean skipped =
                configuredJoin(step) != null || legacyMergeAny(step)
                    ? inputsFinished(step, nodes) &&
                      !dependenciesReady(step, nodes)
                    : step
                          .after()
                          .stream()
                          .anyMatch(id -> {
                              Slot predecessor = nodes.get(id);
                              Outcome outcome = step.conditions().get(id);
                              boolean checked =
                                  (step.kind().generic() ||
                                      outcome == Outcome.TRUE ||
                                      outcome == Outcome.FALSE ||
                                      predicate(step, id) != null) &&
                                  (predecessor.succeeded() ||
                                      "FAILED".equals(predecessor.state()));
                              return ("SKIPPED".equals(predecessor.state()) ||
                                  (checked && !matches(step, id, nodes)));
                          });
            if (skipped) {
                nodes.put(step.id(),
                    slot.result("SKIPPED",
                        null,
                        null,
                        "入线结果未满足运行条件。"));
            }
        }
    }

    private boolean publicationBlocked(List<Binding> graph,
        Binding node,
        Map<String, Slot> nodes) {
        return (node.step().kind() == Kind.PUBLISH &&
            graph
                .stream()
                .noneMatch(before ->
                        before.step().kind() == Kind.APPROVAL &&
                        node.ancestors().contains(before.step().id()) &&
                        Objects.equals(node.draft(), before.draft()) &&
                        Boolean.TRUE.equals(nodes.get(before.step().id()).decision())));
    }

    private void persist(UpstreamWorkflowRunDo run,
        List<Binding> graph,
        Map<String, Slot> nodes,
        String expectedState,
        long expectedAt) {
        long now = System.currentTimeMillis();
        List<Binding> ready = runnable(graph, nodes);
        Binding active = ready.isEmpty()
            ? graph
                  .stream()
                  .filter(node ->
                      "FAILED".equals(nodes.get(node.step().id()).state()))
                  .findFirst()
                  .orElse(null)
            : ready.getFirst();
        Slot slot = active == null ? null : nodes.get(active.step().id());
        long due = ready.isEmpty() ? now : Math.max(now, slot.readyAt());
        String state =
            active == null
                ? "SUCCEEDED"
                : ready.isEmpty()
                  ? "FAILED"
                  : due > now
                    ? "WAITING"
                    : "QUEUED";
        String artifact = nodes
            .values()
            .stream()
            .map(Slot::artifactId)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
        String build = nodes
            .values()
            .stream()
            .map(Slot::buildId)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
        int updated = runs.update(null,
            Wrappers.lambdaUpdate(UpstreamWorkflowRunDo.class)
                .eq(UpstreamWorkflowRunDo::getId, run.getId())
                .eq(UpstreamWorkflowRunDo::getState, expectedState)
                .eq(UpstreamWorkflowRunDo::getAvailableAt, expectedAt)
                .set(UpstreamWorkflowRunDo::getState, state)
                .set(UpstreamWorkflowRunDo::getAvailableAt, due)
                .set(UpstreamWorkflowRunDo::getNextStep,
                    active == null ? graph.size() : graph.indexOf(active))
                .set(UpstreamWorkflowRunDo::getArtifactId, artifact)
                .set(UpstreamWorkflowRunDo::getBuildId, build)
                .set(UpstreamWorkflowRunDo::getMessage,
                    slot == null ? null : slot.message()));
        if (updated != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RETRY_STATE);
        }
        runs.saveRuntime(run.getId(), write(nodes));
        boolean finished = "FAILED".equals(state) || "SUCCEEDED".equals(state);
        boolean awaitingApproval =
            !finished &&
            graph
                .stream()
                .anyMatch(binding ->
                        (binding.step().kind() == Kind.APPROVAL ||
                            binding.step().kind() == Kind.GATE) &&
                        "WAITING".equals(nodes.get(binding.step().id()).state()));
        runs.updateTiming(run.getId(), now, awaitingApproval, finished);
        if ("FAILED".equals(state) && active != null) {
            SourceSnapshot snapshot = source(run);
            List<Notification> configured = snapshot.failureNotifications();
            if (configured != null && !configured.isEmpty()) {
                Step failed = active.step();
                notifications.enqueue(run.getId(),
                    "FAILED",
                    "failure/" + failed.id() + "/" + slot.attempts(),
                    configured,
                    notificationEvent(run,
                        failed,
                        slot.artifactId(),
                        "FAILED",
                        slot.message(),
                        null));
            }
        }
        for (Binding binding : graph) {
            Step step = binding.step();
            Slot node = nodes.get(step.id());
            Approval approval =
                step.kind() == Kind.APPROVAL && step.settings() != null
                    ? step.settings().approval()
                    : null;
            if (approval != null &&
                approval.notification() != null &&
                "WAITING".equals(node.state())) {
                notifications.enqueue(run.getId(),
                    "WAITING_APPROVAL",
                    "approval/" + step.id() + "/" + node.attempts(),
                    List.of(approval.notification()),
                    notificationEvent(run,
                        step,
                        node.artifactId(),
                        "WAITING_APPROVAL",
                        node.message(),
                        approval.approver()));
            }
        }
    }

    private Map<String, Slot> nodes(UpstreamWorkflowRunDo run,
        List<Binding> graph) {
        String json = runs.runtime(run.getId());
        if (json != null) {
            return read(json,
                new TypeReference<LinkedHashMap<String, Slot>>() {});
        }
        Map<String, Slot> nodes = new LinkedHashMap<>();
        EntrySnapshot entry = source(run).entry();
        Set<String> selected =
            entry == null || entry.roots() == null
                ? Set.of()
                : new HashSet<>(entry.roots());
        for (int index = 0; index < graph.size(); index++) {
            Binding node = graph.get(index);
            String id = node.step().id();
            if (entry != null &&
                entry.roots() != null &&
                !entry.roots().isEmpty() &&
                !selected.contains(id) &&
                node.step().after().stream().noneMatch(selected::contains)) {
                nodes.put(id,
                    new Slot("SKIPPED",
                        null,
                        null,
                        "未由该触发节点启动。",
                        0,
                        0,
                        null,
                        List.of(),
                        null,
                        null,
                        null));
                continue;
            }
            if (entry != null) selected.add(id);
            Kind kind = node.step().kind();
            boolean complete =
                node.step().detectsSource() || index < run.getNextStep();
            boolean active = index == run.getNextStep();
            String state = complete
                ? "SUCCEEDED"
                : active && "FAILED".equals(run.getState())
                  ? "FAILED"
                  : active && "WAITING".equals(run.getState())
                    ? "WAITING"
                    : "PENDING";
            nodes.put(node.step().id(),
                new Slot(state,
                    complete &&
                        (kind == Kind.BUILD_SPK || kind == Kind.IMPORT_SPK)
                        ? run.getArtifactId()
                        : null,
                    kind == Kind.BUILD_SPK &&
                        (active || complete) &&
                        graph
                            .stream()
                            .filter(item -> item.step().kind() == Kind.BUILD_SPK)
                            .count() == 1
                        ? run.getBuildId()
                        : null,
                    active ? run.getMessage() : null,
                    0,
                    active && "WAITING".equals(state)
                        ? run.getAvailableAt()
                        : 0,
                    null,
                    List.of(),
                    null,
                    node.step().detectsSource()
                        ? detectionOutputs(source(run))
                        : null,
                    null));
        }
        return nodes;
    }

    private record Slot(String state,
        String artifactId,
        String buildId,
        String message,
        int attempts,
        long readyAt,
        Long completedAt,
        List<String> log,
        Boolean decision,
        Map<String, JsonNode> outputs,
        List<String> children,
        List<String> incoming) {
        Slot(String state,
            String artifactId,
            String buildId,
            String message,
            int attempts,
            long readyAt,
            Long completedAt,
            List<String> log,
            Boolean decision,
            Map<String, JsonNode> outputs,
            List<String> children) {
            this(state,
                artifactId,
                buildId,
                message,
                attempts,
                readyAt,
                completedAt,
                log,
                decision,
                outputs,
                children,
                null);
        }

        Slot withIncoming(List<String> sources) {
            return new Slot(state,
                artifactId,
                buildId,
                message,
                attempts,
                readyAt,
                completedAt,
                log,
                decision,
                outputs,
                children,
                sources);
        }

        boolean terminal() {
            return (succeeded() || "FAILED".equals(state) || "SKIPPED".equals(state));
        }

        boolean succeeded() {
            return "SUCCEEDED".equals(state);
        }

        Slot begin() {
            return new Slot(state,
                artifactId,
                buildId,
                message,
                "PENDING".equals(state) ? attempts + 1 : attempts,
                readyAt,
                completedAt,
                log,
                decision,
                outputs,
                children);
        }

        Slot requeue() {
            return requeue(false);
        }

        Slot requeue(boolean preserveOutputs) {
            return new Slot("PENDING",
                artifactId,
                buildId,
                null,
                attempts,
                0,
                null,
                log,
                null,
                preserveOutputs ? outputs : null,
                children);
        }

        Slot retryTransfer(String message) {
            Slot pending = result("PENDING",
                null,
                null,
                message + "，30 秒后自动重试。");
            return new Slot(pending.state(),
                null,
                null,
                pending.message(),
                attempts,
                System.currentTimeMillis() + Duration.ofSeconds(30).toMillis(),
                null,
                pending.log(),
                null,
                null,
                null);
        }

        Slot result(String status,
            String artifact,
            String build,
            String detail) {
            long now = System.currentTimeMillis();
            List<String> entries = log;
            if (!status.equals(state) || !Objects.equals(detail, message)) {
                entries = new ArrayList<>(log.subList(Math.max(0, log.size() - 49), log.size()));
                entries.add(Instant.ofEpochMilli(now) +
                        " " +
                        (detail == null ? status : detail));
            }
            return new Slot(status,
                artifact,
                build,
                detail,
                attempts,
                "WAITING".equals(status)
                    ? now + Duration.ofSeconds(20).toMillis()
                    : 0,
                "SUCCEEDED".equals(status) ||
                    "FAILED".equals(status) ||
                    "SKIPPED".equals(status)
                    ? now
                    : null,
                entries,
                null,
                "SUCCEEDED".equals(status) && artifact != null
                    ? Map.of("artifactId", TextNode.valueOf(artifact))
                    : null,
                null);
        }

        Slot evaluated(boolean matched) {
            Slot result = result("SUCCEEDED",
                null,
                null,
                matched ? "条件成立。" : "条件不成立。");
            return new Slot(result.state(),
                null,
                null,
                result.message(),
                attempts,
                0,
                result.completedAt(),
                result.log(),
                matched,
                null,
                null);
        }

        Slot waitForReview() {
            return waitForReview(null, "等待管理员审批。", Long.MAX_VALUE);
        }

        Slot waitForReview(String artifact, String detail, long readyAt) {
            Slot waiting = result("WAITING", artifact, null, detail);
            return new Slot(waiting.state(),
                artifact,
                null,
                waiting.message(),
                attempts,
                readyAt,
                null,
                waiting.log(),
                null,
                outputs,
                null);
        }

        Slot review(ApprovalDecision decision, String actor) {
            String detail =
                (decision.approved() ? "审批通过" : "审批拒绝") + " · " + actor;
            String note =
                decision.note() == null ? "" : decision.note().strip();
            Slot result = result("SUCCEEDED", artifactId, null, detail);
            Map<String, JsonNode> evidence = new LinkedHashMap<>();
            evidence.put("approved", BooleanNode.valueOf(decision.approved()));
            evidence.put("note", TextNode.valueOf(note));
            evidence.put("reviewer", TextNode.valueOf(actor));
            if (outputs != null && outputs.containsKey("artifactIds")) evidence.put("artifactIds", outputs.get("artifactIds"));
            if (artifactId != null && Boolean.TRUE.equals(decision.approved())) {
                evidence.put("artifactId", TextNode.valueOf(artifactId));
            }
            return new Slot(result.state(),
                artifactId,
                null,
                result.message(),
                attempts,
                0,
                result.completedAt(),
                result.log(),
                decision.approved(),
                Map.copyOf(evidence),
                null);
        }

        Slot invocation(String status,
            String message,
            List<String> children,
            Map<String, JsonNode> values) {
            Slot result = result(status, null, null, message);
            return new Slot(status,
                null,
                null,
                message,
                attempts,
                "WAITING".equals(status)
                    ? System.currentTimeMillis() + 3_000
                    : 0,
                result.completedAt(),
                result.log(),
                null,
                values,
                List.copyOf(children));
        }
    }

    private Slot executeStep(UpstreamWorkflowRunDo run,
        List<Binding> graph,
        Binding node,
        Map<String, Slot> nodes,
        Slot slot) throws Exception {
        Step step = node.step();
        String artifactId =
            node.draft() == null ? null : nodes.get(node.draft()).artifactId();
        if (artifactId == null &&
            node.source() != null &&
            !node.source().equals(step.id())) {
            artifactId = graph
                .stream()
                .filter(item ->
                        item.step().kind() == Kind.IMPORT_SPK &&
                        node.source().equals(item.source()))
                .map(item -> nodes.get(item.step().id()).artifactId())
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        }
        Step input = graph
            .stream()
            .map(Binding::step)
            .filter(item -> item.id().equals(node.source()))
            .findFirst()
            .orElse(null);
        return switch (step.kind()) {
            case RESOURCE -> acquireResource(run, step, nodes, slot);
            case ENVIRONMENT -> prepareEnvironment(run, step, nodes, slot);
            case IF -> slot.evaluated(evaluate(step.decision(), nodes));
            case GATE -> slot.waitForReview();
            case HTTP -> send(run, step, nodes, slot);
            case NOTIFY -> step.action() == null
                ? notify(run, step, nodes, slot)
                : send(run, step, nodes, slot);
            case
                RESOLVE_RELEASE,
                RELEASE_ARCHIVE,
                FETCH_ARCHIVE,
                PREPARE_SOURCE -> executeArchiveNode(run, step, nodes, slot);
            case READ_SOURCE_VALUE -> readSourceValue(run, step, nodes, slot);
            case PREPARE_NPM, PREPARE_UV -> prepareLockedDependencies(run,
                step,
                nodes,
                slot);
            case MERGE -> slot.result("SUCCEEDED",
                null,
                null,
                "匹配的分支已汇合。");
            case FOR_EACH, REPEAT, CALL -> invoke(run, step, nodes, slot);
            case DISCOVER_SPK -> {
                Map<String, JsonNode> inputs = resolveValues(step,
                    nodes,
                    null).inputs();
                String link = spkSources.discover(inputs.get("url").asText(),
                    inputs.get("suffix").asText());
                yield slot.invocation("SUCCEEDED",
                    "已定位 SPK 下载链接。",
                    List.of(),
                    Map.of("url", TextNode.valueOf(link)));
            }
            case DOWNLOAD_SPK -> {
                download(run,
                    node.source(),
                    selectAsset(candidate(run), step.value()));
                yield slot.result("SUCCEEDED", null, null, "已下载发行附件。");
            }
            case USE_SPK, FETCH_SPK, CATALOG_SPK -> acquireSpk(step,
                nodes,
                slot);
            case IMPORT_SPK -> {
                UpstreamCandidateDto candidate = candidate(run);
                UpstreamAssetDto asset = selectAsset(candidate, input.value());
                String id = imports
                    .storeDetectedAsset(run.getProjectId(),
                        candidate,
                        asset,
                        verifyDownload(run, node.source(), asset))
                    .getId();
                yield slot.result("SUCCEEDED", id, null, "已保存安装包草稿。");
            }
            case BUILD_SPK, BUILD_APPLICATION, PACKAGE_SPK, SCRIPT -> build(run,
                step,
                nodes,
                slot);
            case VERIFY_SPK -> {
                Path file = packageFile(run, input, artifactId);
                SpkInspector.PackageInfo info = SpkInspector.inspectForStorage(file);
                Checks expected =
                    step.settings() == null ? null : step.settings().checks();
                if (expected != null) {
                    if (expected.packageId() != null &&
                        !expected
                            .packageId()
                            .equals(info.fields().get("package"))) {
                        throw new UpstreamException(UpstreamErrorCode.WORKFLOW_PACKAGE_MISMATCH);
                    }
                    if (expected.sha256() != null) {
                        String actual =
                            artifactId == null
                                ? selectAsset(candidate(run), input.value())
                                      .digest()
                                      .substring(7)
                                : packages.find(artifactId, false).getSha256();
                        if (!expected.sha256().equalsIgnoreCase(actual)) {
                            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
                        }
                    }
                }
                String target = step.targetArchitecture();
                if (target == null && source(run).parentRunId() != null) target = iterationArchitecture(run);
                if (!Ds920Compatibility.matches(info.fields(),
                        step.value(),
                        target) ||
                    ("NATIVE_ONLY".equals(project(run.getProjectId()).deploymentPolicy()) &&
                        (SpkInspector.hasContainerConfiguration(file) ||
                            SpkInspector.hasContainerInfoDependency(new String(info.content(),
                                    StandardCharsets.UTF_8))))) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INCOMPATIBLE);
                }
                yield slot.result("SUCCEEDED",
                    artifactId,
                    null,
                    "安装包通过摘要和目标兼容性校验。");
            }
            case CHECK_PACKAGE -> {
                String actual = SpkInspector.inspectPackageInfo(packageFile(run, input, artifactId))
                    .fields()
                    .get("package");
                if (!step.value().equals(actual)) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_PACKAGE_MISMATCH);
                }
                yield slot.result("SUCCEEDED",
                    artifactId,
                    null,
                    "安装包标识匹配。");
            }
            case APPROVAL -> approval(run,
                step,
                artifactIds(nodes.get(node.draft())),
                slot);
            case PUBLISH -> publish(run,
                artifactIds(nodes.get(node.draft())),
                slot);
            case DETECT -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        };
    }

    @Override
    public ResourcePreview previewResource(String projectId, Step step) {
        UpstreamProjectDto project = project(projectId);
        if (step == null || step.kind() != Kind.RESOURCE || step.value() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        step = reusableResources.pin(step, step);
        try {
            Map<String, JsonNode> inputs =
                step.values() == null
                    ? Map.of()
                    : step
                          .values()
                          .inputs()
                          .stream()
                          .filter(input ->
                                  input.binding() == null &&
                                  input.literal() != null)
                          .collect(Collectors.toMap(ValueInput::name,
                                  ValueInput::literal));
            return switch (step.value()) {
                case "GIT" -> {
                    UpstreamCandidateDto source = projects.preview(project);
                    yield new ResourcePreview(source.ref(),
                        source.commitSha(),
                        null,
                        null,
                        project.repository());
                }
                case "PROJECT_RELEASE", "RELEASE", "WEBSITE_RELEASE" -> {
                    UpstreamCandidateDto release = "PROJECT_RELEASE".equals(step.value())
                        ? projects.preview(project)
                        : versions.releaseByTag(previewInput(inputs, "repository"),
                              previewInput(inputs, "tag"));
                    UpstreamAssetDto asset = selectResourceAsset(step,
                        release,
                        inputs);
                    yield new ResourcePreview(release.ref(),
                        release.commitSha(),
                        asset.name(),
                        asset.digest().substring(7),
                        asset.downloadUrl());
                }
                case "WEBSITE", "DIRECT", "ARCHIVE", "BINARY" -> {
                    String address = previewInput(inputs, "url");
                    if ("WEBSITE".equals(step.value())) address =
                        spkSources.discover(address,
                            previewInput(inputs, "suffix"));
                    yield new ResourcePreview(null,
                        null,
                        "BINARY".equals(step.value())
                            ? previewInput(inputs, "name")
                            : fileName(address),
                        previewInput(inputs, "sha256"),
                        address);
                }
                case "UPLOAD" -> {
                    SpkArtifactDto packageInfo = packages.find(previewInput(inputs, "artifactId"),
                        false);
                    yield new ResourcePreview(packageInfo.getVersion(),
                        null,
                        packageInfo.getPackageId(),
                        packageInfo.getSha256(),
                        null);
                }
                case "SOURCE_ARCHIVE" -> new ResourcePreview(null,
                    previewInput(inputs, "commit"),
                    null,
                    null,
                    previewInput(inputs, "repository"));
                case "STORED_ARCHIVE" -> new ResourcePreview(null, null, null,
                    dependencyArchives.describe(previewInput(inputs, "sha256")).sha256(), null);
                case "CATALOG" -> {
                    ExternalPackageDto entry = spkSources.previewCatalog(previewInput(inputs, "sourceId"),
                        previewInput(inputs, "sourceUrl"),
                        previewInput(inputs, "packageId"),
                        resourceTarget(inputs));
                    yield new ResourcePreview(entry.version(),
                        null,
                        fileName(entry.downloadUrl()),
                        null,
                        entry.downloadUrl());
                }
                default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
            };
        } catch (IOException | IllegalArgumentException failure) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
    }

    private String previewInput(Map<String, JsonNode> inputs, String name) {
        JsonNode value = inputs.get(name);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        return value.asText();
    }

    private String fileName(String address) {
        String path = URI.create(address).getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private Slot acquireResource(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) throws Exception {
        String mode = step.value();
        if ("LOCAL_APPLICATION".equals(mode)) {
            Map<String, JsonNode> parameters = source(run).parameters();
            JsonNode archive = parameters == null ? null : parameters.get("localApplication");
            JsonNode version = parameters == null ? null : parameters.get("localPackageVersion");
            if (!ValueType.ARCHIVE.accepts(archive) || !ValueType.STRING.accepts(version)) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LOCAL_APPLICATION_INPUT);
            }
            return slot.invocation("SUCCEEDED",
                "已固定本次上传的应用归档。",
                List.of(),
                Map.of("archive", archive, "version", version));
        }
        Map<String, JsonNode> inputs = resolveValues(step,
            nodes,
            null).inputs();
        if ("BINARY".equals(mode)) {
            BuildDependencyArchiveDto result = dependencyArchives.fetchBinary(inputs.get("url").asText(),
                inputs.get("sha256").asText(),
                inputs.get("name").asText());
            return slot.invocation("SUCCEEDED",
                "已核对原文件摘要并生成构建归档。",
                List.of(),
                Map.of("archive", mapper.valueToTree(result)));
        }
        if ("STORED_ARCHIVE".equals(mode)) {
            BuildDependencyArchiveDto result = dependencyArchives.describe(inputs.get("sha256").asText());
            return slot.invocation("SUCCEEDED", "已定位平台归档。", List.of(),
                Map.of("archive", mapper.valueToTree(result)));
        }
        if ("ARCHIVE".equals(mode) || "SOURCE_ARCHIVE".equals(mode)) {
            Kind type = "ARCHIVE".equals(mode)
                ? Kind.FETCH_ARCHIVE
                : Kind.PREPARE_SOURCE;
            BuildDependencyArchiveDto result = archiveFor(run, type, inputs);
            return slot.invocation("SUCCEEDED",
                "已固定资源归档。",
                List.of(),
                Map.of("archive", mapper.valueToTree(result)));
        }
        SpkArtifactDto artifact = switch (mode) {
            case "UPLOAD" -> {
                String id = inputs.get("artifactId").asText();
                packages.verifyFile(id);
                yield packages.find(id, false);
            }
            case "DIRECT" -> spkSources.fetch(inputs.get("url").asText(),
                inputs.get("sha256").asText());
            case "WEBSITE" -> spkSources.fetch(spkSources.discover(inputs.get("url").asText(),
                    inputs.get("suffix").asText()),
                inputs.get("sha256").asText());
            case "CATALOG" -> catalogArtifact(step, inputs);
            case
                "PROJECT_RELEASE",
                "RELEASE",
                "WEBSITE_RELEASE" -> releaseArtifact(run, step, inputs);
            default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        };
        return spkOutput(artifact, slot);
    }

    private SpkArtifactDto releaseArtifact(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, JsonNode> inputs) throws Exception {
        UpstreamCandidateDto release = "PROJECT_RELEASE".equals(step.value())
            ? candidate(run)
            : versions.releaseByTag(inputs.get("repository").asText(),
                  inputs.get("tag").asText());
        UpstreamAssetDto asset = selectResourceAsset(step,
            release,
            inputs);
        Path file = Files.createTempFile("workflow-release-", ".spk");
        try {
            imports.download(asset, file);
            if (!imports.matchesAsset(asset, file)) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
            }
            return imports.storeDetectedAsset(run.getProjectId(),
                release,
                asset,
                file);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private UpstreamAssetDto selectResourceAsset(Step step,
        UpstreamCandidateDto release,
        Map<String, JsonNode> inputs) throws IOException {
        String suffix = previewInput(inputs, "suffix");
        if ("WEBSITE_RELEASE".equals(step.value())) {
            suffix = fileName(spkSources.discover(previewInput(inputs, "url"),
                    suffix,
                    versionFromTag(release.ref())));
        }
        UpstreamAssetDto asset = selectAsset(release, suffix);
        if ("WEBSITE_RELEASE".equals(step.value()) && !asset.name().equals(suffix)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_LINK_SELECTION);
        }
        if (step.settings() != null && step.settings().resource() != null &&
            !("sha256:" + step.settings().resource().sha256()).equalsIgnoreCase(asset.digest())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        return asset;
    }

    private ExternalCatalogTargetDto resourceTarget(Map<String, JsonNode> inputs) {
        return new ExternalCatalogTargetDto(previewInput(inputs, "unique"),
            previewInput(inputs, "arch"),
            previewInput(inputs, "firmware"));
    }

    private SpkArtifactDto catalogArtifact(Step step,
        Map<String, JsonNode> inputs) throws Exception {
        return spkSources.fromCatalog(inputs.get("sourceId").asText(),
            inputs.get("sourceUrl").asText(),
            inputs.get("packageId").asText(),
            resourceTarget(inputs),
            step.settings() != null &&
                Boolean.TRUE.equals(step.settings().useCatalogDownloadToken()));
    }

    private Slot acquireSpk(Step step,
        Map<String, Slot> nodes,
        Slot slot) throws Exception {
        SpkArtifactDto artifact;
        if (step.kind() == Kind.USE_SPK) {
            packages.verifyFile(step.value());
            artifact = packages.find(step.value(), false);
        } else {
            Map<String, JsonNode> inputs = resolveValues(step,
                nodes,
                null).inputs();
            if (step.kind() == Kind.FETCH_SPK) {
                artifact = spkSources.fetch(inputs.get("url").asText(),
                    inputs.get("sha256").asText());
            } else {
                artifact = catalogArtifact(step, inputs);
            }
        }
        return spkOutput(artifact, slot);
    }

    private Slot spkOutput(SpkArtifactDto artifact, Slot slot) {
        Slot result = slot.result("SUCCEEDED",
            artifact.getId(),
            null,
            "已取得 SPK 版本。");
        return new Slot(result.state(),
            result.artifactId(),
            null,
            result.message(),
            result.attempts(),
            result.readyAt(),
            result.completedAt(),
            result.log(),
            null,
            Map.of("artifactId",
                TextNode.valueOf(artifact.getId()),
                "packageId",
                TextNode.valueOf(artifact.getPackageId()),
                "version",
                TextNode.valueOf(artifact.getVersion()),
                "sha256",
                TextNode.valueOf(artifact.getSha256())),
            null);
    }

    private record ReleaseReference(String repository,
        UpstreamCandidateDto candidate) {}

    private Map<String, JsonNode> detectionOutputs(SourceSnapshot source) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        UpstreamCandidateDto candidate = source.candidate();
        if (source.repository() != null) result.put("repository",
            TextNode.valueOf(source.repository()));
        if (candidate.ref() != null) result.put("ref",
            TextNode.valueOf(candidate.ref()));
        if (candidate.commitSha() != null) result.put("commit",
            TextNode.valueOf(candidate.commitSha()));
        if ("RELEASE".equals(candidate.source()) && source.repository() != null) {
            result.put("release",
                mapper.valueToTree(new ReleaseReference(source.repository(), candidate)));
        }
        return result;
    }

    private Slot executeArchiveNode(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = resolveValues(step,
            nodes,
            null).inputs();
        if (step.kind() == Kind.RESOLVE_RELEASE) {
            String repository = inputs.get("repository").asText();
            UpstreamCandidateDto candidate = versions.releaseByTag(repository,
                inputs.get("tag").asText());
            return slot.invocation("SUCCEEDED",
                "已固定发行版和附件清单。",
                List.of(),
                Map.of("release",
                    mapper.valueToTree(new ReleaseReference(repository, candidate))));
        }
        BuildDependencyArchiveDto archive = archiveFor(run,
            step.kind(),
            inputs);
        return slot.invocation("SUCCEEDED",
            step.kind() == Kind.PREPARE_SOURCE
                ? "已准备固定提交的源码归档，构建时核对 Git 树。"
                : "已校验依赖归档。",
            List.of(),
            Map.of("archive", mapper.valueToTree(archive)));
    }

    private BuildDependencyArchiveDto archiveFor(UpstreamWorkflowRunDo run,
        Kind kind,
        Map<String, JsonNode> inputs) {
        return switch (kind) {
            case RELEASE_ARCHIVE -> {
                ReleaseReference source = mapper.convertValue(inputs.get("release"),
                    ReleaseReference.class);
                yield imports.prepareSnapshotAsset(source.candidate(),
                    inputs.get("name").asText());
            }
            case PREPARE_SOURCE -> {
                if (source(run).credentialId() != null) {
                    throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
                }
                yield imports.prepareSourceArchive(inputs.get("repository").asText(),
                    inputs.get("commit").asText());
            }
            case FETCH_ARCHIVE -> dependencyArchives.fetch(inputs.get("url").asText(),
                inputs.get("sha256").asText());
            case PREPARE_NPM -> lockedDependencies.npm(sourceFile(run, inputs));
            case PREPARE_UV -> {
                String mode = inputs.get("sourceMode").asText();
                if (!List.of("wheels", "fallback").contains(mode)) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_VALUES_INVALID);
                }
                yield lockedDependencies.uv(sourceFile(run, inputs),
                    inputs.get("platform").asText(),
                    inputs.get("python").asText(),
                    "fallback".equals(mode));
            }
            default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        };
    }

    private Slot prepareEnvironment(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = resolveValues(step,
            nodes,
            null).inputs();
        Map<String, JsonNode> archives = new LinkedHashMap<>();
        for (Dependency item : step.settings().dependencies()) {
            Kind type = UpstreamWorkflowPorts.dependencyExecutor(item.kind());
            Map<String, JsonNode> row = new LinkedHashMap<>();
            UpstreamWorkflowPorts.contract(type)
                .inputs()
                .forEach(port ->
                    row.put(port.name(),
                        inputs.get(item.name() + "-" + port.name())));
            archives.put(item.name(),
                mapper.valueToTree(archiveFor(run, type, row)));
        }
        return slot.invocation("SUCCEEDED",
            "已准备 " + archives.size() + " 项环境依赖。",
            List.of(),
            archives);
    }

    private Slot readSourceValue(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = resolveValues(step,
            nodes,
            null).inputs();
        String value = UpstreamSourceValue.extract(mapper,
            sourceFile(run, inputs),
            inputs.get("format").asText(),
            inputs.get("selector").asText());
        return slot.invocation("SUCCEEDED",
            "已从固定提交读取字段。",
            List.of(),
            Map.of("text", TextNode.valueOf(value)));
    }

    private byte[] sourceFile(UpstreamWorkflowRunDo run,
        Map<String, JsonNode> inputs) {
        String repository = inputs.get("repository").asText();
        SourceSnapshot source = source(run);
        GitRepositoryAccessDto access =
            source.credentialId() != null &&
            repository.equals(source.repository())
                ? credentials.resolve(source.credentialId(), repository)
                : null;
        return git.sourceFile(repository,
            inputs.get("commit").asText(),
            inputs.get("path").asText(),
            access);
    }

    private Slot prepareLockedDependencies(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        Map<String, JsonNode> inputs = resolveValues(step,
            nodes,
            null).inputs();
        BuildDependencyArchiveDto archive = archiveFor(run,
            step.kind(),
            inputs);
        return slot.invocation("SUCCEEDED",
            "已按锁文件准备离线依赖。",
            List.of(),
            Map.of("archive", mapper.valueToTree(archive)));
    }

    private boolean evaluate(Decision condition, Map<String, Slot> nodes) {
        return compare(condition, nodes, true);
    }

    private boolean compare(Decision condition,
        Map<String, Slot> nodes,
        boolean required) {
        ValueBinding source = condition.source();
        JsonNode value = outputs(nodes.get(source.stepId())).get(source.output());
        JsonNode expected = condition.expected();
        if (value == null || value.getNodeType() != expected.getNodeType()) {
            if (!required) return false;
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_DECISION_INVALID);
        }
        if (value.isNumber()) {
            int order = value.decimalValue().compareTo(expected.decimalValue());
            return switch (condition.comparison()) {
                case EQ -> order == 0;
                case NE -> order != 0;
                case GT -> order > 0;
                case GE -> order >= 0;
                case LT -> order < 0;
                case LE -> order <= 0;
                case CONTAINS -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_DECISION_INVALID);
            };
        }
        return switch (condition.comparison()) {
            case EQ -> value.equals(expected);
            case NE -> !value.equals(expected);
            case CONTAINS -> value.textValue().contains(expected.textValue());
            default -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_DECISION_INVALID);
        };
    }

    private Slot notify(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        ObjectNode deliveries = mapper.createObjectNode();
        if (slot.outputs() != null &&
            slot.outputs().get("body") instanceof ObjectNode old) {
            deliveries.setAll(old);
        }
        List<Slot> inputs = step
            .after()
            .stream()
            .filter(id -> matches(step, id, nodes))
            .map(nodes::get)
            .toList();
        String artifact = inputs
            .stream()
            .map(Slot::artifactId)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse("");
        String state = inputs
            .stream()
            .map(Slot::state)
            .distinct()
            .collect(Collectors.joining(","));
        Step approval = readSteps(run.getStepsJson())
            .stream()
            .filter(before ->
                    step.conditions().get(before.id()) ==
                    Outcome.WAITING_APPROVAL)
            .findFirst()
            .orElse(null);
        String approver =
            approval == null ||
            approval.settings() == null ||
            approval.settings().approval() == null
                ? null
                : approval.settings().approval().approver();
        ObjectNode event = notificationEvent(run,
            approval == null ? step : approval,
            artifact,
            approval == null ? state : "WAITING_APPROVAL",
            inputs
                .stream()
                .map(Slot::message)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null),
            approver);
        if (approval != null) event.put("state", state);
        Code firstFailure = null;
        List<Notification> items = step.settings().notifications();
        for (int index = 0; index < items.size(); index++) {
            Notification item = items.get(index);
            String resultKey = Integer.toString(index);
            if (deliveries.path(resultKey).asBoolean(false)) continue;
            Code result;
            try {
                result = notifications.sendWithResult(item,
                    event,
                    runId(run.getId(), step.id() + "/" + index));
            } catch (RuntimeException failure) {
                result = Code.DELIVERY_FAILED;
            }
            boolean sent = result == Code.ACCEPTED;
            deliveries.put(resultKey, sent);
            if (!sent && firstFailure == null) firstFailure = result;
        }
        boolean accepted = firstFailure == null;
        return slot.invocation(accepted ? "SUCCEEDED" : "FAILED",
            accepted
                ? "通知渠道已受理消息。"
                : "通知发送失败。" + firstFailure.getMessage(),
            List.of(),
            Map.of("status",
                IntNode.valueOf(accepted ? 200 : 502),
                "body",
                deliveries));
    }

    private ObjectNode notificationEvent(UpstreamWorkflowRunDo run,
        Step step,
        String artifact,
        String state,
        String message,
        String approver) {
        SourceSnapshot snapshot = source(run);
        EntrySnapshot entry = snapshot.entry();
        boolean approval = "WAITING_APPROVAL".equals(state);
        String url =
            (publicBase == null || publicBase.isBlank()
                ? ""
                : publicBase.replaceFirst("/$", "")) +
            "/?project=" +
            run.getProjectId() +
            "&run=" +
            run.getId() +
            "&node=" +
            step.id() +
            (approval && approver != null && !approver.isBlank()
                ? "&approval=1"
                : "") +
            "#admin";
        String status = switch (state) {
            case "WAITING_APPROVAL" -> "待人工审批";
            case "FAILED" -> "执行失败";
            case "SUCCEEDED" -> "执行成功";
            default -> state;
        };
        return mapper
            .createObjectNode()
            .put("project", project(run.getProjectId()).name())
            .put("runId", run.getId())
            .put("version", snapshot.candidate().ref())
            .put("artifact", artifact)
            .put("node",
                step.name() == null || step.name().isBlank()
                    ? step.kind().name()
                    : step.name())
            .put("state", state)
            .put("eventType", state)
            .put("status", status)
            .put("url", url)
            .put("message", message)
            .put("approver", approver)
            .put("entry", entry == null ? null : entry.name())
            .put("trigger", entry == null ? null : entry.trigger())
            .put("time", Instant.now().toString());
    }

    private Slot send(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        UpstreamWorkflowActionDto action = step.action();
        JsonNode body = action.body();
        if (action.input() != null) {
            body = outputs(nodes.get(action.input().stepId())).get(action.input().output());
            if (body == null) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_HTTP_INVALID);
        }
        Response response = http.send(action,
            body,
            runId(run.getId(), step.id()));
        boolean accepted = response.status() >= 200 && response.status() < 300;
        return slot.invocation(accepted ? "SUCCEEDED" : "FAILED",
            (accepted ? "外部服务已响应" : "外部服务返回错误") +
                " · HTTP " +
                response.status(),
            List.of(),
            response.outputs());
    }

    private Slot invoke(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        FlowCall call = step.call();
        JsonNode argument =
            call.input() == null
                ? call.argument()
                : outputs(nodes.get(call.input().stepId())).get(call.input().output());
        if (argument == null) argument = NullNode.instance;
        boolean each = step.kind() == Kind.FOR_EACH;
        if (each && (!argument.isArray() || argument.size() > MAX_ITERATIONS)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ITERATION_LIMIT);
        }
        int count = each ? argument.size() : call.times();
        List<String> prior =
            slot.children() == null ? List.of() : slot.children();
        List<String> ids = new ArrayList<>(prior);
        List<String> attempt = new ArrayList<>(count);
        Set<String> candidates = new LinkedHashSet<>(prior);
        for (int index = 0; index < count; index++) {
            String id = runId(run.getId(),
                step.id() + "/" + slot.attempts() + "/" + index);
            attempt.add(id);
            candidates.add(id);
        }
        Map<String, UpstreamWorkflowRunDo> existing = new LinkedHashMap<>();
        if (!candidates.isEmpty()) {
            for (UpstreamWorkflowRunDo child : runs.selectByIds(candidates))
                existing.put(child.getId(), child);
        }
        List<JsonNode> results = new ArrayList<>();
        List<Integer> missing = new ArrayList<>();
        int pending = 0;
        boolean failed = false;
        for (int index = 0; index < count; index++) {
            String id = attempt.get(index);
            UpstreamWorkflowRunDo child = existing.get(id);
            UpstreamWorkflowRunDo earlier =
                index < prior.size() ? existing.get(prior.get(index)) : null;
            if (child == null &&
                earlier != null &&
                !"FAILED".equals(earlier.getState())) {
                child = earlier;
            }
            if (child == null) {
                missing.add(index);
                continue;
            }
            rememberChild(ids, index, child.getId());
            switch (child.getState()) {
                case "SUCCEEDED" -> results.add(childOutput(child, call));
                case "FAILED" -> failed = true;
                default -> pending++;
            }
        }
        if (failed) {
            return slot.invocation(pending > 0 ? "WAITING" : "FAILED",
                "有子流水线执行失败。",
                ids,
                null);
        }
        boolean stop =
            call.untilTrue() &&
            !results.isEmpty() &&
            results.getLast().asBoolean(false);
        if (results.size() == count || stop) {
            if (call.projectId() == null && call.untilTrue() && !stop) {
                return slot.invocation("FAILED",
                    "循环达到次数上限，结束条件仍未满足。",
                    ids,
                    Map.of("results", mapper.valueToTree(results)));
            }
            JsonNode output =
                step.kind() == Kind.CALL
                    ? results.getFirst()
                    : mapper.valueToTree(results);
            if (write(output).getBytes(StandardCharsets.UTF_8).length >
                64 * 1024) {
                return slot.invocation("FAILED",
                    UpstreamErrorCode.WORKFLOW_ITERATION_LIMIT.getMessage(),
                    ids,
                    null);
            }
            Map<String, JsonNode> values = new LinkedHashMap<>();
            values.put(step.kind() == Kind.CALL ? "result" : "results", output);
            Step verifier = step.loopVerification();
            if (verifier != null) {
                Set<String> artifacts = new LinkedHashSet<>();
                for (String id : ids) {
                    UpstreamWorkflowRunDo child = existing.get(id);
                    List<Binding> graph = UpstreamWorkflowGraph.resolve(readSteps(child.getStepsJson()));
                    Slot checked = nodes(child, graph).get(verifier.id());
                    if (!checked.succeeded() ||
                        checked.artifactId() == null ||
                        !artifacts.add(checked.artifactId())) {
                        throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INCOMPATIBLE);
                    }
                }
                if (artifacts.size() != count || artifacts.isEmpty()) throw invalidCall();
                values.put("artifactIds", mapper.valueToTree(artifacts));
                values.put("artifactId",
                    TextNode.valueOf(artifacts.iterator().next()));
            }
            return slot.invocation("SUCCEEDED",
                "已完成 " + results.size() + " 次子流水线运行。",
                ids,
                values);
        }
        int limit = Math.min(missing.size(), call.concurrency() - pending);
        for (int offset = 0; offset < limit; offset++) {
            int index = missing.get(offset);
            Map<String, JsonNode> parameters = new LinkedHashMap<>();
            parameters.put("input", each ? argument.get(index) : argument);
            parameters.put("item",
                each ? argument.get(index) : NullNode.instance);
            parameters.put("index", IntNode.valueOf(index));
            parameters.put("count", IntNode.valueOf(count));
            parameters.put("previous",
                !each && !results.isEmpty()
                    ? results.getLast()
                    : NullNode.instance);
            String id = attempt.get(index);
            enqueueChild(run, call, id, parameters);
            rememberChild(ids, index, id);
        }
        return slot.invocation("WAITING",
            "已完成 " + results.size() + " / " + count + " 次。",
            ids,
            null);
    }

    private void rememberChild(List<String> ids, int index, String id) {
        if (index == ids.size()) ids.add(id);
        else ids.set(index, id);
    }

    private void enqueueChild(UpstreamWorkflowRunDo parent,
        FlowCall call,
        String id,
        Map<String, JsonNode> parameters) {
        UpstreamWorkflowRunDo child = new UpstreamWorkflowRunDo();
        child.setId(id);
        child.setProjectId(parent.getProjectId());
        child.setRevision(call.revision());
        child.setStepsJson(write(call.steps()));
        SourceSnapshot parentSource = source(parent);
        boolean inline = call.projectId() == null;
        child.setCandidateJson(write(new SourceSnapshot(inline
                        ? parentSource.candidate()
                        : UpstreamCandidateDto.workspace(),
                    inline ? parentSource.repository() : "",
                    inline ? parentSource.credentialId() : null,
                    parameters,
                    parent.getId(),
                    null,
                    null)));
        child.setState("QUEUED");
        child.setCreatedAt(System.currentTimeMillis());
        child.setAvailableAt(child.getCreatedAt());
        if (runs.enqueue(child) == 0 && runs.selectById(id) == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
        }
    }

    private JsonNode childOutput(UpstreamWorkflowRunDo child, FlowCall call) {
        if (call.output() == null) return NullNode.instance;
        List<Binding> graph = UpstreamWorkflowGraph.resolve(readSteps(child.getStepsJson()));
        Slot exporter = nodes(child, graph).get(call.output().stepId());
        return outputs(exporter).getOrDefault(call.output().output(),
            NullNode.instance);
    }

    private Map<String, JsonNode> outputs(Slot slot) {
        if (slot.outputs() != null) return slot.outputs();
        return slot.buildId() == null
            ? Map.of()
            : mapper.convertValue(scriptValues.outputs(slot.buildId()),
                  new TypeReference<Map<String, JsonNode>>() {});
    }

    private Path packageFile(UpstreamWorkflowRunDo run,
        Step input,
        String artifactId) throws IOException {
        if (artifactId != null) {
            return packages.verifyFile(artifactId).file();
        }
        return verifyDownload(run,
            input.id(),
            selectAsset(candidate(run), input.value()));
    }

    private Path stagedFile(UpstreamWorkflowRunDo run, String sourceId) {
        Path staging = Path.of(storage).resolve("workflow-staging");
        Path legacy = staging.resolve(run.getId() + ".spk");
        return Files.exists(legacy)
            ? legacy
            : staging.resolve(run.getId() + "-" + sourceId + ".spk");
    }

    private void download(UpstreamWorkflowRunDo run,
        String sourceId,
        UpstreamAssetDto asset) throws IOException {
        Path staged = stagedFile(run, sourceId);
        Files.createDirectories(staged.getParent());
        if (Files.getFileStore(staged.getParent()).getUsableSpace() / 3 <
            asset.size()) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_UNAVAILABLE);
        }
        Path partial = Files.createTempFile(staged.getParent(),
            run.getId(),
            ".part");
        try {
            imports.download(asset, partial);
            Files.move(partial,
                staged,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private Path verifyDownload(UpstreamWorkflowRunDo run,
        String sourceId,
        UpstreamAssetDto asset) throws IOException {
        Path staged = stagedFile(run, sourceId);
        if (!Files.exists(staged) || !imports.matchesAsset(asset, staged)) {
            Files.deleteIfExists(staged);
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_ASSET_INTEGRITY);
        }
        return staged;
    }

    private UpstreamAssetDto selectAsset(UpstreamCandidateDto candidate,
        String suffix) {
        List<UpstreamAssetDto> choices = candidate
            .assets()
            .stream()
            .filter(asset -> {
                String name = asset.name().toLowerCase(Locale.ROOT);
                return (name.endsWith(".spk") &&
                    name.endsWith(suffix.toLowerCase(Locale.ROOT)));
            })
            .toList();
        if (choices.size() != 1 ||
            choices.getFirst().digest() == null ||
            !choices.getFirst().digest().matches("sha256:[a-fA-F0-9]{64}")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ASSET_AMBIGUOUS);
        }
        return choices.getFirst();
    }

    private String iterationArchitecture(UpstreamWorkflowRunDo run) {
        Map<String, JsonNode> parameters = source(run).parameters();
        JsonNode item = parameters == null ? null : parameters.get("item");
        if (item == null ||
            !item.isTextual() ||
            !validArchitecture(item.asText())) {
            throw invalidCall();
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
            .orElseThrow(this::invalidCall);
    }

    private Slot build(UpstreamWorkflowRunDo run,
        Step step,
        Map<String, Slot> nodes,
        Slot slot) {
        boolean script = step.kind() == Kind.SCRIPT;
        SourceSnapshot source = source(run);
        UpstreamCheckDto checked =
            source.repository() == null
                ? projects.latestCheck(run.getProjectId())
                : new UpstreamCheckDto(source.candidate(),
                      null,
                      null,
                      source.repository(),
                      source.credentialId());
        if (slot.buildId() == null &&
            (checked == null ||
                !source
                    .candidate()
                    .commitSha()
                    .equals(checked.candidate().commitSha()))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
        }
        BuildTaskDto task =
            slot.buildId() == null
                ? transactions.execute(status -> {
                      if (runs.cancellation(run.getId()) != null) {
                          throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
                      }
                      BuildTaskDto queued = builds.enqueueWorkflow(run.getProjectId(),
                          checked,
                          script ? null : iterationRecipe(run, step),
                          workflowPackageVersion(source, step),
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
                          script
                              ? resolveValues(step, nodes, source.parameters())
                              : null,
                          buildArchives(step, nodes));
                      if ("CANCELLING".equals(queued.state())) return queued;
                      Map<String, Slot> snapshot = new LinkedHashMap<>(nodes);
                      snapshot.put(step.id(),
                          slot
                              .result("WAITING",
                                  null,
                                  queued.id(),
                                  "等待构建任务完成。")
                              .withIncoming(slot.incoming()));
                      runs.saveRuntime(run.getId(), write(snapshot));
                      return queued;
                  })
                : builds.progress(slot.buildId()).task();
        if (slot.buildId() == null && "CANCELLING".equals(task.state())) {
            return slot.result("WAITING",
                null,
                null,
                "等待上次构建退出后重新入队。");
        }
        return switch (task.state()) {
            case "SUCCEEDED" -> {
                if (step.kind() == Kind.BUILD_APPLICATION) {
                    Slot success = slot.result("SUCCEEDED",
                        null,
                        task.id(),
                        "已生成应用归档。");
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
                yield slot.result("SUCCEEDED",
                    task.artifactId(),
                    task.id(),
                    script ? "脚本执行成功。" : "已生成 SPK 草稿。");
            }
            case "FAILED", "CANCELLED", "TIMED_OUT" -> slot.result("FAILED",
                null,
                task.id(),
                "构建任务未成功，请查看构建日志。");
            case "OUTPUT_DELETED" -> slot.result("FAILED",
                null,
                task.id(),
                "构建产物已删除，可重新构建。");
            default -> slot.result("WAITING",
                null,
                task.id(),
                "等待构建任务完成。");
        };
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

    private String workflowPackageVersion(SourceSnapshot source, Step step) {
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

    private BuildScriptValuesDto resolveValues(Step step,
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
                        outputs(nodes.get(id)))
                    .get(binding.output());
            }
            if (!input.type().accepts(value)) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_VALUES_INVALID);
            }
            inputs.put(input.name(), value);
        }
        return new BuildScriptValuesDto(inputs, step.values().outputs());
    }

    private boolean taggedSource(String source) {
        return List.of("RELEASE", "TAG", "LATEST_TAG").contains(source);
    }

    private String versionFromTag(String tag) {
        Matcher matcher = TAG_VERSION.matcher(tag);
        if (!matcher.find() || matcher.group(1).length() > 64) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_TAG_VERSION);
        }
        return matcher.group(1);
    }

    private List<String> artifactIds(Slot source) {
        if (source == null) return List.of();
        JsonNode group =
            source.outputs() == null
                ? null
                : source.outputs().get("artifactIds");
        if (group instanceof ArrayNode array) {
            List<String> ids = new ArrayList<>();
            for (JsonNode value : array) ids.add(value.asText());
            return List.copyOf(ids);
        }
        return source.artifactId() == null
            ? List.of()
            : List.of(source.artifactId());
    }

    private Slot withArtifacts(Slot slot, List<String> artifacts) {
        if (artifacts.size() <= 1) return slot;
        Map<String, JsonNode> outputs = new LinkedHashMap<>(slot.outputs() == null ? Map.of() : slot.outputs());
        outputs.put("artifactIds", mapper.valueToTree(artifacts));
        return new Slot(slot.state(),
            artifacts.getFirst(),
            slot.buildId(),
            slot.message(),
            slot.attempts(),
            slot.readyAt(),
            slot.completedAt(),
            slot.log(),
            slot.decision(),
            outputs,
            slot.children());
    }

    private Slot approval(UpstreamWorkflowRunDo run,
        Step step,
        List<String> artifacts,
        Slot slot) {
        if (step.workflowApproval()) return slot.waitForReview();
        if (artifacts.isEmpty()) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        Slot review = withArtifacts(slot.waitForReview(artifacts.getFirst(),
                "等待该安装包通过发布审批。",
                System.currentTimeMillis() + Duration.ofSeconds(20).toMillis()),
            artifacts);
        Approval config =
            step.settings() == null ? null : step.settings().approval();
        if (config != null &&
            config.mode() == Approval.Mode.MANUAL &&
            config.approver() != null &&
            !config.approver().isBlank()) return review;
        List<SpkArtifactDto> records = artifacts
            .stream()
            .map(id -> packages.find(id, false))
            .toList();
        if ((config == null ||
                config.approver() == null ||
                config.approver().isBlank()) &&
            records
                .stream()
                .allMatch(item ->
                    List.of("APPROVED", "PUBLISHED").contains(item.getState()))) {
            return review.review(new ApprovalDecision(true, "安装包审批记录已存在。"),
                "发布审批");
        }
        if (config == null ||
            config.mode() == Approval.Mode.MANUAL ||
            "WAITING".equals(slot.state())) {
            return review;
        }
        List<String> decisions = new ArrayList<>();
        String actor =
            config.mode() == Approval.Mode.AUTO
                ? "workflow:rules"
                : "workflow:" + config.provider() + "/" + config.model();
        for (SpkArtifactDto artifact : records) {
            ApprovalDecision outcome = approvalRules.decide(run.getProjectId(),
                config,
                artifact);
            if (outcome == null) {
                return withArtifacts(slot.waitForReview(artifacts.getFirst(),
                        "需要人工审批，请核对产物和验证证据。",
                        System.currentTimeMillis() +
                            Duration.ofSeconds(20).toMillis()),
                    artifacts);
            }
            if (!outcome.approved()) return review.review(outcome, actor);
            decisions.add(artifact.getArch() + " · " + outcome.note());
        }
        approveArtifacts(artifacts, actor);
        String evidence = String.join("\n", decisions);
        return review.review(new ApprovalDecision(true,
                evidence.substring(0, Math.min(1500, evidence.length()))),
            actor);
    }

    private void approveArtifacts(List<String> artifacts, String actor) {
        transactions.executeWithoutResult(status -> {
            for (String id : artifacts) {
                if (!"PUBLISHED".equals(packages.find(id, false).getState())) packages.state(id, "APPROVED", actor);
            }
        });
    }

    private Slot publish(UpstreamWorkflowRunDo run,
        List<String> artifacts,
        Slot slot) {
        if (artifacts.isEmpty()) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        if (artifacts
                .stream()
                .allMatch(id ->
                    "PUBLISHED".equals(packages.find(id, false).getState()))) {
            return withArtifacts(slot.result("SUCCEEDED",
                    artifacts.getFirst(),
                    null,
                    "安装包已发布。"),
                artifacts);
        }
        if (artifacts
                .stream()
                .anyMatch(id ->
                        !List.of("APPROVED", "PUBLISHED").contains(packages.find(id, false).getState()))) {
            return withArtifacts(slot.result("WAITING",
                    artifacts.getFirst(),
                    null,
                    "等待该安装包重新通过审批。"),
                artifacts);
        }
        boolean published = Boolean.TRUE.equals(transactions.execute(status -> {
                if (runs.cancellation(run.getId()) != null) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CANCEL_CONFLICT);
                }
                for (String id : artifacts) {
                    if (!packages.publishReviewed(packages.verifyFile(id),
                            "upstream-workflow")) {
                        status.setRollbackOnly();
                        return false;
                    }
                }
                return true;
            }));
        return withArtifacts(slot.result(published ? "SUCCEEDED" : "WAITING",
                artifacts.getFirst(),
                null,
                published
                    ? "安装包已发布。"
                    : "等待发布条件满足，请检查供源暂停状态和已发布版本。"),
            artifacts);
    }

    private UpstreamProjectDto project(String id) {
        return projects
            .list()
            .stream()
            .filter(item -> id.equals(item.id()))
            .findFirst()
            .orElseThrow(() ->
                new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NOT_FOUND));
    }

    private Run toRun(UpstreamWorkflowRunDo run) {
        List<Step> steps = readSteps(run.getStepsJson());
        List<Binding> graph = UpstreamWorkflowGraph.resolve(steps);
        Map<String, Slot> nodes = nodes(run, graph);
        UpstreamWorkflowRunDo detail = Objects.requireNonNullElse(runs.withTiming(run.getId()),
            run);
        return new Run(run.getId(),
            run.getRevision(),
            steps,
            candidate(run).ref(),
            runStatus(detail),
            run.getNextStep(),
            run.getArtifactId(),
            run.getBuildId(),
            run.getMessage(),
            run.getCreatedAt(),
            nodes
                .entrySet()
                .stream()
                .map(entry -> {
                    Slot node = entry.getValue();
                    String state =
                        "RUNNING".equals(run.getState()) &&
                        !node.terminal() &&
                        run.getNextStep() < steps.size() &&
                        steps.get(run.getNextStep()).id().equals(entry.getKey())
                            ? "RUNNING"
                            : node.state();
                    return new NodeRun(entry.getKey(),
                        state,
                        node.artifactId(),
                        node.buildId(),
                        node.message(),
                        node.attempts(),
                        node.completedAt(),
                        node.log(),
                        node.children(),
                        node.outputs(),
                        node.incoming());
                })
                .toList(),
            source(run).entry() == null ? null : source(run).entry().name(),
            source(run).parentRunId(),
            timing(detail));
    }

    private record EntrySnapshot(String name,
        List<String> roots,
        String id,
        String trigger) {}

    private record SourceSnapshot(UpstreamCandidateDto candidate,
        String repository,
        String credentialId,
        Map<String, JsonNode> parameters,
        String parentRunId,
        EntrySnapshot entry,
        List<Notification> failureNotifications) {}

    private UpstreamCandidateDto candidate(UpstreamWorkflowRunDo run) {
        return source(run).candidate();
    }

    private SourceSnapshot source(UpstreamWorkflowRunDo run) {
        JsonNode json = read(run.getCandidateJson(),
            new TypeReference<JsonNode>() {});
        if (!json.has("candidate")) {
            return new SourceSnapshot(mapper.convertValue(json, UpstreamCandidateDto.class),
                null,
                null,
                null,
                null,
                null,
                null);
        }
        return mapper.convertValue(json, SourceSnapshot.class);
    }

    private List<Step> readSteps(String json) {
        return UpstreamWorkflowGraph.withDependencies(read(json, new TypeReference<List<Step>>() {}));
    }

    private String write(Object input) {
        try {
            return mapper.writeValueAsString(input);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法序列化更新流程", failure);
        }
    }

    private <T> T read(String json, TypeReference<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法读取更新流程", failure);
        }
    }
}
