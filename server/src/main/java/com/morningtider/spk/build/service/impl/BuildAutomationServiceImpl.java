package com.morningtider.spk.build.service.impl;

import com.morningtider.spk.artifact.component.PublicationTargets;
import com.morningtider.spk.artifact.dto.PublicationTargetDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.build.dto.BuildAutomationDto;
import com.morningtider.spk.build.dto.BuildTaskDto;
import com.morningtider.spk.build.entity.BuildAutomationDo;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildAutomationMapper;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.service.BuildAutomationService;
import com.morningtider.spk.build.service.BuildTaskService;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.upstream.dto.UpstreamCheckDto;
import com.morningtider.spk.upstream.mapper.UpstreamProjectMapper;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 对已启用项目分配递增 SPK 构建修订号，并将草稿构建入队。
 */
@Service
public class BuildAutomationServiceImpl implements BuildAutomationService {

    @Resource
    private BuildAutomationMapper automation;

    @Resource
    private UpstreamProjectMapper projects;

    @Resource
    private BuildPipelineMapper pipelines;

    @Resource
    private BuildTaskService tasks;

    @Resource
    private PlatformEventService events;

    @Resource
    private PackageStore packages;

    @Resource
    private PublicationTargets targets;

    @Resource
    private BuildTaskMapper taskRecords;

    @Resource
    private BuildAutomationRevocation revocations;

    @Resource
    private UpstreamProjectService upstream;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Override
    public BuildAutomationDto settings(String project) {
        requireProject(project);
        BuildAutomationDo row = automation.selectById(project);
        return row == null
            ? new BuildAutomationDto(false, null, null, 1, null, true, false)
            : toDto(row);
    }

    @Override
    @Transactional
    public BuildAutomationDto save(String project,
        BuildAutomationDto input,
        boolean redistributionConfirmed) {
        BuildAutomationDto current = settings(project);
        BuildAutomationDo row = automation.selectById(project);
        if (!input.enabled()) {
            revocations.pause(project);
            return new BuildAutomationDto(false,
                current.pipelineRevisionId(),
                current.versionBase(),
                current.nextRevision(),
                null,
                current.buildFirstCandidate(),
                current.keepLatestQueued());
        }
        if (input.pipelineRevisionId() == null ||
            input.versionBase() == null ||
            !input
                .versionBase()
                .matches("[0-9]{1,10}(?:[.][0-9]{1,10}){1,5}") ||
            input.nextRevision() < 1 ||
            input.nextRevision() > 999999999 ||
            (input.versionBase().equals(current.versionBase()) &&
                input.nextRevision() < current.nextRevision())) {
            throw new BuildException(BuildErrorCode.BUILD_AUTOMATION_INVALID);
        }
        BuildPipelineDo pipeline = pipelines.findRevision(project,
            input.pipelineRevisionId());
        if (pipeline == null || pipeline.approvedBy() == null) {
            throw new BuildException(BuildErrorCode.BUILD_PIPELINE_APPROVAL_REQUIRED);
        }
        if ("package".equals(pipeline.template()) ||
            pipeline.packageInfo().isBlank()) {
            throw new BuildException(BuildErrorCode.BUILD_AUTOMATION_INVALID);
        }
        Map<String, String> info = BuildPackageInfo.inspect(pipeline.packageInfo());
        BuildPackageInfo.requireConfiguredTarget(info);
        targets.requireSelection(input.publishTarget(),
            input.publishFirmware(),
            current.publishTarget());
        if (input.publishTarget() != null) {
            BuildPackageInfo.requireAcceptanceTarget(info,
                input.publishFirmware(),
                input.publishTarget().machine());
        } else if (input.publishFirmware() != null) {
            BuildPackageInfo.requireAcceptanceTarget(info,
                input.publishFirmware());
        }
        if ("compose".equals(pipeline.template()) &&
            !"CONTAINER_ALLOWED".equals(projects.deploymentPolicy(project))) {
            throw new BuildException(BuildErrorCode.BUILD_COMPOSE_CONFIGURATION_REQUIRED);
        }
        if (input.publishFirmware() != null &&
            (!redistributionConfirmed ||
                (input.publishTarget() == null &&
                    !input
                        .publishFirmware()
                        .matches("7[.][0-9]{1,3}-[0-9]{1,10}")))) {
            throw new BuildException(BuildErrorCode.BUILD_AUTOMATION_PUBLISH_INVALID);
        }
        if (input.publishFirmware() != null &&
            !packages.advancesPublishedVersion(info.get("package"),
                input.versionBase() + "-" + input.nextRevision())) {
            throw new BuildException(BuildErrorCode.BUILD_AUTOMATION_PUBLISH_VERSION);
        }
        boolean creating = row == null;
        if (!creating &&
            (!current.enabled() ||
                !input
                    .pipelineRevisionId()
                    .equals(current.pipelineRevisionId()) ||
                !input.versionBase().equals(current.versionBase()))) {
            revocations.revokeTasks(project);
        }
        if (creating) {
            row = new BuildAutomationDo();
            row.setProjectId(project);
        }
        row.setEnabled(true);
        row.setPipelineRevisionId(input.pipelineRevisionId());
        row.setVersionBase(input.versionBase());
        row.setNextRevision(input.nextRevision());
        if (creating) {
            automation.insert(row);
        } else {
            automation.updateById(row);
        }
        boolean buildFirst =
            input.buildFirstCandidate() == null
                ? current.buildFirstCandidate()
                : input.buildFirstCandidate();
        if (buildFirst) {
            automation.clearBaseline(project);
        } else if (!current.enabled() || current.buildFirstCandidate()) {
            automation.resetBaseline(project);
        }
        if (input.publishFirmware() == null) {
            automation.disablePublish(project);
        } else {
            automation.enablePublish(project, input.publishFirmware());
        }
        targets.saveBuild(project, input.publishTarget());
        if (input.keepLatestQueued() != null) {
            automation.saveQueuePolicy(project, input.keepLatestQueued());
        }
        return toDto(row);
    }

    @Override
    public void queue(String project, UpstreamCheckDto checked) {
        String run = transactionTemplate.execute(status ->
            queueOrFindLatest(project, checked));
        if (run != null) {
            tryPublish(project, checked, run);
        }
    }

    private String queueOrFindLatest(String project, UpstreamCheckDto checked) {
        String commit = checked.candidate().commitSha();
        if (commit == null) {
            return null;
        }
        BuildAutomationDo row = automation.selectById(project);
        if (row == null ||
            !row.isEnabled() ||
            !isCurrentCandidate(project, checked)) {
            return null;
        }
        String baseline = automation.baseline(project);
        if ("".equals(baseline)) {
            automation.recordBaseline(project, commit);
            events.record("UPSTREAM",
                project,
                "AUTO_BUILD_BASELINE_RECORDED",
                null);
            return null;
        }
        if (commit.equals(baseline)) {
            return null;
        }
        String run = automation.findRun(project,
            row.getPipelineRevisionId(),
            commit);
        BuildTaskDo existing =
            run == null ? null : taskRecords.findSnapshot(run);
        if (matchesBuildInput(existing, checked) &&
            existing.getPackageVersion() != null &&
            existing.getPackageVersion().startsWith(row.getVersionBase() + "-")) {
            if (matchesSource(existing, checked)) {
                return run.equals(automation.latestRun(project, row.getPipelineRevisionId()))
                    ? run
                    : null;
            }
            if (List.of("QUEUED", "RUNNING", "SUCCEEDED").contains(existing.getState())) {
                return null;
            }
        }
        if (row.getNextRevision() > 999999999) {
            throw new BuildException(BuildErrorCode.BUILD_AUTOMATION_INVALID);
        }
        String version = row.getVersionBase() + "-" + row.getNextRevision();
        BuildTaskDto task = tasks.enqueueForAutomation(project,
            commit,
            row.getPipelineRevisionId(),
            version);
        automation.saveRun(project,
            row.getPipelineRevisionId(),
            commit,
            task.id());
        if (Boolean.TRUE.equals(automation.keepLatestQueued(project)) &&
            automation.supersedeQueued(project, task.id()) > 0) {
            events.record("UPSTREAM", project, "AUTO_BUILD_SUPERSEDED", null);
        }
        row.setNextRevision(row.getNextRevision() + 1);
        automation.updateById(row);
        events.record("UPSTREAM", project, "AUTO_BUILD_QUEUED", null);
        return null;
    }

    private void tryPublish(String project,
        UpstreamCheckDto checked,
        String taskId) {
        String firmware = automation.publishFirmware(project);
        if (firmware == null) {
            return;
        }
        BuildTaskDo task = taskRecords.findSnapshot(taskId);
        if (!matchesSource(task, checked) ||
            !Boolean.TRUE.equals(task.getAutomaticTask()) ||
            !"SUCCEEDED".equals(task.getState()) ||
            task.getArtifactId() == null) {
            return;
        }
        String artifactId = task.getArtifactId();
        if (!isCurrentCandidate(project, checked) ||
            !taskRecords.passedReleaseChecks(taskId, artifactId)) {
            return;
        }
        PublicationTargetDto target = targets.build(project);
        if (packages.publishVerified(artifactId,
                firmware,
                target,
                "upstream-build-sync",
                () ->
                    Objects.equals(target, targets.build(project)) &&
                    publicationStillAllowed(project,
                        checked,
                        taskId,
                        artifactId,
                        firmware))) {
            events.record("UPSTREAM", project, "AUTO_BUILD_PUBLISHED", null);
        }
    }

    private boolean publicationStillAllowed(String project,
        UpstreamCheckDto checked,
        String taskId,
        String artifactId,
        String firmware) {
        BuildAutomationDo configuration = automation.selectById(project);
        BuildTaskDo task = taskRecords.findSnapshot(taskId);
        return (configuration != null &&
            configuration.isEnabled() &&
            firmware.equals(automation.publishFirmware(project)) &&
            taskId.equals(automation.latestRun(project,
                    configuration.getPipelineRevisionId())) &&
            matchesSource(task, checked) &&
            Boolean.TRUE.equals(task.getAutomaticTask()) &&
            taskRecords.passedReleaseChecks(taskId, artifactId) &&
            isCurrentCandidate(project, checked));
    }

    private boolean isCurrentCandidate(String project,
        UpstreamCheckDto checked) {
        UpstreamCheckDto latest = upstream.latestCheck(project);
        return (latest != null &&
            Objects.equals(checked.checkedAt(), latest.checkedAt()) &&
            Objects.equals(checked.repository(), latest.repository()) &&
            Objects.equals(checked.credentialId(), latest.credentialId()) &&
            Objects.equals(checked.candidate().commitSha(),
                latest.candidate().commitSha()) &&
            Objects.equals(checked.candidate().source(),
                latest.candidate().source()) &&
            Objects.equals(checked.candidate().ref(), latest.candidate().ref()));
    }

    private boolean matchesSource(BuildTaskDo task, UpstreamCheckDto checked) {
        return (matchesBuildInput(task, checked) &&
            Objects.equals(task.getSource(), checked.candidate().source()) &&
            Objects.equals(task.getRefName(), checked.candidate().ref()));
    }

    private boolean matchesBuildInput(BuildTaskDo task,
        UpstreamCheckDto checked) {
        return (task != null &&
            Objects.equals(task.getRepository(), checked.repository()) &&
            Objects.equals(task.getCommitSha(),
                checked.candidate().commitSha()) &&
            Objects.equals(task.getGitCredentialId(), checked.credentialId()));
    }

    private void requireProject(String project) {
        if (projects.selectById(project) == null) {
            throw new BuildException(BuildErrorCode.BUILD_INPUT);
        }
    }

    private BuildAutomationDto toDto(BuildAutomationDo row) {
        return new BuildAutomationDto(row.isEnabled(),
            row.getPipelineRevisionId(),
            row.getVersionBase(),
            row.getNextRevision(),
            row.isEnabled()
                ? automation.publishFirmware(row.getProjectId())
                : null,
            automation.baseline(row.getProjectId()) == null,
            Boolean.TRUE.equals(automation.keepLatestQueued(row.getProjectId())),
            row.isEnabled() ? targets.build(row.getProjectId()) : null);
    }
}
