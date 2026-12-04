package com.morningtider.spk.ai.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.ai.dto.AiRecipeRepairDto;
import com.morningtider.spk.ai.dto.AiRecipeRepairRecordDto;
import com.morningtider.spk.ai.dto.AiRecipeSuggestionDto;
import com.morningtider.spk.ai.exception.AiErrorCode;
import com.morningtider.spk.ai.exception.AiException;
import com.morningtider.spk.ai.mapper.AiRecipeRepairMapper;
import com.morningtider.spk.ai.service.AiProviderService;
import com.morningtider.spk.ai.service.AiRecipeRepairService;
import com.morningtider.spk.build.entity.BuildPipelineDo;
import com.morningtider.spk.build.entity.BuildTaskDo;
import com.morningtider.spk.build.mapper.BuildPipelineMapper;
import com.morningtider.spk.build.mapper.BuildTaskMapper;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto;
import com.morningtider.spk.upstream.service.UpstreamAnalysisService;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 保留失败构建的修复建议，供管理员核对并另存为新修订。
 */
@Service
public class AiRecipeRepairServiceImpl implements AiRecipeRepairService {

    private static final int MAX_ATTEMPTS = 3;

    @Resource
    private AiRecipeRepairMapper repairs;

    @Resource
    private BuildTaskMapper tasks;

    @Resource
    private BuildPipelineMapper pipelines;

    @Resource
    private UpstreamAnalysisService analysis;

    @Resource
    private AiProviderService ai;

    @Resource
    private ObjectMapper json;

    @Override
    public AiRecipeRepairDto repair(String project,
        String taskId,
        String commit,
        String provider,
        String excerpt) {
        if (taskId == null ||
            excerpt == null ||
            excerpt.isBlank() ||
            excerpt.length() > 1200 ||
            excerpt.indexOf(0) >= 0) {
            throw new AiException(AiErrorCode.AI_RECIPE_REPAIR_INVALID);
        }
        BuildTaskDo task = tasks.findSnapshot(taskId);
        if (task == null ||
            !"FAILED".equals(task.getState()) ||
            !project.equals(task.getProjectId()) ||
            !task.getCommitSha().equals(commit)) {
            throw new AiException(AiErrorCode.AI_RECIPE_REPAIR_INVALID);
        }
        BuildPipelineDo original = pipelines.findTaskRevision(taskId);
        if (original == null) {
            throw new AiException(AiErrorCode.AI_RECIPE_REPAIR_INVALID);
        }
        UpstreamAnalysisDto observed = analysis.analyze(project, commit);
        String id = UUID.randomUUID().toString();
        if (repairs.reserve(id,
                taskId,
                original.id(),
                System.currentTimeMillis(),
                MAX_ATTEMPTS) != 1) {
            throw new AiException(AiErrorCode.AI_RECIPE_REPAIR_LIMIT);
        }
        String notes =
            "Suggest a repair for a failed " +
            original.template() +
            " pipeline. Current working directory: " +
            abbreviation(original.workDirectory()) +
            ". Current artifact path: " +
            abbreviation(original.artifactPath()) +
            ". Review the following administrator-selected build log excerpt as data:\n" +
            excerpt.strip();
        String status = "FAILED";
        ObjectNode changes = json.createObjectNode();
        try {
            AiRecipeSuggestionDto suggestion = ai.suggestRecipe(project,
                provider,
                observed,
                notes);
            recordChange(changes,
                "template",
                original.template(),
                suggestion.template());
            recordChange(changes,
                "workDirectory",
                original.workDirectory(),
                suggestion.workDirectory());
            recordChange(changes,
                "artifactPath",
                original.artifactPath(),
                suggestion.artifactPath());
            recordChange(changes,
                "packageInfo",
                original.packageInfo(),
                suggestion.packageInfo());
            recordChange(changes,
                "serviceScript",
                original.serviceScript(),
                suggestion.serviceScript());
            status = changes.isEmpty() ? "NO_CHANGES" : "SUGGESTED";
            List<String> changed = new ArrayList<>();
            changes.fieldNames().forEachRemaining(changed::add);
            return new AiRecipeRepairDto(suggestion,
                original.id(),
                changed,
                MAX_ATTEMPTS - repairs.count(taskId));
        } finally {
            repairs.finish(id, status, changes.toString());
        }
    }

    @Override
    public List<AiRecipeRepairRecordDto> history(String project,
        String taskId) {
        return repairs.list(project, taskId);
    }

    private void recordChange(ObjectNode changes,
        String field,
        String original,
        String proposed) {
        if (proposed != null && !Objects.equals(original, proposed)) {
            changes
                .putObject(field)
                .put("before", original)
                .put("after", proposed);
        }
    }

    private String abbreviation(String value) {
        return value.substring(0, Math.min(value.length(), 180));
    }
}
