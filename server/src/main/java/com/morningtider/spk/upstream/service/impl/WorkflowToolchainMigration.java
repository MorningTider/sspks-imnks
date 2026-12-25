package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Kind;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowMapper;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 只为审批后的等价应用构建配方延续调度历史。切换和回退都生成新的流程修订。
 */
@Component
class WorkflowToolchainMigration {

    @Resource
    private UpstreamWorkflowMapper workflows;

    @Resource
    private BuildPipelineMapper pipelines;

    @Resource
    private WorkflowSnapshots snapshots;

    /**
     * 仅替换当前流程的直接应用构建节点。由编排服务统一提交步骤和迁移记录。
     *
     * @param projectId 项目标识
     * @param expectedRevision 读取时的流程修订
     * @param fromRevision 当前配方
     * @param toRevision 目标配方
     * @param actor 管理员账号
     */
    void replace(String projectId,
        String expectedRevision,
        String fromRevision,
        String toRevision,
        String actor) {
        UpstreamWorkflowDo current = workflows.selectById(projectId);
        if (current == null || !current.getRevision().equals(expectedRevision)) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        BuildPipelineDo from = approved(projectId, fromRevision);
        BuildPipelineDo to = approved(projectId, toRevision);
        if (from.schemaVersion() >= BuildPipelineDto.SCRIPT_TOOLS &&
            workflows.reversesToolchainMigration(projectId,
                expectedRevision,
                fromRevision,
                toRevision)) {
            verifyLocks(to, from);
        } else {
            verifyLocks(from, to);
        }
        List<Step> steps = new ArrayList<>(snapshots.readSteps(current.getStepsJson()));
        boolean matched = false;
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            if (step.kind() != Kind.BUILD_APPLICATION) continue;
            // 已有节点绑定目标时，反向替换会同时改动该节点。
            if (toRevision.equals(step.value())) throw invalid();
            if (!fromRevision.equals(step.value())) continue;
            if (step.settings() != null &&
                (!step.settings().variants().isEmpty() ||
                    step.settings().fallbackRevision() != null)) throw invalid();
            steps.set(i,
                WorkflowAdaptation.rebind(step, toRevision, step.settings()));
            matched = true;
        }
        if (!matched) throw invalid();
        String revision = UUID.randomUUID().toString();
        if (workflows.migrateSteps(current, revision, snapshots.write(steps)) !=
            1) {
            throw new UpstreamException(UpstreamErrorCode.UPSTREAM_PROJECT_CHANGED);
        }
        workflows.recordToolchainMigration(current,
            revision,
            fromRevision,
            toRevision,
            actor,
            System.currentTimeMillis());
    }

    private BuildPipelineDo approved(String projectId, String revision) {
        BuildPipelineDo recipe = pipelines.findRevision(projectId, revision);
        if (recipe == null ||
            recipe.approvedBy() == null ||
            recipe.packageStep() == null) throw invalid();
        return recipe;
    }

    /** 重新构造可接受的配方。字段增加时必须显式决定是否允许改变。 */
    private void verifyLocks(BuildPipelineDo base, BuildPipelineDo target) {
        if (base.schemaVersion() < BuildPipelineDto.STEP_SCHEMA_VERSION ||
            base.schemaVersion() >= BuildPipelineDto.AUTOMATIC_TOOLS) throw invalid();
        List<BuildPipelineStageDto> before = pipelines.findStages(base.id());
        List<BuildPipelineStageDto> after = pipelines.findStages(target.id());
        boolean buildkit = before
            .stream()
            .anyMatch(step -> "buildkit-shell".equals(step.executor()));
        if (before.size() != after.size() ||
            after.stream().noneMatch(ToolchainCatalog::usesClientTools)) {
            throw invalid();
        }
        BuildPipelineDo expected = new BuildPipelineDo(target.id(),
            base.projectId(),
            base.template(),
            base.image(),
            base.workDirectory(),
            base.artifactPath(),
            base.packageInfo(),
            base.serviceScript(),
            target.approvedBy(),
            base.preUpgrade(),
            base.postUpgrade(),
            base.cleanupAfterUpgrade(),
            base.upgradePaths(),
            base.healthPort(),
            base.healthPath(),
            base.upgradeRulesJson(),
            base.packageStep(),
            buildkit
                ? BuildPipelineDto.BUILDKIT_TOOLS
                : BuildPipelineDto.SCRIPT_TOOLS,
            base.packageIcon(),
            base.packageInfoSource());
        if (!expected.equals(target)) throw invalid();
        for (int i = 0; i < before.size(); i++) {
            BuildPipelineStageDto stage = after.get(i);
            if (!ToolchainCatalog.validPin(stage) ||
                (stage.autoToolchain() != null &&
                    !ToolchainCatalog.usesClientTools(stage)) ||
                !before.get(i).equals(withoutLock(stage))) throw invalid();
        }
    }

    private BuildPipelineStageDto withoutLock(BuildPipelineStageDto stage) {
        return new BuildPipelineStageDto(stage.name(),
            stage.image(),
            stage.workDirectory(),
            stage.command(),
            stage.artifactPath(),
            stage.executor(),
            stage.stepKey(),
            stage.inputSteps(),
            stage.dependencyArchiveSha256(),
            stage.dependencyInput(),
            stage.timeoutSeconds(),
            stage.cpuPercent(),
            stage.memoryMiB(),
            stage.pids(),
            stage.tmpMiB(),
            stage.fileMiB());
    }

    private UpstreamException invalid() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_TOOLCHAIN_MIGRATION);
    }
}
