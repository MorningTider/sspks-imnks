package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.build.entity.BuildAutomationDo;
import com.morningtider.spk.build.mapper.BuildAutomationMapper;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.dto.PlatformWebhookEventDto;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.platform.service.PlatformWebhookService;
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
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 持久化可复用的仓库配置。
 */
@Service
public class UpstreamProjectServiceImpl implements UpstreamProjectService {

    @Resource
    private PlatformWebhookService webhook;

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private BuildAutomationMapper buildAutomation;

    @Resource
    private UpstreamProjectCredentialMapper projectCredentials;

    @Resource
    private GitCredentialService gitCredentials;

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private HttpsGitVersionLookup httpsGit;

    @Resource
    private UpstreamObservationMapper observations;

    @Resource
    private UpstreamFailureMapper failures;

    @Resource
    private PlatformEventService platformEvents;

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
    @Transactional
    public synchronized UpstreamProjectDto save(String id,
        UpstreamProjectDto draft) {
        String name = clean(draft.name());
        String repository = clean(draft.repository());
        String source = clean(draft.source());
        String ref = clean(draft.refName());
        String branch = clean(draft.fallbackBranch());
        if (name.isEmpty() || name.length() > 120) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NAME);
        }
        String credential = clean(draft.credentialId());
        if (usesHttpsGit(repository, credential.isEmpty() ? null : credential)) {
            httpsGit.validate(repository, source, ref);
        } else {
            versions.validate(repository, source, ref, branch);
        }
        if (!credential.isEmpty()) {
            gitCredentials.resolve(credential, repository);
        }
        UpstreamProjectDo project = new UpstreamProjectDo();
        project.setId(id == null ? UUID.randomUUID().toString() : id);
        project.setName(name);
        project.setRepository(repository);
        project.setSource(source);
        project.setRefName("RELEASE".equals(source) ? "" : ref);
        project.setFallbackBranch("FALLBACK".equals(source) ? branch : "");
        UpstreamProjectDo previous =
            id == null ? null : projects.selectById(id);
        if (id == null) {
            projects.insert(project);
        } else if (projects.updateById(project) != 1) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_NOT_FOUND);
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
                !Objects.equals(previousCredential, nextCredential))) {
            pauseBuildAutomation(id);
        }
        return toDto(project);
    }

    @Override
    public UpstreamCandidateDto preview(UpstreamProjectDto draft) {
        String repository = clean(draft.repository());
        String source = clean(draft.source());
        String ref = clean(draft.refName());
        String credential = clean(draft.credentialId());
        if (usesHttpsGit(repository, credential.isEmpty() ? null : credential)) {
            httpsGit.validate(repository, source, ref);
            return httpsGit.lookup(repository,
                source,
                ref,
                credential.isEmpty()
                    ? null
                    : gitCredentials.resolve(credential, repository));
        }
        return versions.preview(repository,
            source,
            ref,
            clean(draft.fallbackBranch()));
    }

    /**
     * 按持久化的版本来源检查候选提交。
     */
    @Override
    public UpstreamCheckDto check(String id) {
        UpstreamProjectDo project = findProject(id);
        String credential = credentialId(id);
        try {
            UpstreamCandidateDto candidate = preview(toDto(project, credential));
            return observe(project, candidate, credential);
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
        if (observation == null ||
            !configurationOf(project, credential).equals(observation.getConfiguration())) {
            return null;
        }
        UpstreamCandidateDto candidate = new UpstreamCandidateDto(observation.getSource(),
            observation.getRefName().isEmpty()
                ? null
                : observation.getRefName(),
            observation.getCommitSha().isEmpty()
                ? null
                : observation.getCommitSha());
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
        String credential) {
        if (!Objects.equals(credential, credentialId(project.getId())) ||
            !project.equals(projects.selectById(project.getId()))) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        String configuration = configurationOf(project, credential);
        UpstreamObservationDo previous = observations.selectById(project.getId());
        String change = classify(candidate, previous, configuration);
        if ("COMMIT_CHANGED".equals(change) &&
            "BRANCH".equals(candidate.source()) &&
            !isFastForward(project.getRepository(),
                credential,
                candidate,
                previous.getCommitSha())) {
            change = "BRANCH_REWRITTEN";
        }
        if (previous != null &&
            (("REFERENCE_CHANGED".equals(change) &&
                !candidate.source().equals(previous.getSource())) ||
                "BRANCH_REWRITTEN".equals(change) ||
                ("COMMIT_CHANGED".equals(change) &&
                    !"BRANCH".equals(candidate.source())))) {
            if (pauseBuildAutomation(project.getId())) {
                platformEvents.record("UPSTREAM",
                    project.getId(),
                    "AUTO_BUILD_PAUSED",
                    null);
            }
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
        if (!"UNCHANGED".equals(change) &&
            (!"NO_CANDIDATE".equals(change) ||
                previous == null ||
                !previous.getCommitSha().isEmpty())) {
            platformEvents.record("UPSTREAM", project.getId(), change, null);
        }
        return new UpstreamCheckDto(candidate, change, next.getCheckedAt());
    }

    private boolean pauseBuildAutomation(String projectId) {
        return (buildAutomation.update(null,
                Wrappers.lambdaUpdate(BuildAutomationDo.class)
                    .eq(BuildAutomationDo::getProjectId, projectId)
                    .eq(BuildAutomationDo::isEnabled, true)
                    .set(BuildAutomationDo::isEnabled, false)) != 0);
    }

    private boolean isFastForward(String repository,
        String credential,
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

    private String configurationOf(UpstreamProjectDo project,
        String credential) {
        String configuration = String.join("\n",
            project.getRepository(),
            project.getSource(),
            project.getRefName(),
            project.getFallbackBranch());
        return credential == null
            ? configuration
            : configuration + "\n" + credential;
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
            project.getRefName(),
            project.getFallbackBranch(),
            credential);
    }
}
