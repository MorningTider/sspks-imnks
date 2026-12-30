package com.morningtider.spk.build.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto;
import com.morningtider.spk.build.dto.BuildAttemptLogDetailDto.ImageEvidence;
import com.morningtider.spk.build.dto.BuildAttemptLogDto;
import com.morningtider.spk.build.dto.BuildAttemptPhaseDetailDto;
import com.morningtider.spk.build.dto.BuildClaimDto;
import com.morningtider.spk.build.dto.BuildPipelineDto;
import com.morningtider.spk.build.dto.BuildPipelineStageDto;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.ProjectEnvironmentDto;
import com.morningtider.spk.build.dto.ProjectEnvironmentDto.Location;
import com.morningtider.spk.build.dto.ProjectEnvironmentDto.Step;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.exception.BuildErrorCode;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.build.service.ProjectEnvironmentService;
import com.morningtider.spk.build.support.BuildAttemptLogCodec;
import com.morningtider.spk.build.support.BuildEnvironmentEvidence;
import com.morningtider.spk.build.toolchain.ToolchainCatalog;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 按同一任务和同一次尝试对照原始配方、已保存的提交声明和执行器证据。
 */
@Service
public class ProjectEnvironmentServiceImpl
    implements ProjectEnvironmentService
{

    // 仅提取 Worker 在工具准备阶段打印的公开基础镜像或纯摘要。构建命令、日志和仓库地址均不回传。
    private static final Pattern BASE = Pattern.compile("^[^\\r\\n]{1,500}: pinned base ((?:(?:(?:docker\\.io/)?library/)?[a-z0-9-]+(?::[\\w.-]+)?@)?sha256:[a-f0-9]{64})$");
    private static final Pattern VERIFIED = Pattern.compile("Verified ([a-z][a-z0-9_-]{0,24}) (\\d{1,8}(?:\\.\\d{1,8}){0,3})");

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private BuildPipelineMapper pipelines;

    @Resource
    private BuildAttemptLogCodec codec;

    @Resource
    private ObjectMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public ProjectEnvironmentDto read(String taskId) {
        BuildTaskDo task = tasks.findSnapshot(taskId);
        if (task == null) throw new BuildException(BuildErrorCode.BUILD_TASK_NOT_FOUND);
        boolean packageOnly =
            pipelines.findTaskArchive(taskId,
                BuildClaimDto.APPLICATION_INPUT) != null;
        UpstreamAnalysisDto report = packageOnly ? null : analysis(task);
        List<Location> locations =
            report == null
                ? List.of()
                : report
                      .buildLocations()
                      .stream()
                      .map(location ->
                          new Location(location.workDirectory(),
                              location.templates() == null
                                  ? List.of()
                                  : location.templates(),
                              location.tools()))
                      .toList();

        // 先确定最近一次阶段记录。该次日志已清理时不能回退到前一次的成功记录。
        BuildAttemptPhaseDetailDto attempt = tasks
            .listPhases(taskId)
            .stream()
            .findFirst()
            .orElse(null);
        BuildAttemptLogDto preview =
            attempt == null
                ? null
                : tasks.attemptPreview(taskId, attempt.attemptId());
        BuildAttemptLogDetailDto log =
            preview == null ? null : codec.decode(preview);
        List<Step> steps = packageOnly ? List.of() : steps(task, log);
        String preparation =
            log == null
                ? ""
                : log.phaseOutputs().getOrDefault("prepare-toolchain", "");
        List<String> bases = preparation
            .lines()
            .map(BASE::matcher)
            .filter(Matcher::matches)
            .map(match -> match.group(1))
            .distinct()
            .toList();
        return new ProjectEnvironmentDto(taskId,
            task.getCommitSha(),
            task.getPipelineRevisionId(),
            attempt == null ? null : attempt.attemptId(),
            attempt == null ? null : attempt.finishedAt(),
            report != null,
            report != null && report.analysisTruncated(),
            locations,
            steps,
            bases,
            preparation.contains(": dynamic or unpinned base, no digest inferred."),
            packageOnly,
            BuildEnvironmentEvidence.events(preparation, log));
    }

    private UpstreamAnalysisDto analysis(BuildTaskDo task) {
        String json = tasks.matchingAnalysis(task.getId());
        if (json == null) return null;
        try {
            UpstreamAnalysisDto report = mapper.readValue(json,
                UpstreamAnalysisDto.class);
            return report != null &&
                task.getCommitSha().equals(report.commitSha()) &&
                report.buildLocations() != null
                ? report
                : null;
        } catch (JsonProcessingException error) {
            // 无法还原旧格式时只展示配方和本次运行记录。
            return null;
        }
    }

    private List<Step> steps(BuildTaskDo task, BuildAttemptLogDetailDto log) {
        if (task.getPipelineRevisionId() == null) {
            BuildScriptDto script = tasks.script(task.getId());
            if (script == null) {
                return List.of(step("内置构建",
                        ".",
                        "内置配方",
                        null,
                        null,
                        task.getImage(),
                        log,
                        "build-spk"));
            }
            return List.of(step("独立脚本",
                    script.workDirectory(),
                    script.runtime(),
                    null,
                    null,
                    script.image(),
                    log,
                    "custom-stage-1"));
        }
        List<BuildPipelineStageDto> stages = pipelines.findStages(task.getPipelineRevisionId());
        List<Step> result = new ArrayList<>();
        int position = 1;
        for (BuildPipelineStageDto stage : stages) {
            result.add(step(stage.name(),
                    stage.workDirectory(),
                    stage.executor(),
                    stage.autoToolchain(),
                    stage.toolchainLock(),
                    stage.image(),
                    log,
                    "custom-stage-" + position++));
        }
        // 早期配方先执行自定义步骤，再用修订指定的镜像执行独立的 build-spk。
        BuildPipelineDo revision = pipelines.findTaskRevision(task.getId());
        if (revision.schemaVersion() < BuildPipelineDto.STEP_SCHEMA_VERSION) {
            result.add(step("构建套件",
                    revision.workDirectory(),
                    revision.template(),
                    null,
                    null,
                    revision.image(),
                    log,
                    "build-spk"));
        }
        return result;
    }

    private static Step step(String name,
        String directory,
        String executor,
        String template,
        String lock,
        String image,
        BuildAttemptLogDetailDto log,
        String phase) {
        ImageEvidence actual =
            log == null ? null : log.phaseImages().get(phase);
        Map<String, String> versions = new LinkedHashMap<>();
        // 工程脚本本身也能输出文本。仅列出与本步骤版本锁吻合的日志行，且与容器 ID 分开标注。
        if (template != null &&
            log != null &&
            (!template.startsWith("preset:") ||
                template.startsWith("preset:custom:"))) {
            Map<String, String> pins = ToolchainCatalog.versions(lock);
            log.phaseOutputs()
                .getOrDefault(phase, "")
                .lines()
                .map(VERIFIED::matcher)
                .filter(Matcher::matches)
                .forEach(match -> {
                    String tool = match.group(1);
                    String version = match.group(2);
                    if (!version.contains(".") &&
                        !template.startsWith("preset:custom:")) return;
                    String required = pins.get(tool);
                    if (required != null &&
                        (version.equals(required) ||
                            (version.startsWith(required + ".") &&
                                (!template.startsWith("preset:custom:") ||
                                    required
                                        .chars()
                                        .filter(c -> c == '.')
                                        .count() < 2)))) {
                        versions.putIfAbsent(tool, version);
                    }
                });
        }
        return new Step(name,
            directory,
            executor,
            template,
            lock,
            image,
            actual == null ? null : actual.actualImageId(),
            actual == null ? null : actual.actualImagePlatform(),
            versions);
    }
}
