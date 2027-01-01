package com.morningtider.spk.build.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.TrustedBindingService;
import com.morningtider.spk.artifact.support.InvalidSpkException;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.build.component.BuildAdmission;
import com.morningtider.spk.build.component.BuildAdmission.Decision;
import com.morningtider.spk.build.component.BuildFailureDiagnosis;
import com.morningtider.spk.build.component.BuildTaskDeletion;
import com.morningtider.spk.build.component.WorkerRoutePolicy;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDto;
import com.morningtider.spk.build.dto.BuildChangelogDto;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildClaimTimingDto;
import com.morningtider.spk.build.dto.BuildDependencyArchiveDto;
import com.morningtider.spk.build.dto.BuildEnvironmentPlan;
import com.morningtider.spk.build.dto.BuildHistoryDto;
import com.morningtider.spk.build.dto.BuildLiveOutput;
import com.morningtider.spk.build.dto.BuildLogMetrics;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildProgressDto;
import com.morningtider.spk.build.dto.BuildRecoveryDto;
import com.morningtider.spk.build.dto.BuildReleaseAssetDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Content;
import com.morningtider.spk.build.dto.BuildScriptFilesDto.Source;
import com.morningtider.spk.build.dto.BuildScriptValuesDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.dto.BuildTestReportDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.mapper.BuildTaskMapper.FailureRun;
import com.morningtider.spk.build.scheduling.BuildQueueExpiry;
import com.morningtider.spk.build.service.BuildDependencyArchiveService;
import com.morningtider.spk.build.service.BuildEnvironmentService;
import com.morningtider.spk.build.service.BuildScriptFileService;
import com.morningtider.spk.build.service.BuildScriptValuesService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.BuildAttemptLogCodec;
import com.morningtider.spk.build.support.BuildEnvironmentEvidence;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.build.support.BuildUpgradeRehearsal;
import com.morningtider.spk.build.support.WorkerLease;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.platform.dto.AutomationSettings;
import com.morningtider.spk.platform.dto.DependencySources;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.dto.RuntimePolicy.ExecutionBudget;
import com.morningtider.spk.platform.service.DependencySourcesService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.platform.service.ResourceFetchService;
import com.morningtider.spk.upstream.component.WorkflowRecovery;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowScheduleCheckMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.impl.HttpsGitVersionLookup;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 为已检测的候选保存可重复读取的构建输入。
 */
@Service
public class BuildTaskServiceImpl implements BuildTaskService {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");
    private static final int HISTORY_PAGE_SIZE = 50;
    private static final Set<String> HISTORY_STATES = Set.of("QUEUED",
        "RUNNING",
        "CANCELLING",
        "SUCCEEDED",
        "FAILED",
        "TIMED_OUT",
        "CANCELLED",
        "OUTPUT_DELETED");
    private static final Pattern IMAGE = Pattern.compile("([a-z0-9][a-z0-9./:_-]*@)?sha256:[0-9a-f]{64}");
    private static final Pattern APPLICATION_VERSION = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}._+~/-]{0,127}");
    private static final String STEP_PREFIX = "custom-stage-";
    private static final List<String> BUILD_PHASES = buildPhases();
    private static final Set<String> FAILURE_ONLY = Set.of("source-transient",
        "source-auth",
        "source-archive",
        "source-integrity",
        "docker-transient",
        "dependency-transient",
        "dependency-auth",
        "dependency-missing",
        "dependency-integrity",
        "resource-exhausted",
        "docker-mount");
    private int buildTimeoutSeconds = 900;

    // 每个执行账号只允许一个有效租约。阶段快照由下一次心跳重报。

    @Resource
    private BuildAdmission admission;

    @Resource
    private ToolchainCatalog toolchains;

    @Resource
    private BuildQueueExpiry queueExpiry;

    @Resource
    private BuildTaskMapper buildTaskMapper;

    @Resource
    private UpstreamWorkflowScheduleCheckMapper scheduleChecks;

    @Resource
    private TrustedBindingService trustedBindings;

    @Resource
    private BuildEnvironmentService environments;

    @Resource
    private DependencySourcesService dependencySources;

    @Resource
    private PlatformSettingsService platformSettings;

    @Resource
    private ResourceFetchService resourceFetchService;

    @Resource
    private WorkerRoutePolicy workerRoutes;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private BuildTaskDeletion taskDeletion;

    @Resource
    private BuildDependencyArchiveService dependencyArchives;

    @Resource
    private BuildScriptFileService scriptFiles;

    @Resource
    private BuildScriptValuesService scriptValues;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private PackageStore packageStore;

    @Resource
    private UpstreamProjectService upstreamProjectService;

    @Resource
    private GitCredentialService gitCredentials;

    @Resource
    private HttpsGitVersionLookup httpsGitLookup;

    @Resource
    private BuildPipelineMapper pipelineMapper;

    @Resource
    private BuildAttemptLogCodec logCodec;

    @Resource
    private BuildFailureDiagnosis failureDiagnosis;

    @Resource
    private UpstreamProjectMapper projects;

    @Value("${SPK_BUILD_TIMEOUT_SECONDS:900}")
    void configureBuildTimeout(int timeoutSeconds) {
        if (timeoutSeconds < 60 || timeoutSeconds > 3600) {
            throw new BuildException(BuildErrorCode.BUILD_TIMEOUT_CONFIGURATION_INVALID);
        }
        buildTimeoutSeconds = timeoutSeconds;
    }

    @Override
    @Transactional
    public BuildTaskDto enqueue(String projectId,
        String commitSha,
        String image,
        String pipelineRevisionId,
        String packageVersion,
        String applicationVersion) {
        String version =
            applicationVersion == null || applicationVersion.isBlank()
                ? null
                : applicationVersion.strip();
        if (version != null &&
            (version.length() > 128 ||
                !APPLICATION_VERSION.matcher(version).matches())) {
            throw new BuildException(BuildErrorCode.BUILD_APPLICATION_VERSION_INVALID);
        }
        return enqueue(projectId,
            commitSha,
            image,
            pipelineRevisionId,
            packageVersion,
            version,
            null,
            false,
            null,
            null,
            null,
            false,
            List.of(),
            null,
            Map.of(),
            null);
    }

    @Override
    @Transactional
    public BuildTaskDto enqueueForAutomation(String projectId,
        String commitSha,
        String pipelineRevisionId,
        String packageVersion) {
        return enqueue(projectId,
            commitSha,
            null,
            pipelineRevisionId,
            packageVersion,
            null,
            null,
            true,
            null,
            null,
            null,
            false,
            List.of(),
            null,
            Map.of(),
            null);
    }

    @Override
    @Transactional
    public BuildTaskDto enqueueWorkflow(String projectId,
        UpstreamCheckDto checked,
        String pipelineRevisionId,
        String version,
        BuildChangelogDto changelog,
        BuildScriptDto script,
        String executionKey,
        boolean output,
        List<Source> inputs,
        BuildScriptValuesDto values,
        Map<String, String> archives,
        String applicationTarget) {
        if (script != null) {
            script.validate();
        }
        BuildTaskDto task = enqueue(projectId,
            checked.candidate().commitSha(),
            script == null ? null : script.image(),
            pipelineRevisionId,
            version,
            null,
            changelog,
            false,
            checked,
            script == null ? null : script.forWorker(),
            executionKey,
            output,
            inputs,
            values,
            archives,
            applicationTarget);
        return "CANCELLED".equals(task.state()) ? retry(task.id()) : task;
    }

    private BuildTaskDto enqueue(String projectId,
        String commitSha,
        String image,
        String pipelineRevisionId,
        String packageVersion,
        String applicationVersion,
        BuildChangelogDto changelog,
        boolean automatic,
        UpstreamCheckDto checked,
        BuildScriptDto script,
        String executionKey,
        boolean output,
        List<Source> inputs,
        BuildScriptValuesDto values,
        Map<String, String> archives,
        String applicationTarget) {
        if (packageVersion != null &&
            (packageVersion.length() > 64 ||
                !packageVersion.matches("[0-9]+(?:[._-][0-9]+)+"))) {
            throw new BuildException(BuildErrorCode.BUILD_PACKAGE_VERSION_INVALID);
        }
        boolean applicationOnly = archives.containsKey(BuildClaimDto.APPLICATION_BUILD);
        boolean packageOnly = archives.containsKey(BuildClaimDto.APPLICATION_INPUT);
        BuildPipelineDo revision = null;
        if (pipelineRevisionId != null) {
            revision = pipelineMapper.findRevision(projectId,
                pipelineRevisionId);
            if (revision == null || revision.approvedBy() == null) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_APPROVAL_REQUIRED);
            }
            if (!applicationOnly) {
                if (revision.packageInfo().isBlank()) {
                    throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
                }
                BuildPackageInfo.requireConfiguredTarget(BuildPackageInfo.inspect(revision.packageInfo()));
            }
            if ((applicationOnly &&
                    (revision.schemaVersion() <
                        BuildPipelineDto.STEP_SCHEMA_VERSION ||
                        archives.containsKey(BuildClaimDto.APPLICATION_INPUT))) ||
                (!packageOnly && "package".equals(revision.template()))) {
                throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID);
            }
            if ("compose".equals(revision.template()) &&
                !"CONTAINER_ALLOWED".equals(projects.deploymentPolicy(projectId))) {
                throw new BuildException(BuildErrorCode.BUILD_COMPOSE_CONFIGURATION_REQUIRED);
            }
            image = revision.image();
        }
        boolean verification =
            revision != null &&
            BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(revision.template());
        if (verification &&
            (!Integer.valueOf(BuildPipelineDto.AUTO_VERIFY).equals(revision.schemaVersion()) ||
                !BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(image) ||
                automatic ||
                checked == null ||
                script != null ||
                output ||
                !inputs.isEmpty() ||
                checked.credentialId() != null ||
                !archives.isEmpty() ||
                executionKey == null ||
                executionKey.isBlank() ||
                !AutoVerification.supports(checked.repository(),
                    checked.candidate().source()))) {
            throw new BuildException(BuildErrorCode.BUILD_VERIFICATION_REQUIRED);
        }
        if (packageOnly) {
            if (revision == null ||
                archives.size() != 1 ||
                !archives
                    .get(BuildClaimDto.APPLICATION_INPUT)
                    .matches("[a-f0-9]{64}")) {
                throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INPUT_REQUIRED);
            }
        } else {
            requireArchiveInputs(revision, archives);
        }
        if (projectId == null ||
            projectId.isBlank() ||
            commitSha == null ||
            !COMMIT.matcher(commitSha).matches() ||
            image == null ||
            image.length() > 512 ||
            (!verification && !IMAGE.matcher(image).matches())) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT);
        }
        UpstreamCheckDto check =
            checked == null
                ? upstreamProjectService.latestCheck(projectId)
                : checked;
        if (check == null ||
            check.repository() == null ||
            !commitSha.equals(check.candidate().commitSha())) {
            throw new BuildException(BuildErrorCode.BUILD_CANDIDATE_CHANGED);
        }
        if (archives.containsKey(BuildClaimDto.SOURCE_ARCHIVE_INPUT) &&
            (revision == null ||
                check.credentialId() != null ||
                !check
                    .repository()
                    .matches("https://github[.]com/[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+/?"))) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INPUT_REQUIRED);
        }
        UpstreamCandidateDto candidate = check.candidate();
        boolean workspace = UpstreamCandidateDto.WORKSPACE.equals(candidate.source());
        if (workspace &&
            ((script == null &&
                (revision == null ||
                    (!packageOnly && revision.schemaVersion() < 4))) ||
                !check.repository().isEmpty() ||
                !UpstreamCandidateDto.EMPTY_WORKSPACE.equals(commitSha))) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT);
        }
        String taskInfo =
            changelog != null && packageOnly
                ? BuildPackageInfo.withChangelog(revision.packageInfo(),
                      changelog,
                      packageVersion)
                : null;
        String identity = String.join("\n",
            projectId,
            check.repository(),
            candidate.source(),
            candidate.ref(),
            commitSha,
            image);
        if (pipelineRevisionId != null) {
            identity += "\n" + pipelineRevisionId;
        }
        if (packageVersion != null) {
            identity +=
                pipelineRevisionId == null
                    ? "\nexpected-version:" + packageVersion
                    : "\n" + packageVersion;
        }
        // 同一次节点轮询保持幂等。新的运行即使选择相同提交也重新领取、构建和验证。
        if (verification) identity += "\nverification:" + executionKey;
        if (taskInfo != null) {
            identity += "\npackage-info:" + taskInfo;
        }
        if (check.credentialId() != null) {
            identity += "\ncredential:" + check.credentialId();
        }
        if (script != null) {
            identity +=
                "\nscript\n" +
                executionKey +
                "\n" +
                script.workDirectory() +
                "\n" +
                script.command();
        }
        List<BuildReleaseAssetDto> assets =
            applicationOnly &&
            !candidate.assets().isEmpty() &&
            pipelineMapper
                .findStages(pipelineRevisionId)
                .stream()
                .anyMatch(stage ->
                    BuildReleaseAssetDto.needsSnapshot(stage.command()))
                ? BuildReleaseAssetDto.snapshot(check)
                : List.of();
        for (BuildReleaseAssetDto asset : assets) {
            identity +=
                "\nrelease:" +
                asset.name() +
                ":" +
                asset.size() +
                ":" +
                asset.digest();
        }
        for (Map.Entry<String, String> archive : new TreeMap<>(archives).entrySet()) {
            identity +=
                "\narchive:" + archive.getKey() + "=" + archive.getValue();
        }
        String targetPlatform =
            revision == null || revision.packageInfo().isBlank()
                ? Objects.requireNonNullElse(applicationTarget, "linux/amd64")
                : SpkArchitecture.buildPlatform(architecture(revision));
        BuildEnvironmentPlan plan = null;
        if (revision != null && revision.packageStep() != null) {
            for (BuildPipelineStageDto stage : pipelineMapper.findStages(revision.id())) {
                if (!packageOnly &&
                    ToolchainCatalog.usesClientTools(stage) &&
                    plan == null) {
                    BuildEnvironmentPlan approved = environments.read(projectId);
                    if (approved.enabled() &&
                        approved.baseImage().equals(stage.image())) plan = approved;
                }
                if (!packageOnly &&
                    WorkerRoutePolicy.declaresWheels(stage) &&
                    !platformSettings.operations().toolchainPublicEnabled()) {
                    throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
                }
                if (stage.autoToolchain() == null) continue;
                if (revision.schemaVersion() ==
                        BuildPipelineDto.AUTOMATIC_TOOLS &&
                    !ToolchainCatalog.usesPreset(stage)) toolchains.requirePublic(stage.autoToolchain());
                if (!stage.toolchainLock().startsWith(targetPlatform + ";")) {
                    throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
                }
            }
        }
        if (targetPlatform == null ||
            (applicationTarget != null &&
                !applicationTarget.equals(targetPlatform))) {
            throw new BuildException(BuildErrorCode.BUILD_TARGET_INVALID);
        }
        // 保持既有 amd64 标识，避免共享同一应用配方的不同架构复用同一任务。
        if (!"linux/amd64".equals(targetPlatform)) identity +=
            "\nplatform:" + targetPlatform;
        if (plan != null) identity += "\nenvironment:" + plan.revision();
        BuildTaskDo task = new BuildTaskDo();
        task.setTargetPlatform(targetPlatform);
        task.setId(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString());
        if (verification) taskInfo = AutoVerification.info(task.getId());
        task.setProjectId(projectId);
        task.setRepository(check.repository());
        task.setSource(candidate.source());
        task.setRefName(candidate.ref());
        task.setCommitSha(commitSha);
        task.setImage(image);
        task.setState("QUEUED");
        task.setPipelineRevisionId(pipelineRevisionId);
        task.setPackageVersion(packageVersion);
        task.setAutomaticTask(automatic);
        task.setGitCredentialId(check.credentialId());
        task.setHttpsGitRequired(!workspace &&
                (check.credentialId() != null ||
                    !check
                        .repository()
                        .matches("https://github[.]com/[^/]+/[^/]+")));
        Instant now = Instant.now();
        task.setQueuedAt(now.toString());
        if (revision != null || packageVersion != null) {
            BuildTaskDo existing = buildTaskMapper.findSnapshot(task.getId());
            if (existing != null) {
                return existingTask(existing, applicationVersion);
            }
            // 验证包按任务分配唯一套件 ID，不占用项目的正式版本号。
            if (!applicationOnly && !verification) {
                requireAvailableVersion(projectId,
                    effectiveVersion(packageVersion, revision),
                    architecture(revision),
                    task.getId(),
                    now);
            }
        }
        try {
            buildTaskMapper.insert(task);
        } catch (DataAccessException exception) {
            BuildTaskDo existing = buildTaskMapper.findSnapshot(task.getId());
            if (existing == null) {
                throw exception;
            }
            return existingTask(existing, applicationVersion);
        }
        buildTaskMapper.saveTarget(task.getId(), targetPlatform);
        if (plan != null) environments.freeze(task.getId(), plan);
        for (BuildReleaseAssetDto asset : assets)
            buildTaskMapper.saveReleaseAsset(task.getId(), asset);
        if (taskInfo != null) {
            pipelineMapper.insertTaskInfo(task.getId(), taskInfo);
        }
        if (script != null) {
            buildTaskMapper.saveScript(task.getId(), script);
            scriptFiles.configure(task.getId(), output, inputs);
            scriptValues.configure(task.getId(), values);
        }
        archives.forEach((name, sha256) ->
            pipelineMapper.insertTaskArchive(task.getId(), name, sha256));
        if (applicationVersion != null) {
            buildTaskMapper.saveApplicationVersion(task.getId(),
                applicationVersion);
            task.setApplicationVersion(applicationVersion);
        }
        return BuildTaskDto.from(task);
    }

    private void requireArchiveInputs(BuildPipelineDo revision,
        Map<String, String> archives) {
        Set<String> required =
            revision == null
                ? Set.of()
                : pipelineMapper
                      .findStages(revision.id())
                      .stream()
                      .map(BuildPipelineStageDto::dependencyInput)
                      .filter(name -> name != null)
                      .collect(Collectors.toSet());
        Set<String> dependencyNames = archives
            .keySet()
            .stream()
            .filter(name ->
                    !BuildClaimDto.SOURCE_ARCHIVE_INPUT.equals(name) &&
                    !BuildClaimDto.APPLICATION_BUILD.equals(name))
            .collect(Collectors.toSet());
        if (!dependencyNames.equals(required) ||
            archives
                .values()
                .stream()
                .anyMatch(sha256 -> !sha256.matches("[a-f0-9]{64}"))) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INPUT_REQUIRED);
        }
    }

    private BuildTaskDto existingTask(BuildTaskDo task,
        String applicationVersion) {
        BuildTaskDto existing = BuildTaskDto.from(task);
        if (applicationVersion != null &&
            !applicationVersion.equals(existing.applicationVersion())) {
            throw new BuildException(BuildErrorCode.BUILD_APPLICATION_VERSION_FIXED);
        }
        return "OUTPUT_DELETED".equals(task.getState())
            ? retry(task.getId())
            : existing;
    }

    @Override
    @Transactional
    public void delete(String id) {
        taskDeletion.deleteFinished(id, false);
    }

    @Override
    public List<BuildTaskDto> recent() {
        return buildTaskMapper
            .selectRecent(Instant.now().toEpochMilli())
            .stream()
            .map(BuildTaskDto::from)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public BuildHistoryDto history(String projectId, String state, int page) {
        String project =
            projectId == null || projectId.isBlank() ? null : projectId;
        String status = state == null || state.isBlank() ? null : state;
        if (page < 1 ||
            (project != null && project.length() > 128) ||
            (status != null && !HISTORY_STATES.contains(status))) {
            throw new BuildException(BuildErrorCode.BUILD_HISTORY_FILTER_INVALID);
        }
        long now = Instant.now().toEpochMilli();
        List<BuildHistoryDto.StateCount> counts =
            buildTaskMapper.countHistoryStates(project, now);
        long total = counts
            .stream()
            .filter(entry -> status == null || status.equals(entry.state()))
            .mapToLong(BuildHistoryDto.StateCount::count)
            .sum();
        long lastPage = Math.max(1L,
            (total + HISTORY_PAGE_SIZE - 1) / HISTORY_PAGE_SIZE);
        int current = (int) Math.min(page, lastPage);
        long offset = (long) (current - 1) * HISTORY_PAGE_SIZE;
        List<BuildTaskDto> items = buildTaskMapper
            .selectHistory(project, status, now, offset, HISTORY_PAGE_SIZE)
            .stream()
            .map(BuildTaskDto::from)
            .toList();
        return new BuildHistoryDto(items,
            counts,
            buildTaskMapper.selectHistoryProjects(),
            total,
            current,
            HISTORY_PAGE_SIZE);
    }

    @Override
    public List<BuildTaskDto> findByArtifact(String artifactId) {
        return buildTaskMapper
            .findByArtifact(artifactId)
            .stream()
            .map(BuildTaskDto::from)
            .toList();
    }

    @Override
    public boolean hasQueued() {
        return buildTaskMapper.exists(Wrappers.lambdaQuery(BuildTaskDo.class).eq(BuildTaskDo::getState,
                "QUEUED"));
    }

    @Override
    @Transactional
    public BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        String worker) {
        return claim(platformPipeline,
            spkVersionOverride,
            pipelineSchemaVersion,
            upgradeHooks,
            httpsGit,
            heartbeat,
            composePipeline,
            false,
            worker);
    }

    @Override
    @Transactional
    public BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        String worker) {
        return claim(platformPipeline,
            spkVersionOverride,
            pipelineSchemaVersion,
            upgradeHooks,
            httpsGit,
            heartbeat,
            composePipeline,
            scriptTasks,
            false,
            worker);
    }

    @Override
    @Transactional
    public BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFileTransfers,
        String worker) {
        return claim(platformPipeline,
            spkVersionOverride,
            pipelineSchemaVersion,
            upgradeHooks,
            httpsGit,
            heartbeat,
            composePipeline,
            scriptTasks,
            scriptFileTransfers,
            false,
            worker);
    }

    @Override
    @Transactional
    public BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFileTransfers,
        boolean scriptValueTransfers,
        String worker) {
        return claim(platformPipeline,
            spkVersionOverride,
            pipelineSchemaVersion,
            upgradeHooks,
            httpsGit,
            heartbeat,
            composePipeline,
            scriptTasks,
            scriptFileTransfers,
            scriptValueTransfers,
            worker,
            "linux/amd64");
    }

    @Override
    @Transactional
    public BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFileTransfers,
        boolean scriptValueTransfers,
        String worker,
        String targetPlatform) {
        return claim(platformPipeline,
            spkVersionOverride,
            pipelineSchemaVersion,
            upgradeHooks,
            httpsGit,
            heartbeat,
            composePipeline,
            scriptTasks,
            scriptFileTransfers,
            scriptValueTransfers,
            worker,
            targetPlatform,
            null,
            false,
            false);
    }

    @Override
    @Transactional
    public BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFileTransfers,
        boolean scriptValueTransfers,
        String worker,
        String targetPlatform,
        String dependencySourcesSha256,
        boolean pythonWheels,
        boolean dependencyCatalog) {
        return claim(platformPipeline,
            spkVersionOverride,
            pipelineSchemaVersion,
            upgradeHooks,
            httpsGit,
            heartbeat,
            composePipeline,
            scriptTasks,
            scriptFileTransfers,
            scriptValueTransfers,
            worker,
            targetPlatform,
            dependencySourcesSha256,
            pythonWheels,
            dependencyCatalog,
            false,
            "");
    }

    @Override
    @Transactional
    public BuildClaimDto claim(boolean platformPipeline,
        boolean spkVersionOverride,
        int pipelineSchemaVersion,
        boolean upgradeHooks,
        boolean httpsGit,
        boolean heartbeat,
        boolean composePipeline,
        boolean scriptTasks,
        boolean scriptFileTransfers,
        boolean scriptValueTransfers,
        String worker,
        String targetPlatform,
        String dependencySourcesSha256,
        boolean pythonWheels,
        boolean dependencyCatalog,
        boolean dependencyCatalogV2,
        String buildkitPnpmRevisions) {
        admission.lockQueue();
        boolean acceptsSources = dependencySources.compatible(dependencySourcesSha256,
            dependencyCatalog,
            dependencyCatalogV2);
        long now = Instant.now().toEpochMilli();
        queueExpiry.expire(now);
        buildTaskMapper.pruneLiveOutput();
        AutomationSettings settings = platformSettings.automation();
        Set<String> requested = WorkerRoutePolicy.pnpmRevisions(buildkitPnpmRevisions);
        Set<String> pnpmRevisions =
            !requested.isEmpty() &&
            pipelineSchemaVersion >= BuildPipelineDto.BUILDKIT_TOOLS &&
            dependencySources.hasWorkerGroup("npm")
                ? requested
                : Set.of();
        boolean wheelSupport =
            pythonWheels &&
            pipelineSchemaVersion >= BuildPipelineDto.BUILDKIT_TOOLS &&
            acceptsSources &&
            settings
                .operations()
                .effective(platformSettings.operationLimits())
                .toolchainPublicEnabled();
        Decision decision = admission.select(worker,
            settings,
            offset ->
                buildTaskMapper.selectCandidates(platformPipeline,
                    spkVersionOverride,
                    pipelineSchemaVersion,
                    upgradeHooks,
                    httpsGit,
                    composePipeline,
                    scriptTasks,
                    scriptFileTransfers,
                    scriptValueTransfers,
                    targetPlatform,
                    acceptsSources,
                    wheelSupport,
                    pnpmRevisions,
                    settings.resourceScheduling()
                        ? BuildAdmission.PAGE_SIZE
                        : 1,
                    offset),
            now);
        if (decision == null) return null;
        BuildTaskDo task = decision.task();

        BuildPipelineDo pipeline = platformPipeline
            ? pipelineMapper.findTaskExecutionRevision(task.getId())
            : null;
        String lease = WorkerLease.issue(worker);
        ExecutionBudget budget = settings
            .runtime()
            .budget(settings.revision(), buildTimeoutSeconds);
        if (budget.buildSeconds() > buildTimeoutSeconds) throw new BuildException(BuildErrorCode.BUILD_POLICY_LIMIT);
        long hardUntil =
            now + Duration.ofSeconds(budget.buildSeconds() + 300L).toMillis();
        long until = heartbeat
            ? now + Duration.ofSeconds(90).toMillis()
            : hardUntil;
        int claimed = buildTaskMapper.claimQueued(task.getId(),
            lease,
            until,
            now,
            settings.maxConcurrentBuilds());
        if (claimed == 0) {
            return null;
        }
        BuildPipelineDto revision =
            pipeline == null
                ? null
                : BuildPipelineDto.from(pipeline,
                      pipelineMapper.findTaskStages(task.getId()));
        BuildScriptDto script = buildTaskMapper.script(task.getId());
        String sourceArchive = pipelineMapper.findTaskArchive(task.getId(),
            BuildClaimDto.SOURCE_ARCHIVE_INPUT);
        String applicationArchive = pipelineMapper.findTaskArchive(task.getId(),
            BuildClaimDto.APPLICATION_INPUT);
        BuildEnvironmentPlan plan = task.isReplay()
            ? null
            : environments.forTask(task.getId());
        boolean preparePnpm =
            revision != null &&
            pnpmRevisions.contains(revision.id()) &&
            WorkerRoutePolicy.buildkitPnpm(task,
                revision,
                plan,
                applicationArchive);
        // 目录不匹配时不允许以无策略的租约回退官方源。
        if (preparePnpm && !acceptsSources) throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
        DependencySources sources =
            applicationArchive == null
                ? leaseSources(task, revision, wheelSupport, preparePnpm)
                : null;
        // 裸 ID 也可能通过已记录的官方仓库恢复。Worker 仍只对带摘要的官方库应用拉取地址。
        boolean directoryMirror = plan != null && plan.enabled();
        ResourceFetchSettings fetch = workerRoutes.forTask(resourceFetchService.forTask(task.getProjectId(), task.getId()),
            settings.services(),
            task,
            revision,
            script,
            sourceArchive,
            applicationArchive,
            directoryMirror,
            preparePnpm);
        buildTaskMapper.saveClaimTiming(task.getId(),
            WorkerLease.token(lease),
            now,
            Math.max(0, now - Instant.parse(task.getQueuedAt()).toEpochMilli()));
        admission.reserve(decision, lease, null);
        buildTaskMapper.saveAttemptPolicy(WorkerLease.token(lease),
            worker,
            settings.revision(),
            budget.buildSeconds(),
            hardUntil,
            objectMapper.valueToTree(fetch).toString());
        if (heartbeat) {
            buildTaskMapper.startHeartbeat(task.getId(), lease, hardUntil);
        }
        task.setState("RUNNING");
        return new BuildClaimDto(BuildTaskDto.from(task),
            lease,
            until,
            revision,
            pipeline == null ? null : task.getPackageVersion(),
            pipeline == null ? null : pipeline.packageIcon(),
            requiresNativePackage(task.getProjectId(), pipeline),
            script,
            scriptFiles.configuration(task.getId()),
            scriptValues.configuration(task.getId()),
            sourceArchive,
            producesApplication(task.getId()),
            applicationArchive,
            buildTaskMapper.releaseAssets(task.getId()),
            fetch.workerGit(),
            fetch,
            budget,
            trustedBindings.claim(task.getId()),
            sources,
            plan);
    }

    private DependencySources leaseSources(BuildTaskDo task,
        BuildPipelineDto pipeline,
        boolean wheelSupport,
        boolean preparePnpm) {
        boolean wheels =
            !task.isReplay() && WorkerRoutePolicy.pythonWheels(pipeline);
        // 用执行修订复核 SQL 预筛选，避免不支持新指令的执行端直接运行项目命令。
        if (wheels && !wheelSupport) throw new BuildException(BuildErrorCode.TOOLCHAIN_UNAVAILABLE);
        if (WorkerRoutePolicy.automaticSources(pipeline)) return dependencySources.snapshot();
        if (!wheels && !preparePnpm) return null;
        DependencySources snapshot = dependencySources.snapshot();
        if (snapshot == null) return null;
        List<DependencySources.Group> groups = snapshot
            .groups()
            .stream()
            .filter(group ->
                    (preparePnpm && "npm".equals(group.ecosystem())) ||
                    (wheels &&
                        ("python".equals(group.ecosystem()) ||
                            "pypi".equals(group.ecosystem()))))
            .toList();
        return groups.isEmpty()
            ? null
            : new DependencySources(snapshot.revision(),
                  snapshot.catalog(),
                  groups,
                  snapshot.managedCatalog());
    }

    @Override
    @Transactional
    public String heartbeat(String id,
        String leaseId,
        String phase,
        String logTail) {
        if ((phase != null && !BUILD_PHASES.contains(phase)) ||
            (logTail != null && logTail.length() > 16384)) {
            throw invalidTrace();
        }
        admission.lockQueue();
        long now = Instant.now().toEpochMilli();
        long until = now + Duration.ofSeconds(90).toMillis();
        if (buildTaskMapper.renewLease(id, leaseId, now, until) != 1) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }
        buildTaskMapper.markHeartbeat(id, leaseId, now);
        if (phase == null) return null;
        String visible =
            logTail == null || pipelineMapper.isReplay(id) ? null : logTail;
        buildTaskMapper.saveLiveOutput(id, leaseId, phase, visible);
        return visible;
    }

    @Override
    @Transactional(readOnly = true)
    public BuildRecoveryDto recovery(BuildTaskDto task) {
        if (!"FAILED".equals(task.state()) && !"TIMED_OUT".equals(task.state())) return null;
        boolean unstarted = unstartedPreparation(task);
        String blocked = WorkflowRecovery.blocked(task, unstarted);
        if (blocked != null) return BuildRecoveryDto.stopped(blocked);
        List<FailureRun> runs = buildTaskMapper.failureRuns(task.projectId(),
            task.id());
        if (runs.size() != 1) return BuildRecoveryDto.stopped("未关联唯一的失败运行，暂时无法确认补试额度。");
        FailureRun run = runs.getFirst();
        if (run.failures() != 1 ||
            run.separateInput() ||
            !("CRON".equals(run.trigger()) || "MANUAL".equals(run.trigger()))) return BuildRecoveryDto.stopped("运行存在多个失败节点、额外输入或不支持的触发方式，不自动补试。");
        AutomationSettings policy = platformSettings.automation();
        int used = scheduleChecks.recoveries(run.id(),
            "CRON".equals(run.trigger()),
            run.createdAt());
        String reason = WorkflowRecovery.skipReason(task,
            unstarted,
            used,
            run.completedAt(),
            System.currentTimeMillis(),
            policy);
        Long earliest =
            run.completedAt() != null && used < policy.scheduleRetries()
                ? WorkflowRecovery.earliest(run.completedAt(), policy)
                : null;
        return new BuildRecoveryDto(reason == null
                ? "间隔已满足。下次定时检查还会核对入口、版本和下游执行状态。"
                : reason,
            used,
            policy.scheduleRetries(),
            earliest);
    }

    @Override
    @Transactional
    public void reserveExecution(String leaseId) {
        buildTaskMapper.reserveExecution(WorkerLease.token(leaseId));
    }

    @Override
    @Transactional
    public void grantExecution(String id, String leaseId) {
        admission.lockQueue();
        if (buildTaskMapper.grantExecution(id,
                leaseId,
                System.currentTimeMillis()) != 1) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean unstartedPreparation(BuildTaskDto task) {
        if ("TIMED_OUT".equals(task.state())) return safeToRecoverTimeout(task.id());
        if (!"FAILED".equals(task.state()) ||
            !"resource-exhausted".equals(task.failureStage())) return false;
        BuildTaskDo current = buildTaskMapper.findSnapshot(task.id());
        return (current != null &&
            "FAILED".equals(current.getState()) &&
            "resource-exhausted".equals(current.getFailureStage()) &&
            current.getArtifactId() == null &&
            current.getLeaseId() != null &&
            buildTaskMapper.executionPending(task.id(),
                WorkerLease.token(current.getLeaseId())));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean safeToRecoverTimeout(String id) {
        BuildTaskDo task = buildTaskMapper.findSnapshot(id);
        if (task == null || task.getArtifactId() != null) return false;
        if (task.getLeaseId() == null) return "TIMED_OUT".equals(task.getState());
        if (!("TIMED_OUT".equals(task.getState()) ||
                "RUNNING".equals(task.getState())) ||
            task.getLeaseUntil() == null ||
            task.getLeaseUntil() > System.currentTimeMillis()) return false;
        String attempt = WorkerLease.token(task.getLeaseId());
        BuildClaimTimingDto timing = buildTaskMapper.claimTiming(id, attempt);
        // 心跳租约先于本次硬时限过期才属于失联。耗尽整个任务时限不能靠转派续期。
        return (timing != null &&
            timing.hardUntil() != null &&
            task.getLeaseUntil() < timing.hardUntil() &&
            buildTaskMapper.executionPending(id, attempt));
    }

    @Override
    public boolean expiredInQueue(String id) {
        BuildTaskDo task = buildTaskMapper.findSnapshot(id);
        return (task != null &&
            "TIMED_OUT".equals(task.getState()) &&
            task.getLeaseId() == null);
    }

    @Override
    @Transactional(readOnly = true)
    public BuildProgressDto progress(String id) {
        BuildTaskDo task = buildTaskMapper.findSnapshot(id);
        if (task == null) {
            throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
        }
        if (task.getLeaseUntil() != null &&
            task.getLeaseUntil() <= Instant.now().toEpochMilli()) {
            if ("RUNNING".equals(task.getState())) {
                task.setState("TIMED_OUT");
            } else if ("CANCELLING".equals(task.getState())) {
                task.setState("CANCELLED");
            }
        }
        BuildLiveOutput current =
            "RUNNING".equals(task.getState()) && task.getLeaseId() != null
                ? buildTaskMapper.liveOutput(id, task.getLeaseId())
                : null;
        String phase = current == null ? null : current.phase();
        boolean packageOnly =
            task.getPipelineRevisionId() != null &&
            pipelineMapper.findTaskArchive(id,
                BuildClaimDto.APPLICATION_INPUT) != null;
        List<BuildPipelineStageDto> stages =
            task.getPipelineRevisionId() == null || packageOnly
                ? List.of()
                : pipelineMapper.findStages(task.getPipelineRevisionId());
        String name = null;
        if (phase != null &&
            BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(task.getImage())) {
            name = switch (phase) {
                case "custom-stage-1" -> "编译构建";
                case "prepare-dependencies" -> "准备构建依赖";
                case "validate-spk" -> "隔离运行包内应用";
                default -> null;
            };
        }
        List<String> tests = new ArrayList<>();
        for (int i = 0; i < stages.size(); i++) {
            String key = STEP_PREFIX + (i + 1);
            BuildPipelineStageDto step = stages.get(i);
            if (key.equals(phase)) name = step.name();
            if ("test-shell".equals(step.executor())) tests.add(key);
        }
        BuildClaimTimingDto claim =
            task.getLeaseId() == null
                ? null
                : buildTaskMapper.claimTiming(id,
                      WorkerLease.token(task.getLeaseId()));
        BuildTestReportDto report = BuildProjectTests.report(task,
            tests,
            packageOnly,
            phase,
            claim,
            tests.isEmpty() ? List.of() : buildTaskMapper.listPhases(id),
            BUILD_PHASES);
        return new BuildProgressDto(BuildTaskDto.from(task),
            phase,
            name,
            current == null ? null : current.logTail(),
            claim,
            report,
            "FAILED".equals(task.getState())
                ? failureDiagnosis.reason(id, task.getFailureStage(), null)
                : null);
    }

    @Override
    @Transactional(readOnly = true)
    public GitRepositoryAccessDto gitAccess(String id, String leaseId) {
        BuildTaskDo task = buildTaskMapper.findSnapshot(id);
        if (task == null ||
            leaseId == null ||
            !leaseId.equals(task.getLeaseId()) ||
            !"RUNNING".equals(task.getState()) ||
            task.getLeaseUntil() <= Instant.now().toEpochMilli()) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }
        if (UpstreamCandidateDto.WORKSPACE.equals(task.getSource())) {
            return null;
        }
        String credential = task.getGitCredentialId();
        if (credential != null && pipelineMapper.isReplay(id)) {
            if (!pipelineMapper.replayGitAllowed(id)) throw new BuildException(BuildErrorCode.BUILD_REPLAY_GIT_CHANGED);
            // 组包若仅使用已锁定的应用归档和本地图标，连受信任的 Worker 也不需要凭据。
            if (pipelineMapper.findTaskArchive(id,
                    BuildClaimDto.APPLICATION_INPUT) != null &&
                !usesRepositoryIcon(id)) return null;
        }
        if (credential != null ||
            !task.getRepository().startsWith("https://github.com/")) {
            httpsGitLookup.validate(task.getRepository(),
                task.getSource(),
                task.getRefName());
        }
        return credential == null
            ? null
            : gitCredentials.resolve(credential, task.getRepository());
    }

    private boolean usesRepositoryIcon(String id) {
        BuildPipelineDo revision = pipelineMapper.findTaskRevision(id);
        String icon = revision == null ? null : revision.packageIcon();
        return (icon != null &&
            !icon.isBlank() &&
            !icon.startsWith(BuildPipelineDo.PAYLOAD_ICON_PREFIX) &&
            !icon.startsWith(BuildPipelineDo.UPLOADED_ICON_PREFIX));
    }

    @Override
    public BuildTaskDto finish(String id,
        String leaseId,
        String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        MultipartFile buildLog,
        MultipartFile archiveLog,
        MultipartFile file) throws Exception {
        return finish(id,
            leaseId,
            recipeSha256,
            failureStage,
            phaseTrace,
            actualImageId,
            actualImagePlatform,
            buildLog,
            archiveLog,
            file,
            false);
    }

    @Override
    public BuildTaskDto finish(String id,
        String leaseId,
        String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        MultipartFile buildLog,
        MultipartFile archiveLog,
        MultipartFile file,
        boolean scriptSucceeded) throws Exception {
        return finish(id,
            leaseId,
            recipeSha256,
            failureStage,
            phaseTrace,
            actualImageId,
            actualImagePlatform,
            buildLog,
            archiveLog,
            file,
            scriptSucceeded,
            null);
    }

    @Override
    public BuildTaskDto finish(String id,
        String leaseId,
        String recipeSha256,
        String failureStage,
        List<String> phaseTrace,
        String actualImageId,
        String actualImagePlatform,
        MultipartFile buildLog,
        MultipartFile archiveLog,
        MultipartFile file,
        boolean scriptSucceeded,
        MultipartFile valuesOutput) throws Exception {
        BuildTaskDo task = buildTaskMapper.findSnapshot(id);
        if (leaseId == null ||
            task == null ||
            !leaseId.equals(task.getLeaseId())) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }
        if ((file != null || scriptSucceeded || valuesOutput != null) &&
            buildTaskMapper.executionPending(id, WorkerLease.token(leaseId))) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }
        boolean replay = pipelineMapper.isReplay(id);
        if (file == null &&
            valuesOutput == null &&
            "CANCELLING".equals(task.getState())) {
            String archive = logCodec.encodeArchive(replay ? null : archiveLog);
            return transactionTemplate.execute(status -> {
                int changed = buildTaskMapper.update(Wrappers.lambdaUpdate(BuildTaskDo.class)
                        .eq(BuildTaskDo::getId, id)
                        .eq(BuildTaskDo::getLeaseId, leaseId)
                        .eq(BuildTaskDo::getState, "CANCELLING")
                        .set(BuildTaskDo::getState, "CANCELLED")
                        .set(BuildTaskDo::getLeaseUntil, null));
                BuildTaskDo cancelled = buildTaskMapper.findSnapshot(id);
                if (cancelled == null ||
                    !leaseId.equals(cancelled.getLeaseId()) ||
                    !"CANCELLED".equals(cancelled.getState())) {
                    throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
                }
                if (changed == 1 && archive != null) {
                    String attempt = WorkerLease.token(leaseId);
                    buildTaskMapper.savePhases(id,
                        List.of(new BuildAttemptPhaseDto(attempt,
                                -1,
                                "attempt-cancelled",
                                -1,
                                Instant.now().toString())));
                    buildTaskMapper.saveLog(id, attempt, null, archive);
                    buildTaskMapper.pruneLogs(id);
                }
                return BuildTaskDto.from(cancelled);
            });
        }
        if (file == null && "CANCELLED".equals(task.getState())) {
            return BuildTaskDto.from(task);
        }
        if ("SUCCEEDED".equals(task.getState()) ||
            "FAILED".equals(task.getState())) {
            return BuildTaskDto.from(task);
        }
        if (!"RUNNING".equals(task.getState()) ||
            task.getLeaseUntil() <= Instant.now().toEpochMilli()) {
            throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
        }

        BuildScriptDto script = buildTaskMapper.script(id);
        boolean scriptTask = script != null;
        boolean applicationOnly = producesApplication(id);
        if ((scriptSucceeded && (!scriptTask || failureStage != null)) ||
            (!scriptTask && valuesOutput != null)) {
            throw invalidTrace();
        }
        Content scriptOutput = scriptTask
            ? scriptFiles.prepare(id, scriptSucceeded, file)
            : null;
        String structured = scriptTask
            ? scriptValues.prepare(id, scriptSucceeded, valuesOutput)
            : null;
        if (recipeSha256 != null &&
            (scriptTask ||
                applicationOnly ||
                file == null ||
                !recipeSha256.matches("[a-f0-9]{64}"))) {
            throw new BuildException(BuildErrorCode.BUILD_RECIPE_DIGEST_INVALID);
        }
        if (failureStage != null &&
            (file != null ||
                "claimed".equals(failureStage) ||
                !BUILD_PHASES.contains(failureStage))) {
            throw new BuildException(BuildErrorCode.BUILD_FAILURE_STAGE_INVALID);
        }
        if ((actualImageId != null &&
                !actualImageId.matches("sha256:[0-9a-f]{64}")) ||
            (actualImagePlatform != null &&
                (actualImageId == null ||
                    !task.getTargetPlatform().equals(actualImagePlatform)))) {
            throw new BuildException(BuildErrorCode.BUILD_IMAGE_EVIDENCE_INVALID);
        }
        List<BuildAttemptPhaseDto> phases = parsePhases(phaseTrace,
            failureStage,
            file != null || scriptSucceeded,
            scriptSucceeded
                ? "report-script"
                : applicationOnly
                  ? "upload-archive"
                  : "upload-spk");
        if ((scriptSucceeded ||
                (applicationOnly && file != null) ||
                (BuildFailureDiagnosis.transientPreparation(failureStage) &&
                    !"source-transient".equals(failureStage))) &&
            phases.isEmpty()) {
            throw invalidTrace();
        }
        if (replay && scriptTask && (file != null || valuesOutput != null)) throw invalidTrace();
        if (replay &&
            scriptSucceeded &&
            !phases
                .stream()
                .map(BuildAttemptPhaseDto::stage)
                .toList()
                .equals(List.of("claimed",
                        "fetch-source",
                        STEP_PREFIX + "1",
                        "report-script",
                        "attempt-succeeded"))) throw invalidTrace();
        String scriptEvidence =
            replay && scriptSucceeded
                ? HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("\0",
                              task.getCommitSha(),
                              task.getTargetPlatform(),
                              script.image(),
                              script.workDirectory(),
                              script.command(),
                              String.join(",", phaseTrace)).getBytes(StandardCharsets.UTF_8)))
                : null;
        if (replay && file != null) {
            List<String> executed = phases
                .stream()
                .map(BuildAttemptPhaseDto::stage)
                .toList();
            if (!executed.contains(applicationOnly ? "archive-application" : "validate-spk")) throw invalidTrace();
            if (!applicationOnly && !executed.contains("assemble-spk")) throw invalidTrace();
            if (pipelineMapper.findTaskArchive(id,
                    BuildClaimDto.APPLICATION_INPUT) != null) {
                if (!executed.contains("prepare-archive")) throw invalidTrace();
                if (task.getGitCredentialId() != null &&
                    usesRepositoryIcon(id) &&
                    !executed.contains("prepare-icon")) throw invalidTrace();
            } else {
                if (task.getGitCredentialId() != null &&
                    !executed.contains("fetch-source")) throw invalidTrace();
                int steps = pipelineMapper.findTaskStages(id).size();
                if (steps == 0 && !executed.contains("build-spk")) throw invalidTrace();
                for (int step = 1; step <= steps; step++) {
                    if (!executed.contains(STEP_PREFIX + step)) throw invalidTrace();
                }
            }
        }
        String output = logCodec.encode(replay ? null : buildLog,
            phases,
            task.getTargetPlatform());
        BuildAttemptLogDetailDto detail =
            output == null
                ? null
                : logCodec.decode(new BuildAttemptLogDto(phases.getFirst().attemptId(),
                          output,
                          false));
        if (file != null) {
            BuildEnvironmentPlan plan =
                replay || task.getPipelineRevisionId() == null
                    ? null
                    : environments.forTask(id);
            if (plan != null) {
                BuildPipelineDo revision =
                    pipelineMapper.findTaskExecutionRevision(id);
                if (revision == null ||
                    !BuildEnvironmentEvidence.permits(plan,
                        pipelineMapper.findTaskStages(id),
                        revision.packageStep(),
                        detail,
                        actualImageId,
                        task.getImage())) {
                    throw new BuildException(BuildErrorCode.BUILD_IMAGE_EVIDENCE_INVALID);
                }
            } else if (actualImageId != null &&
                task.getImage().startsWith("sha256:") &&
                !task.getImage().equals(actualImageId)) {
                throw new BuildException(BuildErrorCode.BUILD_IMAGE_EVIDENCE_INVALID);
            }
        }
        BuildLogMetrics metrics = BuildLogMetrics.summarize(detail,
            file == null && !scriptSucceeded,
            failureStage);
        String archive = logCodec.encodeArchive(replay ? null : archiveLog);
        if (archive != null && phases.isEmpty()) {
            throw new BuildException(BuildErrorCode.BUILD_PHASE_TRACE_INVALID);
        }
        String payloadSha =
            applicationOnly && file != null
                ? saveApplication(file, replay)
                : null;
        try (PreparedSpk prepared = scriptTask || applicationOnly || file == null
                ? null
                : packageStore.prepare(file, effectiveVersion(task))) {
            if (prepared != null) {
                BuildPipelineDo revision =
                    task.getPipelineRevisionId() == null
                        ? null
                        : pipelineMapper.findTaskExecutionRevision(id);
                if (task.getPipelineRevisionId() != null && revision == null) {
                    throw new BuildException(BuildErrorCode.BUILD_PIPELINE_NOT_FOUND);
                }
                if (revision != null &&
                    !BuildPackageInfo.matchesApprovedInfo(prepared.infoContent(),
                        revision.packageInfo(),
                        task.getPackageVersion())) {
                    throw new ArtifactException(ArtifactErrorCode.SPK_BUILD_INFO_MISMATCH);
                }
                if (revision != null &&
                    BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(revision.template())) {
                    AutoVerification.verify(task,
                        prepared,
                        phases,
                        detail,
                        actualImageId,
                        actualImagePlatform);
                }
                BuildUpgradeRehearsal.verify(prepared, revision);
                if (requiresNativePackage(task.getProjectId(), revision)) {
                    BuildPackageInfo.requireNativeDependencies(new String(prepared.infoContent(),
                            StandardCharsets.UTF_8));
                    try {
                        if (SpkInspector.hasContainerConfiguration(prepared.file())) {
                            throw new BuildException(BuildErrorCode.BUILD_NATIVE_CONTAINER_DEPENDENCY);
                        }
                    } catch (IOException exception) {
                        throw new ArtifactException(ArtifactErrorCode.SPK_READ_FAILED,
                            exception);
                    }
                }
            }
            return transactionTemplate.execute(status -> {
                int changed = buildTaskMapper.update(Wrappers.lambdaUpdate(BuildTaskDo.class)
                        .eq(BuildTaskDo::getId, id)
                        .eq(BuildTaskDo::getState, "RUNNING")
                        .eq(BuildTaskDo::getLeaseId, leaseId)
                        .gt(BuildTaskDo::getLeaseUntil,
                            Instant.now().toEpochMilli())
                        .set(BuildTaskDo::getState,
                            prepared != null ||
                                scriptSucceeded ||
                                payloadSha != null
                                ? "SUCCEEDED"
                                : "FAILED")
                        .set(recipeSha256 != null,
                            BuildTaskDo::getRecipeSha256,
                            recipeSha256));
                if (changed == 0) {
                    BuildTaskDo previous = buildTaskMapper.findSnapshot(id);
                    if (previous != null &&
                        leaseId.equals(previous.getLeaseId()) &&
                        List.of("SUCCEEDED", "FAILED").contains(previous.getState())) {
                        return BuildTaskDto.from(previous);
                    }
                    throw new BuildException(BuildErrorCode.BUILD_LEASE_LOST);
                }
                // 先核对包内实际标识，重放记录与普通入库均不能使用已被替代的验收。
                if (prepared != null) trustedBindings.verifyClaim(id,
                    prepared.info().get("package"));
                if (replay &&
                    file != null &&
                    pipelineMapper.attestReplay(id,
                        prepared == null ? payloadSha : prepared.sha256()) != 1) {
                    throw new BuildException(BuildErrorCode.BUILD_REPLAY_REQUIRED);
                }
                if (!replay && payloadSha != null) {
                    pipelineMapper.insertTaskArchive(id,
                        BuildClaimDto.APPLICATION_OUTPUT,
                        payloadSha);
                }
                if (scriptEvidence != null &&
                    pipelineMapper.attestScript(id, scriptEvidence) != 1) {
                    throw new BuildException(BuildErrorCode.BUILD_REPLAY_REQUIRED);
                }
                if (!replay) {
                    scriptFiles.saveOutput(id, scriptOutput);
                    scriptValues.saveOutputs(id, structured);
                }
                if (!replay && prepared != null) {
                    SpkArtifactDto artifact = packageStore.storePrepared(prepared,
                        SpkOriginInput.build(id));
                    buildTaskMapper.update(Wrappers.lambdaUpdate(BuildTaskDo.class)
                            .eq(BuildTaskDo::getId, id)
                            .set(BuildTaskDo::getArtifactId, artifact.getId()));
                }
                if (failureStage != null) {
                    // 旧执行端允许只报取源失败，不可据此认定命令尚未执行。
                    String confirmedStage =
                        "source-transient".equals(failureStage) &&
                        phases.isEmpty()
                            ? "fetch-source"
                            : failureStage;
                    buildTaskMapper.saveFailureStage(id,
                        leaseId,
                        confirmedStage);
                }
                if (!phases.isEmpty()) {
                    buildTaskMapper.savePhases(id, phases);
                }
                if (output != null || archive != null) {
                    buildTaskMapper.saveLog(id,
                        phases.getFirst().attemptId(),
                        output,
                        archive);
                    if (detail != null) {
                        dependencySources.recordTransfers(id,
                            detail.attemptId(),
                            detail.phaseOutputs().get("claimed"));
                    }
                    buildTaskMapper.pruneLogs(id);
                }
                buildTaskMapper.saveLogMetrics(id, metrics);
                if (actualImageId != null) {
                    buildTaskMapper.saveImageEvidence(id,
                        leaseId,
                        actualImageId,
                        actualImagePlatform);
                }
                return BuildTaskDto.from(buildTaskMapper.findSnapshot(id));
            });
        }
    }

    private String saveApplication(MultipartFile file,
        boolean replay) throws IOException {
        try (InputStream content = file.getInputStream()) {
            if (replay) return dependencyArchives.verifyApplication(content,
                file.getSize());
            return dependencyArchives
                .uploadApplication(content, file.getSize())
                .sha256();
        }
    }

    @Override
    public BuildDependencyArchiveDto applicationOutput(String id) {
        String archive = pipelineMapper.findTaskArchive(id,
            BuildClaimDto.APPLICATION_OUTPUT);
        if (archive == null) {
            throw new BuildException(BuildErrorCode.BUILD_DEPENDENCY_INPUT_REQUIRED);
        }
        return dependencyArchives.describe(archive);
    }

    private boolean producesApplication(String id) {
        return (pipelineMapper.findTaskArchive(id,
                BuildClaimDto.APPLICATION_BUILD) != null);
    }

    @Override
    public List<BuildAttemptPhaseDetailDto> phases(String id) {
        if (buildTaskMapper.findSnapshot(id) == null) {
            throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
        }
        return buildTaskMapper.listPhases(id);
    }

    @Override
    public List<BuildAttemptLogDetailDto> logs(String id) {
        if (buildTaskMapper.findSnapshot(id) == null) {
            throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
        }
        return buildTaskMapper
            .listLogs(id)
            .stream()
            .map(logCodec::decode)
            .toList();
    }

    @Override
    public byte[] logArchive(String id, String attempt) {
        String encoded = buildTaskMapper.findLogArchive(id, attempt);
        if (encoded == null) {
            throw new BuildException(BuildErrorCode.BUILD_LOG_ARCHIVE_NOT_FOUND);
        }
        return Base64.getDecoder().decode(encoded);
    }

    private List<BuildAttemptPhaseDto> parsePhases(List<String> trace,
        String failureStage,
        boolean success,
        String finalStage) {
        if (trace == null || trace.isEmpty()) {
            return List.of();
        }
        long endElapsed = -1;
        String last = trace.getLast();
        if (last != null && last.startsWith("attempt-end:")) {
            if (!last.matches("attempt-end:[0-9]{1,8}") || trace.size() == 1) {
                throw invalidTrace();
            }
            endElapsed = Long.parseLong(last.substring("attempt-end:".length()));
            trace = trace.subList(0, trace.size() - 1);
        }
        if (trace.size() > BUILD_PHASES.size()) {
            throw invalidTrace();
        }
        List<BuildAttemptPhaseDto> parsed = new ArrayList<>();
        String attempt = UUID.randomUUID().toString();
        String finished = Instant.now().toString();
        int previous = -1;
        long elapsed = 0;
        for (String item : trace) {
            if (item == null || !item.matches("[a-z0-9-]{1,24}:[0-9]{1,8}")) {
                throw invalidTrace();
            }
            String[] parts = item.split(":", 2);
            int rank = BUILD_PHASES.indexOf(parts[0]);
            long millis = Long.parseLong(parts[1]);
            if (rank <= previous ||
                millis < elapsed ||
                (FAILURE_ONLY.contains(parts[0]) &&
                    !parts[0].equals(failureStage)) ||
                (parsed.isEmpty() && rank != 0)) {
                throw invalidTrace();
            }
            parsed.add(new BuildAttemptPhaseDto(attempt,
                    parsed.size(),
                    parts[0],
                    millis,
                    finished));
            previous = rank;
            elapsed = millis;
        }
        if ((success && !finalStage.equals(parsed.getLast().stage())) ||
            (failureStage != null &&
                !failureStage.equals(parsed.getLast().stage())) ||
            (endElapsed >= 0 && endElapsed < elapsed)) {
            throw invalidTrace();
        }
        // 保存尝试结局，重试或更换租约时仍能读取最后一个阶段的状态。
        parsed.add(new BuildAttemptPhaseDto(attempt,
                -1,
                success ? "attempt-succeeded" : "attempt-failed",
                endElapsed,
                finished));
        return parsed;
    }

    private BuildException invalidTrace() {
        return new BuildException(BuildErrorCode.BUILD_PHASE_TRACE_INVALID);
    }

    private static List<String> buildPhases() {
        List<String> phases = new ArrayList<>(List.of("claimed",
                "fetch-source",
                "source-transient",
                "source-auth",
                "prepare-workspace",
                "prepare-archive",
                "prepare-icon",
                "prepare-toolchain",
                "prepare-dependencies",
                "source-archive",
                "source-integrity",
                "docker-transient",
                "dependency-transient"));
        // 所有可补试的失败阶段必须排在第一条用户命令之前，已执行过命令的轨迹无法通过顺序校验。
        for (int index = 1; index <= BuildPipelineDto.MAX_STEPS; index++) {
            phases.add(STEP_PREFIX + index);
        }
        phases.addAll(List.of("build-spk",
                "check-image",
                "render-icon",
                "assemble-spk",
                "validate-spk",
                "read-recipe-digest",
                "archive-application",
                "upload-spk",
                "upload-archive",
                "report-script",
                "docker-mount",
                "dependency-auth",
                "dependency-missing",
                "dependency-integrity",
                "resource-exhausted"));
        return List.copyOf(phases);
    }

    @Override
    @Transactional
    public BuildTaskDto retry(String id) {
        Instant now = Instant.now();
        BuildTaskDo current = buildTaskMapper.findSnapshot(id);
        if (current == null) {
            throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
        }
        if (!producesApplication(id) &&
            !pipelineMapper.isReplay(id) &&
            !BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(current.getImage())) {
            requireAvailableVersion(current.getProjectId(),
                effectiveVersion(current),
                architecture(revision(current)),
                id,
                now);
        }
        int changed = buildTaskMapper.update(Wrappers.lambdaUpdate(BuildTaskDo.class)
                .eq(BuildTaskDo::getId, id)
                .and(eligible ->
                    eligible
                        .in(BuildTaskDo::getState,
                            "FAILED",
                            "TIMED_OUT",
                            "CANCELLED",
                            "OUTPUT_DELETED")
                        .or(expired ->
                            expired
                                .in(BuildTaskDo::getState,
                                    "RUNNING",
                                    "CANCELLING")
                                .le(BuildTaskDo::getLeaseUntil,
                                    now.toEpochMilli())))
                .isNull(BuildTaskDo::getArtifactId)
                .set(BuildTaskDo::getState, "QUEUED")
                .set(BuildTaskDo::getQueuedAt, now.toString())
                .set(BuildTaskDo::getLeaseId, null)
                .set(BuildTaskDo::getLeaseUntil, null));
        BuildTaskDo task = buildTaskMapper.findSnapshot(id);
        if (task == null) {
            throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
        }
        if (changed == 0) {
            throw new BuildException(BuildErrorCode.BUILD_RETRY_CONFLICT);
        }
        buildTaskMapper.clearAutomaticTask(id);
        return BuildTaskDto.from(task);
    }

    private void requireAvailableVersion(String projectId,
        String version,
        String arch,
        String id,
        Instant now) {
        if (version != null &&
            buildTaskMapper
                .findActiveProjectTasks(projectId, id, now.toEpochMilli())
                .stream()
                .anyMatch(task ->
                        !BuildPipelineDto.AUTO_VERIFY_TEMPLATE.equals(task.getImage()) &&
                        !producesApplication(task.getId()) &&
                        version.equals(effectiveVersion(task)) &&
                        SpkArchitecture.overlaps(arch,
                            architecture(revision(task))))) {
            throw new BuildException(BuildErrorCode.BUILD_PACKAGE_VERSION_BUSY);
        }
    }

    private boolean requiresNativePackage(String projectId,
        BuildPipelineDo revision) {
        return revision == null
            ? !"CONTAINER_ALLOWED".equals(projects.deploymentPolicy(projectId))
            : !"compose".equals(revision.template());
    }

    private BuildPipelineDo revision(BuildTaskDo task) {
        return task.getPipelineRevisionId() == null
            ? null
            : pipelineMapper.findRevision(task.getProjectId(),
                  task.getPipelineRevisionId());
    }

    private String architecture(BuildPipelineDo revision) {
        return revision == null
            ? null
            : BuildPackageInfo.inspect(revision.packageInfo()).get("arch");
    }

    private String effectiveVersion(BuildTaskDo task) {
        if (task.getPackageVersion() != null ||
            task.getPipelineRevisionId() == null) {
            return task.getPackageVersion();
        }
        return effectiveVersion(null,
            pipelineMapper.findRevision(task.getProjectId(),
                task.getPipelineRevisionId()));
    }

    private String effectiveVersion(String override, BuildPipelineDo revision) {
        if (override != null || revision == null) {
            return override;
        }
        try {
            return SpkInspector.inspectInfo(revision.packageInfo()).get("version");
        } catch (InvalidSpkException exception) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_INVALID,
                exception);
        }
    }

    @Override
    @Transactional
    public BuildTaskDto cancel(String id) {
        BuildTaskDto task = requestCancellation(id);
        if (task == null) throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
        if (!List.of("CANCELLING", "CANCELLED").contains(task.state())) {
            throw new BuildException(BuildErrorCode.BUILD_CANCEL_CONFLICT);
        }
        return task;
    }

    @Override
    @Transactional
    public boolean cancelIfActive(String id) {
        BuildTaskDto task = requestCancellation(id);
        return task != null && "CANCELLING".equals(task.state());
    }

    private BuildTaskDto requestCancellation(String id) {
        long now = Instant.now().toEpochMilli();
        int queued = buildTaskMapper.update(Wrappers.lambdaUpdate(BuildTaskDo.class)
                .eq(BuildTaskDo::getId, id)
                .eq(BuildTaskDo::getState, "QUEUED")
                .set(BuildTaskDo::getState, "CANCELLED"));
        if (queued == 0) {
            buildTaskMapper.update(Wrappers.lambdaUpdate(BuildTaskDo.class)
                    .eq(BuildTaskDo::getId, id)
                    .in(BuildTaskDo::getState, "RUNNING", "CANCELLING")
                    .and(lease ->
                        lease
                            .isNull(BuildTaskDo::getLeaseUntil)
                            .or()
                            .le(BuildTaskDo::getLeaseUntil, now))
                    .set(BuildTaskDo::getState, "CANCELLED"));
            buildTaskMapper.update(Wrappers.lambdaUpdate(BuildTaskDo.class)
                    .eq(BuildTaskDo::getId, id)
                    .eq(BuildTaskDo::getState, "RUNNING")
                    .gt(BuildTaskDo::getLeaseUntil, now)
                    .set(BuildTaskDo::getState, "CANCELLING"));
        }
        BuildTaskDo task = buildTaskMapper.findSnapshot(id);
        if (task == null) return null;
        return BuildTaskDto.from(task);
    }
}
