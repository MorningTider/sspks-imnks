package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.Ds920Compatibility;
import com.morningtider.spk.artifact.support.SpkInspector;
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
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.upstream.component.UpstreamSourceValue;
import com.morningtider.spk.upstream.component.UpstreamWorkflowCalendar;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp.Response;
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
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ApprovalDecision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ChildRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Decision;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FlowCall;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.NodeRun;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Outcome;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueBinding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto.Mode;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowEntryDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowRunDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowScheduleDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowEntryMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamAssetImportService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.io.IOException;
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
    private ObjectMapper mapper;

    @Resource
    private TransactionTemplate transactions;

    @Value("${platform.storage}")
    private String storage;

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
        List<Step> steps;
        if (releaseAsset) {
            steps = UpstreamWorkflowGraph.withDependencies(List.of(new Step(Kind.DETECT, ""),
                    new Step(Kind.DOWNLOAD_SPK, ""),
                    new Step(Kind.VERIFY_SPK,
                        Ds920Compatibility.ACCEPTANCE_FIRMWARE),
                    new Step(Kind.IMPORT_SPK, ""),
                    new Step(Kind.APPROVAL, "")));
        } else {
            steps = new ArrayList<>(UpstreamWorkflowGraph.withDependencies(List.of(new Step(Kind.DETECT, ""),
                        new Step(Kind.BUILD_APPLICATION, ""),
                        new Step(Kind.PACKAGE_SPK,
                            "",
                            taggedSource(project.source())),
                        new Step(Kind.VERIFY_SPK,
                            Ds920Compatibility.ACCEPTANCE_FIRMWARE),
                        new Step(Kind.APPROVAL, ""))));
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
                    null));
        }
        return new UpstreamWorkflowDto(false, null, steps, interval);
    }

    @Override
    @Transactional
    public UpstreamWorkflowDto save(String projectId,
        UpstreamWorkflowDto draft) {
        UpstreamWorkflowDo existing = workflows.selectById(projectId);
        List<Step> steps = prepareDraft(project(projectId), draft, existing);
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
            call.projectId() == null ||
            call.projectId().equals(projectId)) {
            if (!step.kind().invokesWorkflow() && call == null) return null;
            throw invalidCall();
        }
        FlowCall previous = prior == null ? null : prior.call();
        String revision;
        List<Step> children;
        if (previous != null &&
            previous.projectId().equals(call.projectId()) &&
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
            children.stream().anyMatch(child -> !child.kind().generic())) {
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

    private void validate(UpstreamProjectDto project, List<Step> steps) {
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
            .filter(step -> step.kind() == Kind.DETECT)
            .map(Step::id)
            .findFirst()
            .orElse(null);
        for (Binding node : UpstreamWorkflowGraph.resolve(steps)) {
            Step step = node.step();
            String value = step.value();
            if (step.kind().callsService()) {
                http.validate(step.action(), step.kind() == Kind.NOTIFY);
            }
            if (step.kind() == Kind.SCRIPT && step.script() != null) {
                step.script().validate();
                syntax.requireValid(step.script().runtime(),
                    step.script().command());
            }
            boolean valid = switch (step.kind()) {
                case DOWNLOAD_SPK -> "RELEASE".equals(project.source()) &&
                    (value.isEmpty() ||
                        value.matches("[A-Za-z0-9._+-]{1,180}"));
                case USE_SPK -> value.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
                case FETCH_SPK, CATALOG_SPK -> "CONFIRMED".equals(value);
                case BUILD_SPK, BUILD_APPLICATION -> (!Boolean.TRUE.equals(step.versionFromTag()) ||
                    taggedSource(project.source())) &&
                    pipelines
                        .list(project.id())
                        .stream()
                        .anyMatch(revision ->
                                revision.id().equals(value) &&
                                revision.approvedBy() != null &&
                                !"package".equals(revision.template()) &&
                                (step.kind() == Kind.BUILD_APPLICATION
                                    ? revision.schemaVersion() >=
                                      BuildPipelineDto.STEP_SCHEMA_VERSION
                                    : !revision.packageInfo().isBlank() &&
                                      (!workspace ||
                                          revision.schemaVersion() >= 4)) &&
                                archiveInputsMatch(step, revision.stages())) &&
                    (workspace
                        ? step.values() == null ||
                          step
                              .values()
                              .inputs()
                              .stream()
                              .noneMatch(input ->
                                  BuildClaimDto.SOURCE_ARCHIVE_INPUT.equals(input.name()))
                        : detectionId != null &&
                          node.ancestors().contains(detectionId));
                case PACKAGE_SPK -> (!Boolean.TRUE.equals(step.versionFromTag()) ||
                    taggedSource(project.source())) &&
                    pipelines
                        .list(project.id())
                        .stream()
                        .anyMatch(revision ->
                                revision.id().equals(value) &&
                                revision.approvedBy() != null &&
                                !revision.packageInfo().isBlank());
                case VERIFY_SPK -> (value.isEmpty() ||
                    value.matches("7[.][0-9]{1,3}-[0-9]{1,10}")) &&
                    (step.targetArchitecture() == null ||
                        List.of("geminilake", "x86_64", "armv8").contains(step.targetArchitecture()));
                case SCRIPT -> step.script() != null && value.isEmpty();
                case GATE -> value.length() <= 500;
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

    @Override
    public UpstreamWorkflowDto previewDraft(String projectId,
        UpstreamWorkflowDto draft) {
        List<Step> steps = prepareDraft(project(projectId),
            draft,
            workflows.selectById(projectId));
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
                    step.action()))
            .toList();
        steps = UpstreamWorkflowGraph.compile(steps);
        validate(project, steps);
        if (nestedInvocationCount(steps, projectId, 0) > MAX_CHILD_RUNS) throw invalidCall();
        return steps;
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
            enqueue(workflow, check, scheduledId);
        }
        return true;
    }

    @Override
    @Transactional
    public void dispatchWorkspaceSchedules(long now) {
        for (String id : workflows.dueWorkspaceSchedules(now)) {
            if (workflows.claimWorkspaceSchedule(id, now) == 1) {
                enqueueWorkspaceSchedule(id, now);
            }
        }
    }

    @Override
    public void dispatchCalendarSchedules(long now) {
        dispatchEntries(now);
        List<UpstreamWorkflowScheduleDo> due = calendars.due(now);
        if (due.isEmpty()) {
            return;
        }
        Map<String, String> sources = new LinkedHashMap<>();
        for (UpstreamProjectDto project : projects.list()) {
            sources.put(project.id(), project.source());
        }
        for (UpstreamWorkflowScheduleDo schedule : due) {
            String id = schedule.getProjectId();
            try {
                long next = UpstreamWorkflowCalendar.next(calendarRule(schedule),
                    now);
                if (UpstreamCandidateDto.WORKSPACE.equals(sources.get(id))) {
                    transactions.executeWithoutResult(status -> {
                        if (calendars.advance(schedule, next) == 1) {
                            enqueueWorkspaceSchedule(id,
                                schedule.getNextCheckAt());
                        }
                    });
                } else if (sources.containsKey(id) &&
                    calendars.advance(schedule, next) == 1) {
                    enqueueScheduled(id, projects.check(id));
                }
            } catch (RuntimeException failure) {
                log.warn("项目 {} 日历调度失败（{}）",
                    id,
                    failure.getClass().getSimpleName());
            }
        }
    }

    private void dispatchEntries(long now) {
        for (UpstreamWorkflowEntryDo row : entries.due(now)) {
            try {
                UpstreamWorkflowEntryDto entry = entryView(row);
                long next = UpstreamWorkflowCalendar.next(entry.calendar(),
                    now);
                String id = row.getProjectId();
                if (UpstreamCandidateDto.WORKSPACE.equals(project(id).source())) {
                    transactions.executeWithoutResult(status -> {
                        if (entries.advance(row, next, now) != 1) return;
                        UpstreamWorkflowDo workflow = workflows.selectById(id);
                        UpstreamCheckDto check = new UpstreamCheckDto(UpstreamCandidateDto.workspace(),
                            "UNCHANGED",
                            Instant.ofEpochMilli(now).toString(),
                            "",
                            null);
                        enqueue(workflow,
                            check,
                            runId(id,
                                "cron:" + entry.id() + ":" + row.getNextAt()),
                            entry);
                    });
                } else if (entries.advance(row, next, now) == 1) {
                    UpstreamWorkflowDo workflow = workflows.selectById(id);
                    UpstreamCheckDto check = projects.check(id);
                    if (check.candidate().commitSha() == null) continue;
                    String execution = entry.newVersionOnly()
                        ? null
                        : runId(id,
                              "cron:" + entry.id() + ":" + row.getNextAt());
                    enqueue(workflow, check, execution, entry);
                }
            } catch (RuntimeException failure) {
                log.warn("项目 {} 触发节点 {} 调度失败（{}）",
                    row.getProjectId(),
                    row.getId(),
                    failure.getClass().getSimpleName());
            }
        }
    }

    private void enqueueWorkspaceSchedule(String id, long time) {
        UpstreamWorkflowDo workflow = workflows.selectById(id);
        UpstreamCheckDto check = new UpstreamCheckDto(UpstreamCandidateDto.workspace(),
            "UNCHANGED",
            Instant.ofEpochMilli(time).toString(),
            "",
            null);
        enqueue(workflow, check, runId(id, "schedule:" + time));
    }

    @Override
    public Run start(String projectId) {
        return startForEvent(projectId, UUID.randomUUID().toString());
    }

    @Override
    public Run startForEvent(String projectId, String event) {
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        boolean scriptsOnly = readSteps(workflow.getStepsJson())
            .stream()
            .allMatch(step -> step.kind().generic() || step.kind() == Kind.DETECT);
        String executionId =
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
        return toRun(enqueue(workflow, check, executionId));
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
        return toRun(enqueue(workflows.selectById(projectId), check, runId, entry));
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
    public Run retry(String projectId, String runId, String nodeId) {
        UpstreamWorkflowRunDo run = runs.selectById(runId);
        if (run == null || !projectId.equals(run.getProjectId())) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_RUN_NOT_FOUND);
        }
        if ("RUNNING".equals(run.getState())) {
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
        nodes.put(failed.step().id(), previous.requeue());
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
        for (UpstreamWorkflowRunDo child : runs.selectByIds(ids))
            states.put(child.getId(), child.getState());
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
                        node.step().kind() == Kind.GATE)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_APPROVAL_STATE);
        }
        nodes.put(nodeId, slot.review(decision, actor));
        skipUnmatched(graph, nodes);
        persist(run, graph, nodes, run.getState(), run.getAvailableAt());
        return toRun(runs.selectById(runId));
    }

    private UpstreamWorkflowRunDo enqueue(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId) {
        return enqueue(workflow, checked, executionId, null);
    }

    private UpstreamWorkflowRunDo enqueue(UpstreamWorkflowDo workflow,
        UpstreamCheckDto checked,
        String executionId,
        UpstreamWorkflowEntryDto entry) {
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
                    null,
                    null,
                    entry == null
                        ? null
                        : new EntrySnapshot(entry.name(), entry.roots()))));
        run.setState("QUEUED");
        run.setNextStep(0);
        long now = System.currentTimeMillis();
        run.setCreatedAt(now);
        run.setAvailableAt(now);
        runs.enqueue(run);
        return runs.selectById(id);
    }

    @Override
    public void executeNext() {
        long now = System.currentTimeMillis();
        UpstreamWorkflowRunDo run = runs.next(now);
        long until = now + Duration.ofMinutes(20).toMillis();
        if (run == null || runs.claim(run.getId(), now, until) != 1) {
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
            Slot slot = nodes.get(id).begin();
            try {
                nodes.put(id, executeStep(run, graph, ready, nodes, slot));
            } catch (Exception failure) {
                String message =
                    failure instanceof ServiceException serviceError
                        ? serviceError.getMessage()
                        : "节点执行失败，请检查服务日志。";
                boolean resume =
                    ready.step().kind() == Kind.RELEASE_ARCHIVE &&
                    slot.attempts() < 3 &&
                    failure instanceof UpstreamException upstreamFailure &&
                    UpstreamErrorCode.UPSTREAM_ASSET_TRANSFER_INTERRUPTED.getCode().equals(upstreamFailure.getErrorCode());
                nodes.put(id,
                    resume
                        ? slot.retryTransfer(message)
                        : slot.result("FAILED", null, slot.buildId(), message));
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
        transactions.executeWithoutResult(status ->
            persist(run, graph, nodes, "RUNNING", until));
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

    private boolean dependenciesReady(Step step, Map<String, Slot> nodes) {
        if (mergeAny(step)) {
            return (step
                    .after()
                    .stream()
                    .allMatch(id -> nodes.get(id).terminal()) &&
                step
                    .after()
                    .stream()
                    .anyMatch(id -> matches(step, id, nodes.get(id))));
        }
        return step
            .after()
            .stream()
            .allMatch(id -> matches(step, id, nodes.get(id)));
    }

    private boolean mergeAny(Step step) {
        return step.kind() == Kind.MERGE && !"ALL".equals(step.value());
    }

    private boolean matches(Step step, String predecessor, Slot result) {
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
        };
    }

    private void skipUnmatched(List<Binding> graph, Map<String, Slot> nodes) {
        for (Binding node : graph) {
            Step step = node.step();
            Slot slot = nodes.get(step.id());
            if (!"PENDING".equals(slot.state())) {
                continue;
            }
            boolean skipped = mergeAny(step)
                ? step
                      .after()
                      .stream()
                      .allMatch(id -> nodes.get(id).terminal()) &&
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
                                  outcome == Outcome.FALSE) &&
                              (predecessor.succeeded() ||
                                  "FAILED".equals(predecessor.state()));
                          return ("SKIPPED".equals(predecessor.state()) ||
                              (checked && !matches(step, id, predecessor)));
                      });
            if (skipped) {
                nodes.put(step.id(),
                    slot.result("SKIPPED",
                        null,
                        null,
                        "前置节点结果未满足运行条件。"));
            }
        }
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
            entry == null ? Set.of() : new HashSet<>(entry.roots());
        for (int index = 0; index < graph.size(); index++) {
            Binding node = graph.get(index);
            Kind kind = node.step().kind();
            String id = node.step().id();
            if (entry != null &&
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
            boolean complete = kind == Kind.DETECT || index < run.getNextStep();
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
                    kind == Kind.DETECT ? detectionOutputs(source(run)) : null,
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
        List<String> children) {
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
            return new Slot("PENDING",
                artifactId,
                buildId,
                null,
                attempts,
                0,
                null,
                log,
                null,
                null,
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
            Slot waiting = result("WAITING", null, null, "等待管理员审批。");
            return new Slot(waiting.state(),
                null,
                null,
                waiting.message(),
                attempts,
                Long.MAX_VALUE,
                null,
                waiting.log(),
                null,
                null,
                null);
        }

        Slot review(ApprovalDecision decision, String actor) {
            String detail =
                (decision.approved() ? "审批通过" : "审批拒绝") + " · " + actor;
            String note =
                decision.note() == null ? "" : decision.note().strip();
            Slot result = result("SUCCEEDED", null, null, detail);
            return new Slot(result.state(),
                null,
                null,
                result.message(),
                attempts,
                0,
                result.completedAt(),
                result.log(),
                decision.approved(),
                Map.of("approved",
                    BooleanNode.valueOf(decision.approved()),
                    "note",
                    TextNode.valueOf(note)),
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
            case IF -> slot.evaluated(evaluate(step.decision(), nodes));
            case GATE -> slot.waitForReview();
            case HTTP, NOTIFY -> send(run, step, nodes, slot);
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
                if (!Ds920Compatibility.matches(info.fields(),
                        step.value(),
                        step.targetArchitecture()) ||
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
            case APPROVAL -> approval(artifactId, slot);
            case PUBLISH -> publish(artifactId, slot);
            case DETECT -> throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        };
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
                artifact = spkSources.fromCatalog(inputs.get("sourceId").asText(),
                    inputs.get("sourceUrl").asText(),
                    inputs.get("packageId").asText(),
                    new ExternalCatalogTargetDto(inputs.get("unique").asText(),
                        inputs.get("arch").asText(),
                        inputs.get("firmware").asText()));
            }
        }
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
        BuildDependencyArchiveDto archive;
        if (step.kind() == Kind.RELEASE_ARCHIVE) {
            ReleaseReference source = mapper.convertValue(inputs.get("release"),
                ReleaseReference.class);
            archive = imports.prepareSnapshotAsset(source.candidate(),
                inputs.get("name").asText());
        } else if (step.kind() == Kind.PREPARE_SOURCE) {
            String repository = inputs.get("repository").asText();
            SourceSnapshot pinned = source(run);
            if (pinned.credentialId() != null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
            }
            archive = imports.prepareSourceArchive(repository,
                inputs.get("commit").asText());
        } else {
            archive = dependencyArchives.fetch(inputs.get("url").asText(),
                inputs.get("sha256").asText());
        }
        return slot.invocation("SUCCEEDED",
            step.kind() == Kind.PREPARE_SOURCE
                ? "已准备固定提交的源码归档，构建时核对 Git 树。"
                : "已校验依赖归档。",
            List.of(),
            Map.of("archive", mapper.valueToTree(archive)));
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
        byte[] lock = sourceFile(run, inputs);
        BuildDependencyArchiveDto archive;
        if (step.kind() == Kind.PREPARE_NPM) {
            archive = lockedDependencies.npm(lock);
        } else {
            String mode = inputs.get("sourceMode").asText();
            if (!List.of("wheels", "fallback").contains(mode)) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SCRIPT_VALUES_INVALID);
            }
            archive = lockedDependencies.uv(lock,
                inputs.get("platform").asText(),
                inputs.get("python").asText(),
                "fallback".equals(mode));
        }
        return slot.invocation("SUCCEEDED",
            "已按锁文件准备离线依赖。",
            List.of(),
            Map.of("archive", mapper.valueToTree(archive)));
    }

    private boolean evaluate(Decision condition, Map<String, Slot> nodes) {
        ValueBinding source = condition.source();
        JsonNode value = outputs(nodes.get(source.stepId())).get(source.output());
        JsonNode expected = condition.expected();
        if (value == null || value.getNodeType() != expected.getNodeType()) {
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
            return slot.invocation("SUCCEEDED",
                "已完成 " + results.size() + " 次子流水线运行。",
                ids,
                Map.of(step.kind() == Kind.CALL ? "result" : "results", output));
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
        child.setCandidateJson(write(new SourceSnapshot(UpstreamCandidateDto.workspace(),
                    "",
                    null,
                    parameters,
                    parent.getId(),
                    null)));
        child.setState("QUEUED");
        child.setCreatedAt(System.currentTimeMillis());
        child.setAvailableAt(child.getCreatedAt());
        runs.enqueue(child);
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
                ? builds.enqueueWorkflow(run.getProjectId(),
                      checked,
                      script ? null : step.value(),
                      Boolean.TRUE.equals(step.versionFromTag())
                          ? versionFromTag(source.candidate().ref())
                          : null,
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
                      buildArchives(step, nodes))
                : builds.progress(slot.buildId()).task();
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

    private Slot approval(String artifactId, Slot slot) {
        String state = packages.find(artifactId, false).getState();
        if ("APPROVED".equals(state) || "PUBLISHED".equals(state)) {
            return slot.result("SUCCEEDED",
                artifactId,
                null,
                "安装包已通过审批。");
        }
        return slot.result("WAITING",
            artifactId,
            null,
            "等待该安装包通过发布审批。");
    }

    private Slot publish(String artifactId, Slot slot) {
        SpkArtifactDto artifact = packages.find(artifactId, false);
        if ("PUBLISHED".equals(artifact.getState())) {
            return slot.result("SUCCEEDED", artifactId, null, "安装包已发布。");
        }
        if (!"APPROVED".equals(artifact.getState())) {
            return slot.result("WAITING",
                artifactId,
                null,
                "等待该安装包重新通过审批。");
        }
        boolean published = packages.publishReviewed(packages.verifyFile(artifactId),
            "upstream-workflow");
        return slot.result(published ? "SUCCEEDED" : "WAITING",
            artifactId,
            null,
            published
                ? "安装包已发布。"
                : "等待发布条件满足，请检查供源暂停状态和已发布版本。");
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
        return new Run(run.getId(),
            run.getRevision(),
            steps,
            candidate(run).ref(),
            run.getState(),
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
                        node.outputs());
                })
                .toList(),
            source(run).entry() == null ? null : source(run).entry().name(),
            source(run).parentRunId());
    }

    private record EntrySnapshot(String name, List<String> roots) {}

    private record SourceSnapshot(UpstreamCandidateDto candidate,
        String repository,
        String credentialId,
        Map<String, JsonNode> parameters,
        String parentRunId,
        EntrySnapshot entry) {}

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
