package com.morningtider.spk.platform.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.platform.dto.GitFetchSettings;
import com.morningtider.spk.platform.dto.ResourceFetchPolicyDto;
import com.morningtider.spk.platform.dto.ResourceFetchSettings;
import com.morningtider.spk.platform.entity.ResourceFetchLayerDo;
import com.morningtider.spk.platform.exception.ResourceFetchErrorCode;
import com.morningtider.spk.platform.exception.ResourceFetchException;
import com.morningtider.spk.platform.mapper.GitFetchSettingsMapper;
import com.morningtider.spk.platform.mapper.ResourceFetchMapper;
import com.morningtider.spk.platform.service.ResourceFetchService;
import jakarta.annotation.Resource;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 服务端按字段合并策略，旧安装在首次保存前沿用原 Git 设置。
 */
@Service
public class ResourceFetchServiceImpl implements ResourceFetchService {

    @Resource
    private ResourceFetchMapper policies;

    @Resource
    private GitFetchSettingsMapper legacy;

    @Resource
    private ObjectMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public ResourceFetchPolicyDto read(String projectId, String nodeId) {
        validateScope(projectId, nodeId);
        return resolve(projectId, nodeId, layer(projectId, nodeId));
    }

    @Override
    @Transactional
    public ResourceFetchPolicyDto save(String projectId,
        String nodeId,
        ResourceFetchSettings overrides) {
        validateScope(projectId, nodeId);
        ObjectNode fields = mapper.valueToTree(overrides);
        ResourceFetchPolicyDto policy = resolve(projectId, nodeId, fields);
        if (!policy.effective().git().isTimeBudgetValid()) {
            throw new ResourceFetchException(ResourceFetchErrorCode.TIME_INVALID);
        }
        if (nodeId == null) {
            checkDescendants(projectId, mapper.valueToTree(policy.effective()));
        }
        if (projectId == null) {
            legacy.update(policy.effective().git());
        }
        if (projectId != null && fields.isEmpty()) {
            policies.clear(projectId, nodeId);
        } else {
            policies.replace(new ResourceFetchLayerDo(projectId, nodeId, fields.toString()));
        }
        return policy;
    }

    @Override
    @Transactional
    public void saveLegacy(GitFetchSettings git) {
        ObjectNode fields = layer(null, null);
        ObjectNode values = mapper.valueToTree(git);
        fields.setAll(values);
        save(null, null, settings(fields));
    }

    @Override
    @Transactional(readOnly = true)
    public ResourceFetchSettings forTask(String projectId, String taskId) {
        String nodeId = policies.taskNode(projectId, taskId);
        return resolve(projectId, nodeId, layer(projectId, nodeId)).effective();
    }

    private void validateScope(String projectId, String nodeId) {
        if ((projectId != null && projectId.isBlank()) ||
            (nodeId != null && (nodeId.isBlank() || projectId == null))) {
            throw new ResourceFetchException(ResourceFetchErrorCode.SCOPE_INVALID);
        }
        if (projectId != null && !policies.exists(projectId, nodeId)) {
            throw new ResourceFetchException(ResourceFetchErrorCode.SCOPE_MISSING);
        }
    }

    private ResourceFetchPolicyDto resolve(String projectId,
        String nodeId,
        ObjectNode fields) {
        ObjectNode values = mapper.valueToTree(ResourceFetchSettings.defaults());
        Map<String, String> sources = new LinkedHashMap<>();
        values
            .fieldNames()
            .forEachRemaining(key -> sources.put(key, "default"));
        if (projectId != null) {
            apply(values, sources, layer(null, null), "global");
        }
        if (nodeId != null) {
            apply(values, sources, layer(projectId, null), "project");
        }
        ResourceFetchSettings inherited = settings(values);
        Map<String, String> inheritedSources = Map.copyOf(sources);
        apply(values,
            sources,
            fields,
            nodeId != null ? "node" : projectId != null ? "project" : "global");
        return new ResourceFetchPolicyDto(settings(fields),
            settings(values),
            inherited,
            sources,
            inheritedSources);
    }

    private void apply(ObjectNode values,
        Map<String, String> sources,
        ObjectNode fields,
        String scope) {
        values.setAll(fields);
        fields.fieldNames().forEachRemaining(key -> sources.put(key, scope));
    }

    private ObjectNode layer(String projectId, String nodeId) {
        String raw = policies.settings(projectId, nodeId);
        if (raw != null) {
            return parse(raw);
        }
        return projectId == null
            ? mapper.valueToTree(legacy.current())
            : mapper.createObjectNode();
    }

    private ObjectNode parse(String raw) {
        try {
            return mapper.readValue(raw, ObjectNode.class);
        } catch (JsonProcessingException exception) {
            throw new ResourceFetchException(ResourceFetchErrorCode.POLICY_INVALID,
                exception);
        }
    }

    private ResourceFetchSettings settings(ObjectNode fields) {
        return mapper.convertValue(fields, ResourceFetchSettings.class);
    }

    /**
     * 一次读取全部受影响的覆盖，防止上级时限变动后出现无法领取的任务。
     */
    private void checkDescendants(String projectId, ObjectNode parent) {
        Map<String, ObjectNode> projects = new HashMap<>();
        for (ResourceFetchLayerDo row : policies.descendants(projectId)) {
            ObjectNode effective = projects
                .getOrDefault(row.projectId(), parent)
                .deepCopy();
            effective.setAll(parse(row.settingsJson()));
            if (!settings(effective).git().isTimeBudgetValid()) {
                throw new ResourceFetchException(ResourceFetchErrorCode.CHILD_CONFLICT);
            }
            if (row.nodeId().isEmpty()) {
                projects.put(row.projectId(), effective);
            }
        }
    }
}
