package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.morningtider.spk.auth.service.AdminAccountService;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.upstream.component.UpstreamWorkflowGraph;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowSetupDto;
import com.morningtider.spk.upstream.dto.WorkflowDiscoveryDto;
import com.morningtider.spk.upstream.dto.WorkflowOnboardingDto;
import com.morningtider.spk.upstream.entity.WorkflowDiscoveryDo;
import com.morningtider.spk.upstream.entity.WorkflowOnboardingDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.WorkflowDiscoveryMapper;
import com.morningtider.spk.upstream.mapper.WorkflowOnboardingMapper;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import com.morningtider.spk.upstream.service.WorkflowOnboardingService;
import jakarta.annotation.Resource;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 领取、启用与首跑在同一事务，进程中断后仍可从待处理状态继续。
 */
@Service
public class WorkflowOnboardingServiceImpl
    implements WorkflowOnboardingService
{

    private static final long VALIDITY = Duration.ofMinutes(15).toMillis();

    private record Confirmed(UpstreamProjectDto project,
        String source,
        String ref,
        UpstreamWorkflowSetupDto setup) {}

    @Resource
    private WorkflowOnboardingMapper tasks;

    @Resource
    private WorkflowDiscoveryMapper discoveries;

    @Resource
    private UpstreamAnalysisService analysis;

    @Resource
    private UpstreamWorkflowService workflows;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private WorkflowSnapshots snapshots;

    @Resource
    private AdminAccountService administrators;

    @Resource
    private TransactionTemplate transactions;

    @Override
    @Transactional
    public WorkflowOnboardingDto submit(String project,
        UpstreamWorkflowSetupDto setup,
        String actor) {
        UpstreamWorkflowDto workflow = workflows.configuration(project);
        if (!Objects.equals(workflow.revision(), setup.expectedRevision()) ||
            (workflow.revision() != null &&
                !UpstreamWorkflowGraph.isMonitorOnly(workflow))) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ALREADY_CONFIGURED);
        UpstreamCheckDto current = projects.latestCheck(project);
        if (current == null ||
            setup.commitSha() == null ||
            !setup.commitSha().equals(current.candidate().commitSha())) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        String json = snapshots.write(new Confirmed(projects.read(project),
                current.candidate().source(),
                current.candidate().ref(),
                setup));
        if (json.length() > 1_048_576) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_INVALID);
        WorkflowOnboardingDo task = new WorkflowOnboardingDo(project,
            UUID.randomUUID().toString(),
            actor,
            System.currentTimeMillis(),
            json,
            "PENDING",
            null);
        if (tasks.submit(task) == 0) {
            WorkflowOnboardingDo previous = tasks.read(project);
            if (previous == null ||
                !actor.equals(previous.actor()) ||
                !json.equals(previous.requestJson())) throw new UpstreamException(UpstreamErrorCode.WORKFLOW_ALREADY_CONFIGURED);
        }
        return tasks.receipt(project);
    }

    @Override
    public WorkflowOnboardingDto receipt(String project) {
        return tasks.receipt(project);
    }

    @Override
    public void applyNext() {
        WorkflowOnboardingDo task = tasks.next();
        if (task == null) return;
        try {
            transactions.executeWithoutResult(unused -> {
                if (tasks.claim(task.id()) != 1) return;
                if (System.currentTimeMillis() - task.submittedAt() > VALIDITY) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
                requireAdministrator(task.actor());
                Confirmed request = snapshots.read(task.requestJson(),
                    new TypeReference<Confirmed>() {});
                UpstreamCheckDto current = projects.latestCheck(task.projectId());
                if (current == null ||
                    !request.source().equals(current.candidate().source()) ||
                    !request.ref().equals(current.candidate().ref()) ||
                    !request
                        .setup()
                        .commitSha()
                        .equals(current.candidate().commitSha()) ||
                    !projects.read(task.projectId()).equals(request.project())) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
                workflows.initialize(task.projectId(),
                    request.setup(),
                    task.actor());
                if (tasks.finish(task.id(), null) != 1) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
            });
        } catch (ServiceException rejected) {
            tasks.finish(task.id(), rejected.getMessage());
        } catch (UsernameNotFoundException revoked) {
            tasks.finish(task.id(),
                "提交账号的管理员权限已失效，请重新确认接入。");
        } catch (RuntimeException failure) {
            tasks.finish(task.id(),
                "后台接入失败，配置未启用。请重新检查当前提交和配方。");
        }
    }

    private void requireAdministrator(String actor) {
        UserDetails account = administrators.loadUserByUsername(actor);
        if (!account.isEnabled() ||
            account
                .getAuthorities()
                .stream()
                .noneMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) throw new UsernameNotFoundException("权限已变更");
    }

    @Override
    @Transactional
    public WorkflowDiscoveryDto discover(String project,
        String mode,
        String actor) {
        if (!List.of("auto", "source", "release").contains(mode)) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        UpstreamProjectDto current = projects.read(project);
        if ("WORKSPACE".equals(current.source())) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_INPUT);
        discoveries.submit(new WorkflowDiscoveryDo(project,
                UUID.randomUUID().toString(),
                actor,
                System.currentTimeMillis(),
                snapshots.write(current),
                mode));
        return discoveries.receipt(project);
    }

    @Override
    public WorkflowDiscoveryDto discovery(String project) {
        WorkflowDiscoveryDto receipt = discoveries.receipt(project);
        return receipt == null
            ? new WorkflowDiscoveryDto(null, "IDLE", null, null, 0, null)
            : receipt;
    }

    private void verifyDiscovery(WorkflowDiscoveryDo task) {
        requireAdministrator(task.actor());
        if (!task
                .projectJson()
                .equals(snapshots.write(projects.read(task.projectId())))) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
    }

    @Override
    public void discoverNext() {
        long now = System.currentTimeMillis();
        WorkflowDiscoveryDo task = discoveries.next(now);
        long lease = now + Duration.ofMinutes(5).toMillis();
        if (task == null || discoveries.claim(task.id(), now, lease) != 1) return;
        try {
            if (now - task.submittedAt() > VALIDITY) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
            verifyDiscovery(task);
            String project = task.projectId();
            UpstreamCheckDto checked = projects.check(project);
            verifyDiscovery(task);
            String commit = checked.candidate().commitSha();
            if (commit == null) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
            boolean spk =
                "RELEASE".equals(checked.candidate().source()) &&
                checked
                    .candidate()
                    .assets()
                    .stream()
                    .anyMatch(a ->
                        a
                            .name()
                            .toLowerCase(java.util.Locale.ROOT)
                            .endsWith(".spk"));
            if ("source".equals(task.mode()) ||
                ("auto".equals(task.mode()) && !spk)) {
                analysis.analyze(project, commit);
            }
            verifyDiscovery(task);
            UpstreamCheckDto latest = projects.latestCheck(project);
            if (latest == null ||
                !commit.equals(latest.candidate().commitSha()) ||
                !Objects.equals(checked.candidate().ref(),
                    latest.candidate().ref())) throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
            discoveries.finish(task.id(), lease, commit, null);
        } catch (ServiceException rejected) {
            discoveries.finish(task.id(), lease, null, rejected.getMessage());
        } catch (UsernameNotFoundException revoked) {
            discoveries.finish(task.id(),
                lease,
                null,
                "提交账号的管理员权限已失效，请重新确认接入。");
        } catch (RuntimeException failure) {
            discoveries.finish(task.id(),
                lease,
                null,
                "后台识别失败，请检查仓库与版本来源。");
        }
    }
}
