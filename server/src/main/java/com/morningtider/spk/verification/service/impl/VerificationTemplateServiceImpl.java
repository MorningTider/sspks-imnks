package com.morningtider.spk.verification.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.verification.dto.VerificationTemplateDto;
import com.morningtider.spk.verification.dto.VerificationTemplateDto.Reference;
import com.morningtider.spk.verification.exception.VerificationErrorCode;
import com.morningtider.spk.verification.exception.VerificationException;
import com.morningtider.spk.verification.mapper.VerificationMapper;
import com.morningtider.spk.verification.mapper.VerificationTemplateMapper;
import com.morningtider.spk.verification.mapper.VerificationTemplateMapper.Template;
import com.morningtider.spk.verification.service.VerificationTemplateService;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
            policy.has("modules"),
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
        verifyModules(settings);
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
            row.composite(),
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
        verifyModules(policy);
        tool.validate(policy);
    }

    @Override
    public JsonNode compose(List<Reference> sources) {
        ObjectNode combined = merge(sources);
        tool.validate(combined);
        return combined;
    }

    private ObjectNode merge(List<Reference> sources) {
        if (sources.isEmpty() || sources.size() > 16) throw conflict();
        Set<String> seen = new HashSet<>();
        ObjectNode combined = mapper.createObjectNode();
        ArrayNode modules = combined.putArray("modules");
        for (Reference source : sources) {
            if (!seen.add(source.id())) throw conflict();
            VerificationTemplateDto entry = read(source.id(),
                source.revision());
            if (entry.approvedBy() == null) throw new VerificationException(VerificationErrorCode.TEMPLATE_UNAPPROVED);
            if (entry.policy().has("modules")) throw conflict();
            modules
                .addObject()
                .put("id", source.id())
                .put("revision", source.revision());
            entry
                .policy()
                .properties()
                .forEach(field ->
                    mergeField(combined, field.getKey(), field.getValue()));
        }
        return combined;
    }

    private static void mergeField(ObjectNode combined,
        String key,
        JsonNode value) {
        if ("mode".equals(key)) {
            if (!combined.has(key) || "REQUIRED".equals(value.asText())) combined.set(key, value);
        } else if ("requireBaseline".equals(key)) {
            combined.put(key,
                combined.path(key).asBoolean() || value.asBoolean());
        } else if (value.isArray() && !"entrypoint".equals(key)) {
            ArrayNode entries = combined.withArray(key);
            for (JsonNode item : value) {
                if (entries.valueStream().anyMatch(item::equals)) continue;
                if (("checks".equals(key) &&
                        entries
                            .valueStream()
                            .anyMatch(e ->
                                e.path("id").equals(item.path("id")))) ||
                    ("services".equals(key) &&
                        entries
                            .valueStream()
                            .anyMatch(e ->
                                e.path("kind").equals(item.path("kind"))))) throw conflict();
                entries.add(item);
            }
        } else if (combined.has(key) && !combined.get(key).equals(value)) throw conflict();
        else combined.set(key, value);
    }

    private void verifyModules(JsonNode policy) {
        if (!policy.has("modules")) return;
        JsonNode sources = policy.get("modules");
        if (!sources.isArray() || sources.size() > 16) throw conflict();
        List<Reference> refs = new ArrayList<>();
        for (JsonNode item : sources) {
            if (!item.isObject() ||
                item.size() != 2 ||
                !item.path("id").isTextual() ||
                !item.path("revision").isIntegralNumber() ||
                !item.path("revision").canConvertToLong()) throw conflict();
            refs.add(new Reference(item.path("id").asText(),
                    item.path("revision").longValue()));
        }
        ObjectNode expected = merge(refs);
        for (Map.Entry<String, JsonNode> entry : expected.properties()) {
            String key = entry.getKey();
            if ("modules".equals(key)) continue;
            JsonNode needed = entry.getValue();
            JsonNode actual = policy.path(key);
            if (needed.equals(actual)) continue;
            if ("mode".equals(key) && "REQUIRED".equals(actual.asText())) continue;
            if ("requireBaseline".equals(key) && actual.asBoolean()) continue;
            if (needed.isArray() &&
                actual.isArray() &&
                !"entrypoint".equals(key)) {
                int next = 0;
                for (JsonNode item : actual) {
                    if (next < needed.size() && needed.get(next).equals(item)) next++;
                }
                if (next == needed.size()) continue;
            }
            throw conflict();
        }
    }

    private static VerificationException conflict() {
        return new VerificationException(VerificationErrorCode.MODULE_CONFLICT);
    }

    // 必检项可增加，参数可覆盖。另建独立策略时不挂靠模板审批记录。
    private void requireMinimum(JsonNode template, JsonNode policy) {
        if (!template.path("modules").equals(policy.path("modules"))) throw new VerificationException(VerificationErrorCode.TEMPLATE_OVERRIDE);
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
                            current.path("media").equals(check.path("media")) &&
                            current.path("phase").equals(check.path("phase")) &&
                            current
                                .path("method")
                                .asText("GET")
                                .equals(check.path("method").asText("GET")))) throw new VerificationException(VerificationErrorCode.TEMPLATE_OVERRIDE);
        }
    }
}
