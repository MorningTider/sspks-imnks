package com.morningtider.spk.upstream.service.impl;

import com.morningtider.spk.build.dto.BuildScriptDto;
import com.morningtider.spk.build.service.BuildScriptSyntaxService;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowNodeTemplateDto;
import com.morningtider.spk.upstream.entity.UpstreamWorkflowNodeTemplateDo;
import com.morningtider.spk.upstream.exception.UpstreamErrorCode;
import com.morningtider.spk.upstream.exception.UpstreamException;
import com.morningtider.spk.upstream.mapper.UpstreamWorkflowNodeTemplateMapper;
import com.morningtider.spk.upstream.service.UpstreamWorkflowNodeTemplateService;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 校验并保存节点库中可独立执行的脚本配置。
 */
@Service
public class UpstreamWorkflowNodeTemplateServiceImpl
    implements UpstreamWorkflowNodeTemplateService
{

    @Resource
    private UpstreamWorkflowNodeTemplateMapper templates;

    @Resource
    private BuildScriptSyntaxService syntax;

    @Override
    public List<UpstreamWorkflowNodeTemplateDto> list() {
        return templates.listWithRuntime().stream().map(this::toDto).toList();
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
                item.getRuntime()));
    }
}
