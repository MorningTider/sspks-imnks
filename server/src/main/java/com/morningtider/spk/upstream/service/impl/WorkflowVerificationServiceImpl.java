package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.service.BuildPipelineService;
import com.morningtider.spk.upstream.dto.UpstreamCandidateDto;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Run;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.WorkflowVerificationService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 先解析远程提交，再在同一事务写入项目、只读配方、编排和运行快照。
 * 重复启用、并发编辑或创建失败都不能覆盖既有编排。
 */
@Service
public class WorkflowVerificationServiceImpl
    implements WorkflowVerificationService
{

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private HttpsGitVersionLookup git;

    @Resource
    private BuildPipelineService pipelines;

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private WorkflowDefinitions definitions;

    @Resource
    private WorkflowQueueing queue;

    @Resource
    private WorkflowQueries queries;

    @Resource
    private TransactionTemplate transactions;

    @Override
    public Started create(String address, String actor) {
        requireRepository(address);
        String repository = address.replaceFirst("/$", "");
        UpstreamCheckDto checked = lookup(repository, null, null);
        String name = repository
            .substring("https://github.com/".length())
            .replaceFirst("[.]git$", "");
        UpstreamProjectDto draft = new UpstreamProjectDto(null,
            name.substring(0,
                Math.min(name.length(), UpstreamProjectDto.MAX_NAME_LENGTH)),
            repository,
            "BRANCH",
            checked.candidate().ref(),
            "",
            null,
            "NATIVE_ONLY",
            false,
            "",
            "",
            null);
        return transactions.execute(status -> {
            UpstreamProjectDto project = projects.save(null, draft);
            return new Started(project.id(),
                install(project.id(), checked, actor));
        });
    }

    @Override
    public Run enable(String projectId, String actor) {
        requireEmpty(projectId);
        UpstreamProjectDto project = projects.read(projectId);
        UpstreamCheckDto checked = check(project);
        return transactions.execute(status -> {
            if (!project.equals(projects.read(projectId))) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
            }
            return install(projectId, checked, actor);
        });
    }

    private void requireEmpty(String projectId) {
        if (workflows.selectById(projectId) != null) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
    }

    private Run install(String projectId,
        UpstreamCheckDto checked,
        String actor) {
        requireEmpty(projectId);
        BuildPipelineDto recipe = pipelines.approveVerification(projectId,
            actor);
        definitions.save(projectId,
            new UpstreamWorkflowDto(false,
                null,
                List.of(new Step(Kind.RESOURCE, "GIT"),
                    new Step(Kind.BUILD_SPK, recipe.id()))),
            actor);
        return queries.toRun(queue.enqueue(workflows.selectById(projectId),
                checked,
                UUID.randomUUID().toString(),
                null,
                "MANUAL"));
    }

    private static void requireRepository(String repository) {
        if (!BuildPipelineDto.supportsVerificationRepository(repository)) {
            throw new UpstreamException(UpstreamErrorCode.GIT_REPOSITORY_INVALID);
        }
    }

    /** 远端查询期间项目或编排发生变化时，禁止将旧提交与新配置混合入队。 */
    Run restart(UpstreamWorkflowDo workflow,
        String executionId,
        String trigger) {
        String projectId = workflow.getProjectId();
        UpstreamProjectDto project = projects.read(projectId);
        UpstreamCheckDto checked = check(project);
        return transactions.execute(status -> {
            if (!workflow.equals(workflows.selectById(projectId)) ||
                !project.equals(projects.read(projectId))) {
                throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
            }
            return queries.toRun(queue.enqueue(workflow, checked, executionId, null, trigger));
        });
    }

    private UpstreamCheckDto check(UpstreamProjectDto project) {
        requireRepository(project.repository());
        if (project.credentialId() != null ||
            project.githubCredentialId() != null ||
            !List.of("BRANCH", "TAG").contains(project.source())) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        }
        return lookup(project.repository(),
            project.source(),
            project.refName());
    }

    private UpstreamCheckDto lookup(String repository,
        String source,
        String ref) {
        for (int attempt = 1; ; attempt++) {
            try {
                UpstreamCandidateDto candidate =
                    source == null
                        ? git.defaultBranch(repository, null)
                        : git.lookup(repository, source, ref, null);
                if (candidate.commitSha() == null) {
                    throw new UpstreamException(UpstreamErrorCode.WORKFLOW_NO_CANDIDATE);
                }
                return new UpstreamCheckDto(candidate,
                    null,
                    Instant.now().toString(),
                    repository,
                    null);
            } catch (UpstreamException failure) {
                if (attempt >= 3 ||
                    Thread.currentThread().isInterrupted() ||
                    !UpstreamErrorCode.GIT_REPOSITORY_LOOKUP_FAILED.getCode().equals(failure.getErrorCode())) {
                    throw failure;
                }
            }
        }
    }
}
