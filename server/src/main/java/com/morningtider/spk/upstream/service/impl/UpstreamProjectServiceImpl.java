package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.component.BuildTaskDeletion;
import com.morningtider.spk.build.service.impl.BuildAutomationRevocation;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.platform.dto.DeliveryHealth;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.mapper.DeliveryHealthMapper;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
import com.morningtider.spk.upstream.component.WorkflowStagedFiles;
import com.morningtider.spk.upstream.dto.ForgeOriginDto;
import com.morningtider.spk.upstream.dto.ProjectPackageMetadata;
import com.morningtider.spk.upstream.dto.UpstreamAssetDto;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamFailureDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.entity.UpstreamFailureDo;
import com.morningtider.spk.upstream.entity.UpstreamObservationDo;
import com.morningtider.spk.upstream.entity.UpstreamProjectCredentialDo;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamFailureMapper;
import com.morningtider.spk.upstream.mapper.UpstreamObservationMapper;
import com.morningtider.spk.upstream.mapper.UpstreamProjectCredentialMapper;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper.ScheduleRow;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowRunMapper;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.support.ProjectPackageMetadataValidator;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 持久化可复用的仓库配置。
 */
@Service
public class UpstreamProjectServiceImpl implements UpstreamProjectService {

    @Resource
    private DeliveryHealthMapper delivery;

    @Resource
    private ReleaseTracking tracking;

    @Resource
    private PlatformWebhookService webhook;

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private BuildAutomationRevocation buildRevocation;

    @Resource
    private UpstreamProjectCredentialMapper projectCredentials;

    @Resource
    private GitCredentialService gitCredentials;

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private HttpsGitVersionLookup httpsGit;

    @Resource
    private ForgeReleases forges;

    @Resource
    private UpstreamObservationMapper observations;

    @Resource
    private UpstreamFailureMapper failures;

    @Resource
    private PlatformEventService platformEvents;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private UpstreamWorkflowRunMapper runs;

    @Resource
    private WorkflowStagedFiles stagedFiles;

    @Resource
    private BuildTaskDeletion buildTasks;

    @Override
    @Transactional
    public void delete(String id, boolean purgeHistory) {
        if (projects.hasMembers(id)) throw new UpstreamException(UpstreamErrorCode.PROJECT_HAS_WORKFLOWS);
        List<String> runIds = runs.projectRunIds(id);
        if (projects.deleteIdle(id) == 0) {
            if (projects.selectById(id) == null) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NOT_FOUND);
            }
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_DELETE_INELIGIBLE);
        }
        projects.deleteSchedule(id);
        observations.deleteById(id);
        projects.deleteObservationAssets(id);
        failures.delete(Wrappers.<UpstreamFailureDo>lambdaQuery().eq(UpstreamFailureDo::getProjectId,
                id));
        projects.deleteAutomation(id);
        projects.deleteAutomationBaseline(id);
        projects.deleteRecipePolicy(id);
        if (purgeHistory) {
            buildTasks.deleteProjectHistory(id);
            projects.deleteRecipeCalls(id);
            projects.deleteRecipeVersions(id);
            projects.deletePipelineStages(id);
            projects.deletePipelineRevisions(id);
        }
        stagedFiles.delete(runIds);
        platformEvents.record("UPSTREAM", id, "DELETED", null);
    }

    @Override
    @Transactional(readOnly = true)
    public UpstreamProjectDto read(String id) {
        return toDto(findProject(id));
    }

    @Override
    public List<UpstreamProjectDto> list() {
        return projects
            .selectList(Wrappers.<UpstreamProjectDo>lambdaQuery().orderByAsc(UpstreamProjectDo::getName,
                    UpstreamProjectDo::getId))
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<ScheduleRow> schedules(int page,
        int size,
        String keyword,
        String status,
        String projectId,
        boolean platformEnabled,
        String platformZone,
        Long platformNext) {
        String query = keyword.strip();
        long total = projects.countSchedules(query,
            status,
            projectId,
            platformEnabled,
            platformZone,
            platformNext);
        return ListPage.read(page, size, total, (offset, limit) ->
            projects.pageSchedules(query,
                status,
                projectId,
                platformEnabled,
                platformZone,
                platformNext,
                offset,
                limit));
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<UpstreamProjectDto> page(int page,
        int size,
        String keyword,
        String source,
        String policy,
        String kind) {
        String query = keyword.strip();
        long total = projects.countPage(query, source, policy, kind);
        return ListPage.read(page, size, total, (offset, limit) ->
            projects.page(query, source, policy, kind, offset, limit)).map(this::toDto);
    }

    @Override
    @Transactional
    public synchronized UpstreamProjectDto save(String id,
        UpstreamProjectDto draft) {
        String name = clean(draft.name());
        String repository = clean(draft.repository());
        String source = clean(draft.source());
        String ref = clean(draft.refName());
        String branch = clean(draft.fallbackBranch());
        UpstreamProjectDo previous =
            id == null ? null : projects.selectById(id);
        if ("RELEASE".equals(source)) {
            ref =
                draft.releaseTagPrefix() == null &&
                previous != null &&
                source.equals(previous.getSource())
                    ? previous.getRefName()
                    : clean(draft.releaseTagPrefix());
        }
        if (name.isEmpty() || name.length() > UpstreamProjectDto.MAX_NAME_LENGTH) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NAME);
        }
        String deploymentPolicy = draft.deploymentPolicy();
        if (deploymentPolicy != null &&
            !deploymentPolicy.matches("NATIVE_PREFERRED|NATIVE_ONLY|CONTAINER_ALLOWED")) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        String credential = clean(draft.credentialId());
        String api = apiCredential(draft, repository, credential);
        boolean previousPrereleases =
            id != null && Boolean.TRUE.equals(projects.includePrereleases(id));
        boolean includePrereleases =
            draft.includePrereleases() == null
                ? previousPrereleases
                : draft.includePrereleases();
        String previousSuffix =
            id == null ? "" : clean(projects.releaseAssetSuffix(id));
        String assetSuffix =
            draft.releaseAssetSuffix() == null
                ? previousSuffix
                : clean(draft.releaseAssetSuffix()).toLowerCase(Locale.ROOT);
        boolean workspace = UpstreamCandidateDto.WORKSPACE.equals(source);
        if (previous != null &&
            workspace !=
                UpstreamCandidateDto.WORKSPACE.equals(previous.getSource())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        if (workspace) {
            if (!repository.isEmpty() ||
                !credential.isEmpty() ||
                !ref.isEmpty() ||
                !branch.isEmpty() ||
                includePrereleases ||
                !assetSuffix.isEmpty()) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
            }
        } else {
            requireReleaseSupport(repository,
                source,
                credential,
                includePrereleases,
                assetSuffix);
            if (usesHttpsGit(repository,
                    credential.isEmpty() ? null : credential)) {
                if ("TAG".equals(source) || "BRANCH".equals(source)) httpsGit.validate(repository, source, ref);
                else forges.validate(repository,
                    source,
                    ref,
                    branch,
                    includePrereleases || !assetSuffix.isEmpty(),
                    !credential.isEmpty());
            } else {
                versions.validate(repository, source, ref, branch);
            }
            if (!credential.isEmpty()) {
                gitCredentials.resolve(credential, repository);
            }
        }
        if (api != null) gitCredentials.resolveGithubApi(api);
        String parentId = clean(draft.parentId());
        if (!parentId.isEmpty()) {
            if (!workspace ||
                projects.parentId(parentId) != null ||
                (id != null && !parentId.equals(projects.parentId(id)))) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
            }
            findProject(parentId);
        }
        UpstreamProjectDo project = new UpstreamProjectDo();
        project.setId(id == null ? UUID.randomUUID().toString() : id);
        project.setName(name);
        project.setRepository(repository);
        project.setSource(source);
        project.setRefName(ref);
        project.setFallbackBranch("FALLBACK".equals(source) ? branch : "");
        if (draft.packageMetadata() != null) {
            ProjectPackageMetadata metadata =
                ProjectPackageMetadataValidator.validate(draft.packageMetadata());
            project.setPackageDeveloper(metadata.developer());
            project.setPackageDeveloperUrl(metadata.developerUrl());
            project.setPackagePublisher(metadata.publisher());
            project.setPackageIconPath(metadata.iconPath());
            project.setPackageIconUpload(metadata.iconUpload());
        } else if (previous != null) {
            project.setPackageDeveloper(previous.getPackageDeveloper());
            project.setPackageDeveloperUrl(previous.getPackageDeveloperUrl());
            project.setPackagePublisher(previous.getPackagePublisher());
            project.setPackageIconPath(previous.getPackageIconPath());
            project.setPackageIconUpload(previous.getPackageIconUpload());
        }
        if (id == null) {
            projects.insert(project);
            if (!parentId.isEmpty()) projects.attach(project.getId(), parentId);
        } else if (projects.updateById(project) != 1) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NOT_FOUND);
        }
        if (includePrereleases != previousPrereleases) {
            projects.savePrereleasePolicy(project.getId(), includePrereleases);
        }
        if (!assetSuffix.equals(previousSuffix)) {
            projects.saveReleaseAssetSuffix(project.getId(), assetSuffix);
        }
        String previousPolicy = projects.deploymentPolicy(project.getId());
        if (deploymentPolicy != null) {
            projects.saveDeploymentPolicy(project.getId(), deploymentPolicy);
        }
        String previousApi = projectCredentials.githubCredential(project.getId());
        if (!Objects.equals(previousApi, api)) {
            observations.deleteById(project.getId());
            if (api == null) projectCredentials.unbindGithub(project.getId());
            else projectCredentials.bindGithub(project.getId(), api);
        }
        String previousCredential = credentialId(project.getId());
        String nextCredential = credential.isEmpty() ? null : credential;
        if (!Objects.equals(previousCredential, nextCredential)) {
            projectCredentials.deleteById(project.getId());
            observations.deleteById(project.getId());
            if (nextCredential != null) {
                UpstreamProjectCredentialDo binding =
                    new UpstreamProjectCredentialDo();
                binding.setProjectId(project.getId());
                binding.setCredentialId(nextCredential);
                projectCredentials.insert(binding);
            }
        }
        if (previous != null &&
            (!previous.getRepository().equals(project.getRepository()) ||
                !previous.getSource().equals(project.getSource()) ||
                !previous.getRefName().equals(project.getRefName()) ||
                !previous
                    .getFallbackBranch()
                    .equals(project.getFallbackBranch()) ||
                !Objects.equals(previousCredential, nextCredential) ||
                !Objects.equals(previousApi, api) ||
                includePrereleases != previousPrereleases ||
                !assetSuffix.equals(previousSuffix) ||
                (deploymentPolicy != null &&
                    !deploymentPolicy.equals(Objects.requireNonNullElse(previousPolicy,
                            "NATIVE_PREFERRED"))))) {
            buildRevocation.pause(id);
            // 仅部署偏好变化无需重置历史版本。
            if (!previous.getRepository().equals(repository) ||
                !previous.getSource().equals(source) ||
                !previous.getRefName().equals(project.getRefName()) ||
                includePrereleases != previousPrereleases ||
                !assetSuffix.equals(previousSuffix)) tracking.reset(project);
        }
        return toDto(project);
    }

    @Override
    public UpstreamCandidateDto preview(UpstreamProjectDto draft) {
        String repository = clean(draft.repository());
        String source = clean(draft.source());
        String ref = clean(draft.refName());
        String credential = clean(draft.credentialId());
        String api = apiCredential(draft, repository, credential);
        boolean includePrereleases = Boolean.TRUE.equals(draft.includePrereleases());
        if ("RELEASE".equals(source)) {
            ref = clean(draft.releaseTagPrefix());
        }
        String assetSuffix = clean(draft.releaseAssetSuffix()).toLowerCase(Locale.ROOT);
        requireReleaseSupport(repository,
            source,
            credential,
            includePrereleases,
            assetSuffix);
        String branch = clean(draft.fallbackBranch());
        if ("DEFAULT_BRANCH".equals(source) &&
            (!ref.isEmpty() || !branch.isEmpty())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        UpstreamCandidateDto candidate;
        if (usesHttpsGit(repository, credential.isEmpty() ? null : credential)) {
            if ("DEFAULT_BRANCH".equals(source)) {
                httpsGit.validate(repository, "BRANCH", "HEAD");
                return httpsGit.defaultBranch(repository,
                    credential.isEmpty()
                        ? null
                        : gitCredentials.resolve(credential, repository));
            }
            if ("TAG".equals(source) || "BRANCH".equals(source)) {
                httpsGit.validate(repository, source, ref);
                return httpsGit.lookup(repository,
                    source,
                    ref,
                    credential.isEmpty()
                        ? null
                        : gitCredentials.resolve(credential, repository));
            }
            GitForge protocol = forges.validate(repository,
                source,
                ref,
                branch,
                includePrereleases || !assetSuffix.isEmpty(),
                !credential.isEmpty());
            candidate = forges.preview(protocol,
                repository,
                source,
                ref,
                branch,
                includePrereleases,
                credential.isEmpty()
                    ? null
                    : gitCredentials.resolve(credential, repository));
        } else candidate =
            api != null
                ? versions.preview(repository,
                      source,
                      ref,
                      branch,
                      includePrereleases,
                      api)
                : includePrereleases
                  ? versions.previewWithPrereleases(repository,
                        source,
                        ref,
                        branch)
                  : versions.preview(repository, source, ref, branch);
        if (assetSuffix.isEmpty()) {
            return candidate;
        }
        List<UpstreamAssetDto> matching = ReleaseSpkSelector.filter(candidate,
            assetSuffix);
        return new UpstreamCandidateDto(candidate.source(),
            candidate.ref(),
            candidate.commitSha(),
            matching);
    }

    /**
     * 按持久化的版本来源检查候选提交。
     */
    @Override
    public UpstreamCheckDto check(String id, BooleanSupplier current) {
        UpstreamProjectDo project = findProject(id);
        if (UpstreamCandidateDto.WORKSPACE.equals(project.getSource())) {
            return new UpstreamCheckDto(UpstreamCandidateDto.workspace(),
                "UNCHANGED",
                Instant.now().toString(),
                "",
                null);
        }
        String credential = credentialId(id);
        try {
            UpstreamProjectDto settings = toDto(project, credential);
            String protocol = protocolRevision(project, credential);
            UpstreamCandidateDto candidate = preview(settings);
            return transactions.execute(status -> {
                if (!current.getAsBoolean()) {
                    return new UpstreamCheckDto(candidate,
                        "SUPERSEDED",
                        Instant.now().toString());
                }
                if (!protocol.equals(protocolRevision(project, credential))) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
                return observe(project,
                    candidate,
                    credential,
                    settings.githubCredentialId(),
                    Boolean.TRUE.equals(settings.includePrereleases()),
                    settings.releaseAssetSuffix());
            });
        } catch (ServiceException exception) {
            recordFailure(id, exception);
            throw exception;
        }
    }

    /**
     * 读取与当前查询参数相匹配的成功检测结果。
     */
    @Override
    public synchronized UpstreamCheckDto latestCheck(String id) {
        UpstreamProjectDo project = findProject(id);
        UpstreamObservationDo observation = observations.selectById(id);
        String credential = credentialId(id);
        if (credential != null) {
            gitCredentials.resolve(credential, project.getRepository());
        }
        String api = projectCredentials.githubCredential(id);
        if (api != null) gitCredentials.resolveGithubApi(api);
        if (observation == null ||
            !configurationOf(project,
                credential,
                api,
                Boolean.TRUE.equals(projects.includePrereleases(id)),
                clean(projects.releaseAssetSuffix(id))).equals(observation.getConfiguration())) {
            return null;
        }
        UpstreamCandidateDto candidate = new UpstreamCandidateDto(observation.getSource(),
            observation.getRefName().isEmpty()
                ? null
                : observation.getRefName(),
            observation.getCommitSha().isEmpty()
                ? null
                : observation.getCommitSha(),
            readAssets(observations.assetSnapshot(id)));
        return new UpstreamCheckDto(candidate,
            null,
            observation.getCheckedAt(),
            project.getRepository(),
            credential);
    }

    /**
     * 查询最近 20 条检测失败记录。
     */
    @Override
    public List<UpstreamFailureDto> recentFailures(String id) {
        findProject(id);
        return failures
            .selectList(Wrappers.<UpstreamFailureDo>lambdaQuery()
                    .eq(UpstreamFailureDo::getProjectId, id)
                    .orderByDesc(UpstreamFailureDo::getOccurredAt,
                        UpstreamFailureDo::getId)
                    .last("LIMIT 20"))
            .stream()
            .map(failure ->
                new UpstreamFailureDto(failure.getId(),
                    failure.getErrorCode(),
                    failure.getMessage(),
                    Instant.ofEpochMilli(failure.getOccurredAt()).toString()))
            .toList();
    }

    private void recordFailure(String id, ServiceException exception) {
        UpstreamFailureDo failure = new UpstreamFailureDo();
        failure.setId(UUID.randomUUID().toString());
        failure.setProjectId(id);
        failure.setErrorCode(exception.getErrorCode());
        failure.setMessage(exception.getMessage());
        failure.setOccurredAt(Instant.now().toEpochMilli());
        failures.insert(failure);
        webhook.enqueue(new PlatformWebhookEventDto(failure.getId(),
                "UPSTREAM",
                id,
                "FAILED",
                failure.getErrorCode(),
                failure.getOccurredAt()));
    }

    private UpstreamProjectDo findProject(String id) {
        UpstreamProjectDo project = projects.selectById(id);
        if (project == null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NOT_FOUND);
        }
        return project;
    }

    /**
     * 串行写入成功结果，失败查询由调用方处理并保留此前结果。
     */
    private synchronized UpstreamCheckDto observe(UpstreamProjectDo project,
        UpstreamCandidateDto candidate,
        String credential,
        String api,
        boolean includePrereleases,
        String assetSuffix) {
        if (!Objects.equals(api,
                projectCredentials.githubCredential(project.getId())) ||
            !Objects.equals(credential, credentialId(project.getId())) ||
            !assetSuffix.equals(clean(projects.releaseAssetSuffix(project.getId()))) ||
            includePrereleases !=
                Boolean.TRUE.equals(projects.includePrereleases(project.getId())) ||
            !project.equals(projects.selectById(project.getId()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        String configuration = configurationOf(project,
            credential,
            api,
            includePrereleases,
            assetSuffix);
        UpstreamObservationDo previous = observations.selectById(project.getId());
        String change = classify(candidate, previous, configuration);
        String previousAssets = observations.assetSnapshot(project.getId());
        List<UpstreamAssetDto> currentAssets = orderedAssets(candidate.assets());
        if ("UNCHANGED".equals(change) &&
            "RELEASE".equals(candidate.source()) &&
            previousAssets != null &&
            !ReleaseTracking.assetIdentity(readAssets(previousAssets)).equals(ReleaseTracking.assetIdentity(currentAssets))) {
            change = "RELEASE_ASSETS_CHANGED";
        }
        if ("COMMIT_CHANGED".equals(change) &&
            "BRANCH".equals(candidate.source()) &&
            !isFastForward(project.getRepository(),
                credential,
                api,
                candidate,
                previous.getCommitSha())) {
            change = "BRANCH_REWRITTEN";
        }
        if ("REFERENCE_CHANGED".equals(change) &&
            candidate.source().equals(previous.getSource()) &&
            GitVersions.isVersionDecrease(candidate.source(),
                "RELEASE".equals(project.getSource()) ||
                    "LATEST_TAG".equals(project.getSource())
                    ? project.getRefName()
                    : "",
                previous.getRefName(),
                candidate.ref())) {
            change = "VERSION_DECREASED";
        }
        boolean anomalous =
            previous != null &&
            (("REFERENCE_CHANGED".equals(change) &&
                !candidate.source().equals(previous.getSource())) ||
                "BRANCH_REWRITTEN".equals(change) ||
                "VERSION_DECREASED".equals(change) ||
                "RELEASE_ASSETS_CHANGED".equals(change) ||
                ("NO_CANDIDATE".equals(change) &&
                    !previous.getCommitSha().isEmpty()) ||
                ("COMMIT_CHANGED".equals(change) &&
                    !"BRANCH".equals(candidate.source())));
        boolean managed = tracking.observe(project, candidate);
        if (anomalous) {
            buildRevocation.pause(project.getId());
        }
        if (candidate.commitSha() != null &&
            !"UNCHANGED".equals(change) &&
            ((anomalous && !managed) || delivery.held(project.getId()))) {
            delivery.hold(new DeliveryHealth.Hold(project.getId(),
                    project.getName(),
                    UUID.randomUUID().toString(),
                    change,
                    previous == null ? "" : previous.getRefName(),
                    previous == null ? "" : previous.getCommitSha(),
                    candidate.ref() == null ? "" : candidate.ref(),
                    candidate.commitSha(),
                    System.currentTimeMillis()));
        }
        UpstreamObservationDo next = new UpstreamObservationDo();
        next.setId(project.getId());
        next.setConfiguration(configuration);
        next.setSource(candidate.source());
        next.setRefName(candidate.ref() == null ? "" : candidate.ref());
        next.setCommitSha(candidate.commitSha() == null ? "" : candidate.commitSha());
        next.setCheckedAt(Instant.now().toString());
        if (previous == null) {
            observations.insert(next);
        } else {
            observations.updateById(next);
        }
        observations.saveAssetSnapshot(project.getId(),
            writeAssets(currentAssets));
        if (!"UNCHANGED".equals(change) &&
            (!"NO_CANDIDATE".equals(change) ||
                previous == null ||
                !previous.getCommitSha().isEmpty())) {
            platformEvents.record("UPSTREAM", project.getId(), change, null);
        }
        return new UpstreamCheckDto(candidate,
            change,
            next.getCheckedAt(),
            project.getRepository(),
            credential);
    }

    private List<UpstreamAssetDto> readAssets(String snapshot) {
        if (snapshot == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(snapshot,
                new TypeReference<List<UpstreamAssetDto>>() {});
        } catch (JsonProcessingException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                exception);
        }
    }

    private List<UpstreamAssetDto> orderedAssets(List<UpstreamAssetDto> assets) {
        return assets
            .stream()
            .sorted(Comparator.comparing(UpstreamAssetDto::name)
                    .thenComparing(UpstreamAssetDto::downloadUrl)
                    .thenComparing(UpstreamAssetDto::digest,
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                    .thenComparingLong(UpstreamAssetDto::size)
                    .thenComparing(UpstreamAssetDto::revision))
            .toList();
    }

    private String writeAssets(List<UpstreamAssetDto> assets) {
        try {
            return objectMapper.writeValueAsString(assets);
        } catch (JsonProcessingException exception) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_UNAVAILABLE,
                exception);
        }
    }

    private boolean isFastForward(String repository,
        String credential,
        String api,
        UpstreamCandidateDto candidate,
        String previous) {
        if (usesHttpsGit(repository, credential)) {
            return httpsGit.isFastForward(repository,
                candidate.ref(),
                previous,
                candidate.commitSha(),
                credential == null
                    ? null
                    : gitCredentials.resolve(credential, repository));
        }
        if (api != null) return versions.isFastForward(repository,
            previous,
            candidate.commitSha(),
            api);
        return versions.isFastForward(repository,
            previous,
            candidate.commitSha());
    }

    /**
     * 将固定提交的变化与来源或引用变化分开，供发布策略后续处理。
     */
    // prettier-ignore
    private String classify(UpstreamCandidateDto candidate
            , UpstreamObservationDo previous
            , String configuration) {
        if (candidate.commitSha() == null) return "NO_CANDIDATE";
        if (previous == null || previous.getCommitSha().isEmpty()
                || !configuration.equals(previous.getConfiguration())) return "FIRST_SEEN";
        if (!candidate.source().equals(previous.getSource())
                || !candidate.ref().equals(previous.getRefName())) return "REFERENCE_CHANGED";
        return candidate.commitSha().equals(previous.getCommitSha()) ? "UNCHANGED" : "COMMIT_CHANGED";
    }

    private String protocolRevision(UpstreamProjectDo project,
        String credential) {
        if (credential != null ||
            !usesHttpsGit(project.getRepository(), null) ||
            !("RELEASE".equals(project.getSource()) ||
                "FALLBACK".equals(project.getSource()))) return "";
        ForgeOriginDto selection = forges.selection(project.getRepository());
        return "\nforge=" + selection.provider() + "@" + selection.revision();
    }

    private String configurationOf(UpstreamProjectDo project,
        String credential,
        String api,
        boolean includePrereleases,
        String assetSuffix) {
        String configuration = String.join("\n",
            project.getRepository(),
            project.getSource(),
            project.getRefName(),
            project.getFallbackBranch());
        configuration += protocolRevision(project, credential);
        if (api != null) configuration += "\ngithub-api=" + api;
        if (!assetSuffix.isEmpty()) {
            configuration += "\nasset-suffix=" + assetSuffix;
        }
        if (includePrereleases) {
            return configuration + "\ninclude-prereleases";
        }
        return credential == null
            ? configuration
            : configuration + "\n" + credential;
    }

    private void requireReleaseSupport(String repository,
        String source,
        String credential,
        boolean includePrereleases,
        String assetSuffix) {
        if ((includePrereleases || !assetSuffix.isEmpty()) &&
            (!credential.isEmpty() ||
                !("RELEASE".equals(source) || "FALLBACK".equals(source)))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        if (!assetSuffix.isEmpty() && !ReleaseSpkSelector.valid(assetSuffix)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
    }

    private String apiCredential(UpstreamProjectDto draft,
        String repository,
        String git) {
        String api = clean(draft.githubCredentialId());
        if (api.isEmpty()) return null;
        if (!git.isEmpty() || !repository.startsWith("https://github.com/")) {
            throw new UpstreamException(UpstreamErrorCode.GITHUB_CREDENTIAL_PURPOSE);
        }
        return api;
    }

    private boolean usesHttpsGit(String repository, String credential) {
        return (credential != null || !repository.startsWith("https://github.com/"));
    }

    private String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private String credentialId(String projectId) {
        UpstreamProjectCredentialDo binding = projectCredentials.selectById(projectId);
        return binding == null ? null : binding.getCredentialId();
    }

    private UpstreamProjectDto toDto(UpstreamProjectDo project) {
        return toDto(project, credentialId(project.getId()));
    }

    private UpstreamProjectDto toDto(UpstreamProjectDo project,
        String credential) {
        return new UpstreamProjectDto(project.getId(),
            project.getName(),
            project.getRepository(),
            project.getSource(),
            "RELEASE".equals(project.getSource()) ? "" : project.getRefName(),
            project.getFallbackBranch(),
            credential,
            projects.deploymentPolicy(project.getId()),
            Boolean.TRUE.equals(projects.includePrereleases(project.getId())),
            "RELEASE".equals(project.getSource()) ? project.getRefName() : "",
            clean(projects.releaseAssetSuffix(project.getId())),
            new ProjectPackageMetadata(clean(project.getPackageDeveloper()),
                clean(project.getPackageDeveloperUrl()),
                clean(project.getPackagePublisher()),
                clean(project.getPackageIconPath()),
                clean(project.getPackageIconUpload())),
            projects.parentId(project.getId()),
            projects.parentName(project.getId()),
            projectCredentials.githubCredential(project.getId()));
    }
}
