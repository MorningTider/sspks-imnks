package com.morningtider.spk.upstream.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.common.component.PlatformErrorCode;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamFailureDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.entity.UpstreamFailureDo;
import com.morningtider.spk.upstream.entity.UpstreamObservationDo;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import com.morningtider.spk.upstream.mapper.UpstreamFailureMapper;
import com.morningtider.spk.upstream.mapper.UpstreamObservationMapper;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 持久化可复用的仓库配置。
 */
@Service
public class UpstreamProjectServiceImpl implements UpstreamProjectService {

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private UpstreamVersionService versions;

    @Resource
    private UpstreamObservationMapper observations;

    @Resource
    private UpstreamFailureMapper failures;

    @Override
    public List<UpstreamProjectDto> list() {
        return projects
            .selectList(
                Wrappers.<UpstreamProjectDo>lambdaQuery().orderByAsc(
                    UpstreamProjectDo::getName,
                    UpstreamProjectDo::getId
                )
            )
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    public synchronized UpstreamProjectDto save(
        String id,
        UpstreamProjectDto draft
    ) {
        String name = clean(draft.name());
        String repository = clean(draft.repository());
        String source = clean(draft.source());
        String ref = clean(draft.refName());
        String branch = clean(draft.fallbackBranch());
        if (name.isEmpty() || name.length() > 120) {
            throw new ServiceException(PlatformErrorCode.UPSTREAM_PROJECT_NAME);
        }
        versions.validate(repository, source, ref, branch);
        UpstreamProjectDo project = new UpstreamProjectDo();
        project.setId(id == null ? UUID.randomUUID().toString() : id);
        project.setName(name);
        project.setRepository(repository);
        project.setSource(source);
        project.setRefName("RELEASE".equals(source) ? "" : ref);
        project.setFallbackBranch("FALLBACK".equals(source) ? branch : "");
        if (id == null) {
            projects.insert(project);
        } else if (projects.updateById(project) != 1) {
            throw new ServiceException(
                PlatformErrorCode.UPSTREAM_PROJECT_NOT_FOUND
            );
        }
        return toDto(project);
    }

    /**
     * 按持久化的版本来源检查候选提交。
     */
    @Override
    public UpstreamCheckDto check(String id) {
        UpstreamProjectDo project = findProject(id);
        UpstreamCandidateDto candidate;
        try {
            candidate = versions.preview(
                project.getRepository(),
                project.getSource(),
                project.getRefName(),
                project.getFallbackBranch()
            );
        } catch (ServiceException exception) {
            recordFailure(id, exception);
            throw exception;
        }
        return observe(project, candidate);
    }

    /**
     * 读取与当前查询参数相匹配的成功检测结果。
     */
    @Override
    public synchronized UpstreamCheckDto latestCheck(String id) {
        UpstreamProjectDo project = findProject(id);
        UpstreamObservationDo observation = observations.selectById(id);
        if (
            observation == null ||
            !configurationOf(project).equals(observation.getConfiguration())
        ) {
            return null;
        }
        UpstreamCandidateDto candidate = new UpstreamCandidateDto(
            observation.getSource(),
            observation.getRefName().isEmpty()
                ? null
                : observation.getRefName(),
            observation.getCommitSha().isEmpty()
                ? null
                : observation.getCommitSha()
        );
        return new UpstreamCheckDto(
            candidate,
            null,
            observation.getCheckedAt(),
            project.getRepository()
        );
    }

    /**
     * 查询最近 20 条检测失败记录。
     */
    @Override
    public List<UpstreamFailureDto> recentFailures(String id) {
        findProject(id);
        return failures
            .selectList(
                Wrappers.<UpstreamFailureDo>lambdaQuery()
                    .eq(UpstreamFailureDo::getProjectId, id)
                    .orderByDesc(
                        UpstreamFailureDo::getOccurredAt,
                        UpstreamFailureDo::getId
                    )
                    .last("LIMIT 20")
            )
            .stream()
            .map(failure ->
                new UpstreamFailureDto(
                    failure.getId(),
                    failure.getErrorCode(),
                    failure.getMessage(),
                    Instant.ofEpochMilli(failure.getOccurredAt()).toString()
                )
            )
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
    }

    private UpstreamProjectDo findProject(String id) {
        UpstreamProjectDo project = projects.selectById(id);
        if (project == null) {
            throw new ServiceException(
                PlatformErrorCode.UPSTREAM_PROJECT_NOT_FOUND
            );
        }
        return project;
    }

    /**
     * 串行写入成功结果，失败查询由调用方处理并保留此前结果。
     */
    private synchronized UpstreamCheckDto observe(
        UpstreamProjectDo project,
        UpstreamCandidateDto candidate
    ) {
        if (!project.equals(projects.selectById(project.getId()))) {
            throw new ServiceException(
                PlatformErrorCode.UPSTREAM_PROJECT_CHANGED
            );
        }
        String configuration = configurationOf(project);
        UpstreamObservationDo previous = observations.selectById(
            project.getId()
        );
        String change = classify(candidate, previous, configuration);
        UpstreamObservationDo next = new UpstreamObservationDo();
        next.setId(project.getId());
        next.setConfiguration(configuration);
        next.setSource(candidate.source());
        next.setRefName(candidate.ref() == null ? "" : candidate.ref());
        next.setCommitSha(
            candidate.commitSha() == null ? "" : candidate.commitSha()
        );
        next.setCheckedAt(Instant.now().toString());
        if (previous == null) {
            observations.insert(next);
        } else {
            observations.updateById(next);
        }
        return new UpstreamCheckDto(candidate, change, next.getCheckedAt());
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

    private String configurationOf(UpstreamProjectDo project) {
        return String.join(
            "\n",
            project.getRepository(),
            project.getSource(),
            project.getRefName(),
            project.getFallbackBranch()
        );
    }

    private String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private UpstreamProjectDto toDto(UpstreamProjectDo project) {
        return new UpstreamProjectDto(
            project.getId(),
            project.getName(),
            project.getRepository(),
            project.getSource(),
            project.getRefName(),
            project.getFallbackBranch()
        );
    }
}
