package com.morningtider.spk.upstream.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.dto.BuildScriptValuesDto.Port;
import com.morningtider.spk.build.exception.BuildException;
import com.morningtider.spk.build.service.BuildScriptSyntaxService;
import com.morningtider.spk.upstream.dto.UpstreamAnalysisDto.OnboardingMatch;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto.Contract;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowNodeTemplateDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowNodeTemplateMapper;
import com.morningtider.spk.upstream.service.UpstreamWorkflowNodeTemplateService;
import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 校验并保存节点库中可独立执行的脚本配置。
 */
@Slf4j
@Service
public class UpstreamWorkflowNodeTemplateServiceImpl
    implements UpstreamWorkflowNodeTemplateService
{

    @Resource
    private UpstreamWorkflowNodeTemplateMapper templates;

    @Resource
    private BuildScriptSyntaxService syntax;

    @Resource
    private ObjectMapper json;

    @Override
    public List<UpstreamWorkflowNodeTemplateDto> list() {
        return templates.listWithRuntime().stream().map(this::toDto).toList();
    }

    @Override
    public List<OnboardingMatch> onboardingMatches(Set<String> regularPaths) {
        List<OnboardingMatch> matches = new ArrayList<>();
        for (UpstreamWorkflowNodeTemplateDo item : templates.listWithRuntime()) {
            if (item.getContractJson() == null) continue;
            try {
                OnboardingRules.match(regularPaths, toDto(item)).ifPresent(matches::add);
            } catch (UpstreamException
                | BuildException
                | IllegalStateException invalid) {
                log.warn("忽略节点库中无效的自动接入规则，节点 {}",
                    item.getId());
            }
        }
        return matches;
    }

    @Override
    @Transactional
    public UpstreamWorkflowNodeTemplateDto save(UpstreamWorkflowNodeTemplateDto draft) {
        String name = draft.name() == null ? "" : draft.name().strip();
        if (name.isBlank() ||
            name.length() > 80 ||
            name.chars().anyMatch(Character::isISOControl) ||
            draft.script() == null) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LIBRARY_INVALID);
        }
        BuildScriptDto script = draft.script();
        script.validate();
        syntax.requireValid(script.runtime(), script.command());
        String contractJson =
            draft.contract() == null && draft.id() != null
                ? templates.readContract(draft.id())
                : null;
        Contract contract =
            draft.contract() == null ? decode(contractJson) : draft.contract();
        if (contract != null && contract.onboarding() != null) {
            OnboardingRules.workerScript(script, contract);
        }
        if (draft.contract() != null) {
            contractJson = encode(draft.contract());
        }
        UpstreamWorkflowNodeTemplateDo item =
            new UpstreamWorkflowNodeTemplateDo();
        item.setId(draft.id() == null ? UUID.randomUUID().toString() : draft.id());
        item.setName(name);
        item.setImage(script.image());
        item.setWorkDirectory(script.workDirectory());
        item.setCommand(script.command());
        item.setRuntime(script.runtime());
        if (draft.id() == null) {
            templates.insert(item);
        } else if (templates.updateById(item) != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LIBRARY_NOT_FOUND);
        }
        templates.saveRuntime(item.getId(), script.runtime());
        if (draft.contract() != null) {
            templates.saveContract(item.getId(), contractJson);
        }
        item.setContractJson(contractJson);
        return toDto(item);
    }

    @Override
    public void delete(String id) {
        if (templates.deleteById(id) != 1) {
            throw new UpstreamException(UpstreamErrorCode.WORKFLOW_LIBRARY_NOT_FOUND);
        }
    }

    private UpstreamWorkflowNodeTemplateDto toDto(UpstreamWorkflowNodeTemplateDo item) {
        return new UpstreamWorkflowNodeTemplateDto(item.getId(),
            item.getName(),
            new BuildScriptDto(item.getImage(),
                item.getWorkDirectory(),
                item.getCommand(),
                item.getRuntime()),
            decode(item.getContractJson()));
    }

    private String encode(Contract contract) {
        if (contract.fileInputs().size() > 4 ||
            new HashSet<>(contract.fileInputs()).size() !=
                contract.fileInputs().size() ||
            contract
                .fileInputs()
                .stream()
                .anyMatch(name ->
                        name == null || !name.matches("[a-z][a-z0-9-]{0,31}"))) {
            throw invalidPorts();
        }
        Set<String> inputs = validatePorts(contract.inputs(), true);
        validatePorts(contract.outputs(), false);
        if (!inputs.containsAll(contract.defaults().keySet())) throw invalidPorts();
        for (Port port : contract.inputs()) {
            if (contract.defaults().containsKey(port.name()) &&
                (port.type().reference() ||
                    !port.type().accepts(contract.defaults().get(port.name())))) {
                throw invalidPorts();
            }
        }
        try {
            String serialized = json.writeValueAsString(contract);
            if (serialized.getBytes(StandardCharsets.UTF_8).length > 65_536) {
                throw invalidPorts();
            }
            return serialized;
        } catch (JsonProcessingException failure) {
            throw invalidPorts();
        }
    }

    private Set<String> validatePorts(List<Port> ports, boolean input) {
        if (ports.size() > 16) throw invalidPorts();
        Set<String> names = new HashSet<>();
        for (Port port : ports) {
            if (port == null ||
                port.type() == null ||
                (!input && port.type().reference()) ||
                port.name() == null ||
                !port.name().matches("[a-zA-Z][a-zA-Z0-9_-]{0,31}") ||
                !names.add(port.name())) {
                throw invalidPorts();
            }
        }
        return names;
    }

    private Contract decode(String value) {
        if (value == null) return null;
        try {
            return json.readValue(value, Contract.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法读取自定义节点端口", failure);
        }
    }

    private UpstreamException invalidPorts() {
        return new UpstreamException(UpstreamErrorCode.WORKFLOW_LIBRARY_PORTS_INVALID);
    }
}
