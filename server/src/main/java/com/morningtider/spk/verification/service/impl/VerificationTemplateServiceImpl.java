package com.morningtider.spk.verification.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.verification.dto.VerificationTemplateDto;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import com.morningtider.spk.verification.exception.VerificationErrorCode;
import com.morningtider.spk.verification.exception.VerificationException;
import com.morningtider.spk.verification.mapper.VerificationMapper;
import com.morningtider.spk.verification.mapper.VerificationTemplateMapper;
import com.morningtider.spk.verification.mapper.VerificationTemplateMapper.Template;
import com.morningtider.spk.verification.service.VerificationTemplateService;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 保存与审批复用同一版本的隔离策略校验器，已生效项目始终执行独立快照。
 */
@Service
public class VerificationTemplateServiceImpl
    implements VerificationTemplateService
{

    @Resource
    private VerificationTemplateMapper templates;

    @Resource
    private VerificationMapper records;

    @Resource
    private ObjectMapper mapper;

    @Resource
    private VerificationTool tool;

    @Override
    public List<VerificationTemplateDto> list() {
        return templates.list().stream().map(this::dto).toList();
    }

    @Override
    public VerificationTemplateDto read(String id, long revision) {
        Template found = templates.find(id, revision);
        if (found == null) throw new VerificationException(VerificationErrorCode.TEMPLATE_MISSING);
        return dto(found);
    }

    @Override
    public VerificationTemplateDto save(String id,
        long revision,
        String name,
        JsonNode policy,
        String actor) {
        if ((id == null) != (revision == 0) || revision == Long.MAX_VALUE) throw new VerificationException(VerificationErrorCode.TEMPLATE_CHANGED);
        validate(policy);
        Template draft = new Template(id == null ? UUID.randomUUID().toString() : id,
            revision + 1,
            name.strip(),
            actor,
            System.currentTimeMillis(),
            null,
            null,
            policy.toString());
        if (templates.append(draft) != 1) throw new VerificationException(VerificationErrorCode.TEMPLATE_CHANGED);
        return dto(draft);
    }

    @Override
    public VerificationTemplateDto approve(String id,
        long revision,
        String actor) {
        VerificationTemplateDto draft = read(id, revision);
        validate(draft.policy());
        if (templates.approve(id,
                revision,
                actor,
                System.currentTimeMillis()) != 1) throw new VerificationException(VerificationErrorCode.TEMPLATE_CHANGED);
        return read(id, revision);
    }

    @Transactional
    @Override
    public void capture(String project,
        long revision,
        JsonNode settings,
        Reference source,
        String actor) {
        if (records.save(project,
                revision,
                settings.toString(),
                actor,
                System.currentTimeMillis()) != 1) throw new VerificationException(VerificationErrorCode.CHANGED);
        if (source != null) {
            VerificationTemplateDto origin = read(source.id(),
                source.revision());
            if (origin.approvedBy() == null) throw new VerificationException(VerificationErrorCode.TEMPLATE_UNAPPROVED);
            requireMinimum(origin.policy(), settings);
        }
        if (templates.capture(project, source) != 1) throw new VerificationException(VerificationErrorCode.CHANGED);
    }

    @Override
    public JsonNode snapshot(String project, long revision) {
        String json = templates.snapshot(project, revision);
        if (json == null) throw new VerificationException(VerificationErrorCode.TEMPLATE_MISSING);
        return parse(json);
    }

    private VerificationTemplateDto dto(Template row) {
        return new VerificationTemplateDto(row.id(),
            row.revision(),
            row.name(),
            row.actor(),
            row.createdAt(),
            row.approvedBy(),
            row.approvedAt(),
            row.json() == null ? null : parse(row.json()));
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException error) {
            throw new VerificationException(VerificationErrorCode.POLICY,
                error);
        }
    }

    private void validate(JsonNode policy) {
        if (!policy.isObject() ||
            policy.has("aiProvider") ||
            policy.path("ai").asBoolean() ||
            policy.toString().length() > 65536) throw new VerificationException(VerificationErrorCode.POLICY);
        tool.validate(policy);
    }

    // 必检项可增加，参数可覆盖。另建独立策略时不挂靠模板审批记录。
    private void requireMinimum(JsonNode template, JsonNode policy) {
        if (("REQUIRED".equals(template.path("mode").asText()) &&
                !"REQUIRED".equals(policy.path("mode").asText())) ||
            (template.path("requireBaseline").asBoolean() &&
                !policy.path("requireBaseline").asBoolean())) throw new VerificationException(VerificationErrorCode.TEMPLATE_OVERRIDE);
        for (JsonNode required : template.path("required")) {
            if (policy
                    .path("required")
                    .valueStream()
                    .noneMatch(required::equals)) throw new VerificationException(VerificationErrorCode.TEMPLATE_OVERRIDE);
        }
        for (JsonNode service : template.path("services")) {
            if (policy
                    .path("services")
                    .valueStream()
                    .noneMatch(current ->
                        current.path("kind").equals(service.path("kind")))) throw new VerificationException(VerificationErrorCode.TEMPLATE_OVERRIDE);
        }
        for (JsonNode check : template.path("checks")) {
            if (policy
                    .path("checks")
                    .valueStream()
                    .noneMatch(current ->
                            current.path("id").equals(check.path("id")) &&
                            current.path("phase").equals(check.path("phase")) &&
                            current
                                .path("method")
                                .asText("GET")
                                .equals(check.path("method").asText("GET")))) throw new VerificationException(VerificationErrorCode.TEMPLATE_OVERRIDE);
        }
    }
}
