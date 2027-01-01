package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.morningtider.spk.acceptance.service.AcceptanceService;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.auth.entity.AdminAccountDo;
import com.morningtider.spk.auth.mapper.AdminAccountMapper;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.ValueType;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.build.service.BuildScriptSyntaxService;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.platform.mapper.ResourceFetchMapper;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.upstream.component.UpstreamWorkflowApproval;
import com.morningtider.spk.upstream.component.UpstreamWorkflowCalendar;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph.Binding;
import com.morningtider.spk.upstream.component.UpstreamWorkflowHttp;
import com.morningtider.spk.upstream.component.WorkflowMatrix;
import com.morningtider.spk.upstream.component.WorkflowPackageVersions;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamMonitorDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowCalendarDto.Frequency;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Approval;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Checks;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.FlowCall;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Settings;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueBinding;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.ValueInput;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Variant;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowEntryDto.Mode;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowEntryDo;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowScheduleDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowEntryMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleMapper;
import com.morningtider.spk.upstream.service.RecipeGrantService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamResourceService;
import com.morningtider.spk.upstream.service.UpstreamScheduleService;
import com.morningtider.spk.upstream.service.WorkflowNotificationService;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 编排定义、引用冻结与图校验。事务边界由编排服务统一管理。
 */
@Component
class WorkflowDefinitions {

    private static final int MAX_ITERATIONS = 256;

    private static final int MAX_PARALLEL = 16;

    private static final int MAX_CHILD_RUNS = 512;

    @Resource
    private AcceptanceService acceptance;

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private ResourceFetchMapper resourceFetchMapper;

    @Resource
    private UpstreamWorkflowHttp http;

    @Resource
    private PlatformSettingsService settingsService;

    @Resource
    private UpstreamWorkflowApproval approvalRules;

    @Resource
    private WorkflowNotificationService notifications;

    @Resource
    private AdminAccountMapper accounts;

    @Resource
    private UpstreamWorkflowEntryMapper entries;

    @Resource
    private UpstreamWorkflowScheduleMapper calendars;

    @Resource
    private UpstreamScheduleService schedules;

    @Resource
    private BuildScriptSyntaxService syntax;

    @Resource
    private WorkflowPackageVersions packageVersions;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private WorkflowAdaptation adaptation;

    @Resource
    private PackageStore packages;

    @Resource
    private UpstreamResourceService reusableResources;

    @Resource
    private WorkflowSnapshots flowSnapshots;

    @Resource
    private WorkflowQueueing setupQueue;

    @Resource
    private UpstreamProjectService setupProjects;

    @Resource
    private RecipeGrantService recipeGrants;

    UpstreamWorkflowDto configuration(String projectId) {
        UpstreamProjectDto project = flowSnapshots.project(projectId);
        int interval = schedules.schedule(projectId).intervalMinutes();
        UpstreamWorkflowDo workflow = workflows.selectById(projectId);
        if (workflow != null) {
            return new UpstreamWorkflowDto(workflow.isScheduled(),
                workflow.getRevision(),
                flowSnapshots.readSteps(workflow.getStepsJson()),
                interval,
                calendarView(calendars.selectById(projectId)),
                entries.list(projectId).stream().map(this::entryView).toList(),
                workflows.tagOnly(projectId));
        }
        if (UpstreamCandidateDto.WORKSPACE.equals(project.source())) {
            return new UpstreamWorkflowDto(false, null, List.of(), interval);
        }
        return new UpstreamWorkflowDto(false,
            null,
            defaultSteps(project, releasePattern(project)),
            interval,
            null,
            null,
            true);
    }

    UpstreamWorkflowDto completionTemplate(String projectId) {
        UpstreamWorkflowDto current = configuration(projectId);
        if (!UpstreamWorkflowGraph.isMonitorOnly(current)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ALREADY_CONFIGURED);
        }
        UpstreamProjectDto project = flowSnapshots.project(projectId);
        return new UpstreamWorkflowDto(current.scheduled(),
            current.revision(),
            defaultSteps(project, releasePattern(project)),
            current.intervalMinutes(),
            current.calendar(),
            current.entries(),
            current.tagOnly());
    }

    private String releasePattern(UpstreamProjectDto project) {
        String suffix = project.releaseAssetSuffix();
        return "RELEASE".equals(project.source()) &&
            suffix != null &&
            suffix.toLowerCase(Locale.ROOT).endsWith(".spk")
            ? suffix
            : null;
    }

    private List<Step> defaultSteps(UpstreamProjectDto project,
        String pattern) {
        List<DsmTarget.Profile> profiles = settingsService.targetProfiles();
        return defaultSteps(project,
            pattern,
            profiles.size() == 1 ? profiles.getFirst() : null);
    }

    private List<Step> defaultSteps(UpstreamProjectDto project,
        String pattern,
        DsmTarget.Profile target) {
        Step verify =
            target == null
                ? new Step(Kind.VERIFY_SPK,
                      settingsService.acceptanceFirmware())
                : new Step(Kind.VERIFY_SPK,
                      target.firmware(),
                      null,
                      null,
                      null,
                      null,
                      null,
                      target.arch(),
                      null,
                      null,
                      Map.of(),
                      null,
                      null,
                      null,
                      null,
                      null,
                      null,
                      new Settings(null,
                          null,
                          null,
                          new Checks(null, null, target.model()),
                          null,
                          null,
                          null));
        boolean releaseAsset = pattern != null;
        List<Step> steps = new ArrayList<>(UpstreamWorkflowGraph.withDependencies(releaseAsset
                    ? List.of(new Step(Kind.RESOURCE, "PROJECT_RELEASE"),
                          verify,
                          new Step(Kind.APPROVAL, ""),
                          new Step(Kind.PUBLISH, ""))
                    : List.of(new Step(Kind.RESOURCE, "GIT"),
                          new Step(Kind.BUILD_APPLICATION, ""),
                          new Step(Kind.PACKAGE_SPK,
                              "",
                              taggedSource(project.source())),
                          verify,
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
                                TextNode.valueOf(pattern),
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
                    UpstreamWorkflowDto.Settings.packageDefaults()));
        }
        return steps;
    }

    UpstreamProjectDto monitor(UpstreamMonitorDto request, String actor) {
        String address = request.repository().strip().replaceFirst("/$", "");
        String identity = address.replaceFirst("[.]git$", "");
        boolean github = address.startsWith("https://github.com/");
        String repository = github ? identity : address;
        if (setupProjects
                .list()
                .stream()
                .map(existing ->
                    existing
                        .repository()
                        .replaceFirst("/$", "")
                        .replaceFirst("[.]git$", ""))
                .anyMatch(existing ->
                    github
                        ? identity.equalsIgnoreCase(existing)
                        : identity.equals(existing))) {
            throw new UpstreamException(UpstreamErrorCode.MONITOR_EXISTS);
        }
        boolean release = "RELEASE".equals(request.source());
        String prefix = Objects.requireNonNullElse(request.prefix(),
            "").strip();
        UpstreamProjectDto draft = new UpstreamProjectDto(null,
            request.name(),
            repository,
            request.source(),
            release ? "" : prefix,
            "",
            null,
            "NATIVE_ONLY",
            false,
            release ? prefix : "",
            request.assetPattern(),
            null);
        UpstreamProjectDto project = setupProjects.save(null, draft);
        UpstreamWorkflowCalendarDto calendar = new UpstreamWorkflowCalendarDto(Frequency.HOURLY,
            null,
            request.minute(),
            null,
            null,
            "Asia/Shanghai",
            null,
            null,
            null);
        // GIT 节点只输出本次检测快照（含已筛选的 Release 附件），不下载、不组包。
        save(project.id(),
            new UpstreamWorkflowDto(true,
                null,
                UpstreamWorkflowGraph.monitorSteps(),
                null,
                calendar),
            actor);
        return project;
    }

    UpstreamWorkflowDto initialize(String projectId,
        UpstreamWorkflowSetupDto setup,
        String actor) {
        UpstreamWorkflowDto current = configuration(projectId);
        if (!Objects.equals(current.revision(), setup.expectedRevision()) ||
            (current.revision() != null &&
                !UpstreamWorkflowGraph.isMonitorOnly(current))) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ALREADY_CONFIGURED);
        }
        if (setup.minute() != null &&
            (setup.minute() < 0 || setup.minute() > 59)) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        }
        UpstreamCheckDto candidate = setupProjects.latestCheck(projectId);
        if (candidate == null ||
            setup.commitSha() == null ||
            !setup.commitSha().equals(candidate.candidate().commitSha())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        UpstreamProjectDto project = flowSnapshots.project(projectId);
        String primaryId = null;
        String secondary = null;
        String pattern = null;
        String packageId;
        DsmTarget.Profile target = setup.target();
        List<DsmTarget.Profile> profiles = settingsService.targetProfiles();
        if (target == null && setup.release() != null && profiles.size() == 1) target = profiles.getFirst();
        if (target != null && !profiles.contains(target)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_STALE);
        }
        String verificationArchitecture = target == null ? null : target.arch();
        if (setup.reuse() != null &&
            (setup.recipe() != null ||
                setup.release() != null ||
                setup.fallback() != null ||
                setup.approvalMode() == null)) {
            throw new UpstreamException(UpstreamErrorCode.RECIPE_GRANT_INVALID);
        }
        if (setup.release() != null) {
            if (setup.recipe() != null || setup.fallback() != null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
            }
            pattern = verifyRelease(project,
                candidate.candidate(),
                setup.release());
            packageId = setup.release().packageId();
        } else {
            BuildPipelineDto recipe =
                setup.reuse() == null
                    ? setup.recipe()
                    : recipeGrants.bind(projectId, setup.reuse());
            if (releasePattern(project) != null ||
                UpstreamCandidateDto.WORKSPACE.equals(project.source()) ||
                recipe == null ||
                recipe.stages().isEmpty() ||
                recipe.packageInfo() == null ||
                recipe.serviceScript() == null ||
                recipe.serviceScript().isBlank() ||
                "application".equals(recipe.template()) ||
                "package".equals(recipe.template())) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
            }
            BuildPipelineDto primary = approveSetup(projectId, recipe, actor);
            primaryId = primary.id();
            if (setup.fallback() != null) {
                secondary = approveSetup(projectId,
                    setup.fallback(),
                    actor).id();
            }
            Map<String, String> info = BuildPackageInfo.inspect(primary.packageInfo());
            packageId = info.get("package");
            String arch = info.get("arch");
            if (target != null) {
                BuildPackageInfo.requireAcceptanceTarget(info,
                    target.firmware(),
                    DsmTarget.device(target.model(), target.arch()));
            } else if (SpkArchitecture.validTarget(arch) &&
                !DsmTarget.DEFAULT.arch().equals(arch) &&
                info.getOrDefault("model", "").isBlank() &&
                info.getOrDefault("exclude_model", "").isBlank()) {
                verificationArchitecture = arch;
            }
        }
        if (settingsService.lockedPackages().contains(packageId) ||
            settingsService.automation().protectedIds().contains(packageId) ||
            packages.automaticPublicationPaused(packageId)) {
            throw new UpstreamException(UpstreamErrorCode.SETUP_PUBLICATION_BLOCKED);
        }
        Approval.Mode mode =
            setup.approvalMode() == UpstreamWorkflowSetupDto.ApprovalMode.MANUAL
                ? Approval.Mode.MANUAL
                : Approval.Mode.AUTO;
        Approval approval = new Approval(mode,
            packageId,
            null,
            null,
            null,
            null,
            null,
            null,
            true);
        List<Step> steps = new ArrayList<>();
        for (Step step : defaultSteps(project, pattern, target)) {
            Kind kind = step.kind();
            String value =
                kind == Kind.BUILD_APPLICATION || kind == Kind.PACKAGE_SPK
                    ? primaryId
                    : step.value();
            UpstreamWorkflowDto.Settings options =
                new UpstreamWorkflowDto.Settings(null,
                    null,
                    kind == Kind.APPROVAL ? approval : null,
                    kind == Kind.VERIFY_SPK
                        ? new Checks(packageId,
                              null,
                              target == null ? null : target.model())
                        : null,
                    null,
                    null,
                    null,
                    null,
                    kind == Kind.PACKAGE_SPK ? true : null,
                    kind == Kind.BUILD_APPLICATION ? secondary : null,
                    kind == Kind.PACKAGE_SPK
                        ? UpstreamWorkflowDto.ChangelogMode.UPSTREAM
                        : null);
            steps.add(new Step(kind,
                    value,
                    step.versionFromTag(),
                    step.id(),
                    step.name(),
                    step.after(),
                    null,
                    kind == Kind.VERIFY_SPK ? verificationArchitecture : null,
                    null,
                    null,
                    kind == Kind.PUBLISH
                        ? Map.of(step.after().getFirst(),
                              UpstreamWorkflowDto.Outcome.TRUE)
                        : step.conditions(),
                    null,
                    step.values(),
                    null,
                    null,
                    null,
                    null,
                    options));
        }
        // 传入空日历时 save 复用已有时区、调度规则和下次执行时间。
        UpstreamWorkflowCalendarDto calendar =
            current.revision() == null
                ? new UpstreamWorkflowCalendarDto(Frequency.HOURLY,
                      null,
                      setup.minute() == null ? 0 : setup.minute(),
                      null,
                      null,
                      "Asia/Shanghai",
                      null,
                      null,
                      null)
                : null;
        UpstreamWorkflowDto result = save(projectId,
            new UpstreamWorkflowDto(true,
                current.revision(),
                steps,
                null,
                calendar),
            actor);
        if (setup.startNow()) {
            setupQueue.enqueue(workflows.selectById(projectId),
                candidate,
                null,
                null,
                "MANUAL");
        }
        return result;
    }

    private String verifyRelease(UpstreamProjectDto project,
        UpstreamCandidateDto candidate,
        UpstreamWorkflowSetupDto.Release release) {
        String pattern = Objects.requireNonNullElse(release.pattern(), "")
            .strip()
            .toLowerCase(Locale.ROOT);
        String existing = project.releaseAssetSuffix();
        if (!"RELEASE".equals(project.source()) ||
            !ReleaseSpkSelector.valid(pattern) ||
            (existing != null &&
                !existing.isBlank() &&
                !existing.equalsIgnoreCase(pattern)) ||
            release.packageId() == null ||
            !release.packageId().matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}")) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_SPK_SOURCE_INVALID);
        }
        UpstreamAssetDto asset = ReleaseSpkSelector.select(candidate, pattern);
        if (candidate.ref() == null ||
            !candidate.ref().equals(release.ref()) ||
            !asset.name().equals(release.assetName()) ||
            !asset.digest().equalsIgnoreCase(release.digest())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        return pattern;
    }

    private BuildPipelineDto approveSetup(String projectId,
        BuildPipelineDto draft,
        String actor) {
        BuildPipelineDto saved = pipelines.create(projectId, draft);
        return pipelines.approve(projectId, saved.id(), actor);
    }

    void deleteConfiguration(String projectId) {
        flowSnapshots.project(projectId);
        if (workflows.deleteIdleConfiguration(projectId) == 0) {
            if (workflows.selectById(projectId) != null) {
                throw new UpstreamException(UpstreamErrorCode.WORKFLOW_CONFIGURATION_IN_USE);
            }
            return;
        }
        resourceFetchMapper.pruneNodes(projectId);
        schedules.setInterval(projectId, 0);
    }

    UpstreamWorkflowDto save(String projectId,
        UpstreamWorkflowDto draft,
        String actor) {
        UpstreamWorkflowDo existing = workflows.selectById(projectId);
        if (draft != null &&
            draft.revision() != null &&
            (existing == null ||
                !draft.revision().equals(existing.getRevision()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        UpstreamProjectDto project = flowSnapshots.project(projectId);
        List<Step> steps = prepareDraft(project, draft, existing);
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
            workflows.recordCreator(projectId, actor);
            List<Step> previous = flowSnapshots.readSteps(existing.getStepsJson());
            if (previous
                    .stream()
                    .map(Step::withoutPosition)
                    .toList()
                    .equals(steps.stream().map(Step::withoutPosition).toList())) {
                if (existing.isScheduled() != draft.scheduled() ||
                    !previous.equals(steps)) {
                    existing.setScheduled(draft.scheduled());
                    existing.setStepsJson(flowSnapshots.write(steps));
                    workflows.updateById(existing);
                }
                return new UpstreamWorkflowDto(existing.isScheduled(),
                    existing.getRevision(),
                    steps,
                    interval,
                    saveCalendar(projectId, draft.calendar(), enabling),
                    saveEntries(project, draft.entries(), steps),
                    saveTagPolicy(projectId, draft.tagOnly()));
            }
        }
        UpstreamWorkflowDo workflow = new UpstreamWorkflowDo();
        workflow.setProjectId(projectId);
        workflow.setScheduled(draft.scheduled());
        workflow.setRevision(UUID.randomUUID().toString());
        workflow.setStepsJson(flowSnapshots.write(steps));
        if (existing == null) {
            workflows.insert(workflow);
            if (draft.tagOnly() == null &&
                !UpstreamCandidateDto.WORKSPACE.equals(project.source())) {
                workflows.trackTags(projectId);
            }
            workflows.recordCreator(projectId, actor);
        } else {
            workflows.updateById(workflow);
            resourceFetchMapper.pruneNodes(projectId);
        }
        return new UpstreamWorkflowDto(workflow.isScheduled(),
            workflow.getRevision(),
            steps,
            interval,
            saveCalendar(projectId, draft.calendar(), enabling),
            saveEntries(project, draft.entries(), steps),
            saveTagPolicy(projectId, draft.tagOnly()));
    }

    private boolean saveTagPolicy(String projectId, Boolean tagOnly) {
        if (tagOnly == null) return workflows.tagOnly(projectId);
        if (tagOnly) workflows.trackTags(projectId);
        else workflows.trackContent(projectId);
        return tagOnly;
    }

    private List<UpstreamWorkflowEntryDto> saveEntries(UpstreamProjectDto project,
        List<UpstreamWorkflowEntryDto> drafts,
        List<Step> steps) {
        String projectId = project.id();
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
            UpstreamWorkflowEntryDo old = stored.get(draft.id());
            UpstreamWorkflowEntryDto oldRule =
                old == null ? null : entryView(old);
            boolean onChange =
                draft.newVersionOnly() != null
                    ? draft.newVersionOnly()
                    : oldRule != null && oldRule.mode() == draft.mode()
                      ? Boolean.TRUE.equals(oldRule.newVersionOnly())
                      : draft.mode() == Mode.CRON &&
                        !UpstreamCandidateDto.WORKSPACE.equals(project.source());
            UpstreamWorkflowEntryDto rule = new UpstreamWorkflowEntryDto(draft.id(),
                draft.name().strip(),
                draft.mode(),
                draft.enabled(),
                draft.roots().stream().distinct().sorted().toList(),
                onChange,
                calendar,
                null,
                null);
            UpstreamWorkflowEntryDo row = new UpstreamWorkflowEntryDo();
            row.setProjectId(projectId);
            row.setId(rule.id());
            row.setRuleJson(flowSnapshots.write(rule));
            if (calendar != null && rule.enabled()) {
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

    UpstreamWorkflowEntryDto entryView(UpstreamWorkflowEntryDo row) {
        UpstreamWorkflowEntryDto rule = flowSnapshots.read(row.getRuleJson(),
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

    UpstreamException invalidEntry() {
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
            UpstreamProjectDto owner = flowSnapshots.project(projectId);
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
            revision = flowSnapshots.runId(projectId,
                flowSnapshots.write(children));
        } else if (previous != null &&
            call.projectId().equals(previous.projectId()) &&
            previous.revision().equals(call.revision())) {
            revision = previous.revision();
            children = previous.steps();
        } else {
            UpstreamWorkflowDo target = workflows.selectById(call.projectId());
            if (target == null ||
                !UpstreamCandidateDto.WORKSPACE.equals(flowSnapshots.project(call.projectId()).source()) ||
                (call.revision() != null &&
                    !target.getRevision().equals(call.revision()))) {
                throw invalidCall();
            }
            revision = target.getRevision();
            children = flowSnapshots.readSteps(target.getStepsJson());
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
                flowSnapshots
                    .write(call.argument())
                    .getBytes(StandardCharsets.UTF_8)
                    .length >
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

    UpstreamException invalidCall() {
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
        String json = flowSnapshots.write(rule);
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

    UpstreamWorkflowCalendarDto calendarRule(UpstreamWorkflowScheduleDo saved) {
        return flowSnapshots.read(saved.getRuleJson(),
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
            saved.getNextCheckAt(),
            rule.intervalMinutes());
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
            if (incrementsRevision(step)) {
                boolean validSource = Boolean.TRUE.equals(step.versionFromTag())
                    ? taggedSource(project.source())
                    : "BRANCH".equals(project.source());
                if (!validSource ||
                    inline ||
                    (step.kind() != Kind.BUILD_SPK &&
                        step.kind() != Kind.PACKAGE_SPK)) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_REVISION_INVALID);
                }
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
                    recipesMatch(project, step, steps, inline) &&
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
                case FOR_EACH -> {
                    if (step.spkMatrix()) {
                        WorkflowMatrix.validate(step,
                            pipelines.list(project.id()));
                        yield !inline;
                    }
                    yield value.isEmpty();
                }
                case DEVICE_ACCEPTANCE -> {
                    acceptance.validate(value);
                    yield !inline;
                }
                case VERIFY_SPK -> (value.isEmpty() ||
                    DsmCompatibility.supportedMinimum(value)) &&
                    DsmTarget.workflow(step.targetArchitecture(),
                        step.settings() == null ||
                            step.settings().checks() == null
                            ? null
                            : step.settings().checks().targetModel()) != null;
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

    boolean verification(String projectId, List<Step> steps) {
        if (steps.size() != 2 || steps.getLast().kind() != Kind.BUILD_SPK) return false;
        BuildPipelineDto recipe = adaptation.revision(projectId,
            steps.getLast().value());
        return (recipe != null &&
            BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(recipe.template()));
    }

    private boolean recipesMatch(UpstreamProjectDto project,
        Step step,
        List<Step> steps,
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
        String fallback =
            step.settings() == null ? null : step.settings().fallbackRevision();
        if (fallback != null) revisions = Set.of(step.value(), fallback);
        List<BuildPipelineDto> available = revisions
            .stream()
            .map(id -> adaptation.revision(project.id(), id))
            .toList();
        if (available.stream().anyMatch(Objects::isNull)) return false;
        if (fallback != null) {
            if (!Objects.equals(available.getFirst().artifactPath(),
                    available.getLast().artifactPath()) ||
                !Objects.equals(available.getFirst().template(),
                    available.getLast().template()) ||
                (step.kind() == Kind.BUILD_SPK &&
                    !Objects.equals(available.getFirst().packageInfo(),
                        available.getLast().packageInfo()))) return false;
        }
        return (available
                .stream()
                .filter(revision -> {
                    if (BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(revision.template())) {
                        return (!inline &&
                            steps.size() == 2 &&
                            steps.getFirst().kind() == Kind.RESOURCE &&
                            steps.getFirst().detectsSource() &&
                            step.kind() == Kind.BUILD_SPK &&
                            step.settings() == null &&
                            step.values() == null &&
                            !Boolean.TRUE.equals(step.versionFromTag()) &&
                            project.credentialId() == null &&
                            project.githubCredentialId() == null &&
                            List.of("BRANCH", "TAG").contains(project.source()));
                    }
                    if (incrementsRevision(step) &&
                        !Boolean.TRUE.equals(step.versionFromTag())) packageVersions.validate(revision.packageInfo());
                    return true;
                })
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

    boolean validArchitecture(String architecture) {
        return SpkArchitecture.validTarget(architecture);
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

    UpstreamWorkflowDto previewDraft(String projectId,
        UpstreamWorkflowDto draft) {
        List<Step> steps = prepareDraft(flowSnapshots.project(projectId),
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
            for (Step prior : flowSnapshots.readSteps(existing.getStepsJson())) {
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
        if (!inline) {
            for (Step step : steps) {
                if (step.kind() != Kind.VERIFY_SPK ||
                    step.targetArchitecture() != null) continue;
                Step prior = priorSteps.get(step.id());
                // 仅历史修订中同一未指定目标的节点保留原有行为。架构循环在运行时继承本轮目标。
                if (prior == null ||
                    prior.kind() != Kind.VERIFY_SPK ||
                    prior.targetArchitecture() != null) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_VERIFY_TARGET_REQUIRED);
                }
            }
        }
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
        if (settings.changelogMode() != null && step.kind() != Kind.PACKAGE_SPK) return false;
        if (settings.fallbackRevision() != null &&
            (!List.of(Kind.BUILD_APPLICATION, Kind.BUILD_SPK).contains(step.kind()) ||
                !settings.variants().isEmpty() ||
                settings.fallbackRevision().isBlank() ||
                settings.fallbackRevision().equals(step.value()))) return false;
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
            case
                "UPLOAD",
                "ARCHIVE",
                "BINARY",
                "SOURCE_ARCHIVE",
                "STORED_ARCHIVE" -> true;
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
        if (step.values() == null) return required.isEmpty();
        Set<String> bound = step
            .values()
            .inputs()
            .stream()
            .map(ValueInput::name)
            .collect(Collectors.toCollection(HashSet::new));
        // BuildKit 依赖固定提交的 Git 工作区，普通依赖归档仍按端口绑定。
        boolean usesSourceArchive = bound.remove(BuildClaimDto.SOURCE_ARCHIVE_INPUT);
        return (required.equals(bound) &&
            (!usesSourceArchive ||
                stages
                    .stream()
                    .noneMatch(stage ->
                        "buildkit-shell".equals(stage.executor()))));
    }

    boolean localApplication(Step step) {
        return (step.kind() == Kind.RESOURCE &&
            "LOCAL_APPLICATION".equals(step.value()));
    }

    private boolean taggedSource(String source) {
        return List.of("RELEASE", "TAG", "LATEST_TAG").contains(source);
    }

    boolean incrementsRevision(Step step) {
        return (step.settings() != null &&
            Boolean.TRUE.equals(step.settings().incrementRevision()));
    }
}
