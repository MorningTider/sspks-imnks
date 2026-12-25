package com.morningtider.spk.portable.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.portable.component.PortableBindings;
import com.morningtider.spk.portable.component.PortableBindings.Plan;
import com.morningtider.spk.portable.component.PortableCodec;
import com.morningtider.spk.portable.component.WorkflowDifference;
import com.morningtider.spk.portable.dto.TransferDto.Document;
import com.morningtider.spk.portable.dto.TransferDto.Draft;
import com.morningtider.spk.portable.dto.TransferDto.Preview;
import com.morningtider.spk.portable.dto.TransferDto.Publication;
import com.morningtider.spk.portable.dto.TransferDto.Request;
import com.morningtider.spk.portable.dto.TransferDto.Slot;
import com.morningtider.spk.portable.dto.TransferDto.Template;
import com.morningtider.spk.portable.exception.PortableErrorCode;
import com.morningtider.spk.portable.exception.PortableException;
import com.morningtider.spk.portable.mapper.WorkflowLibraryMapper;
import com.morningtider.spk.portable.service.WorkflowTransferService;
import com.morningtider.spk.upstream.dto.UpstreamProjectDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto;
import com.morningtider.spk.upstream.dto.UpstreamWorkflowDto.Step;
import com.morningtider.spk.upstream.service.UpstreamProjectService;
import com.morningtider.spk.upstream.service.UpstreamWorkflowService;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 所有注册入口共享同一套导入校验。写入模板或草稿均不调用工作流保存、调度和执行。
 */
@Service
public class WorkflowTransferServiceImpl implements WorkflowTransferService {

    @Resource
    private WorkflowLibraryMapper library;

    @Resource
    private UpstreamWorkflowService workflow;

    @Resource
    private UpstreamProjectService projects;

    @Resource
    private PortableBindings references;

    @Resource
    private PortableCodec codec;

    @Resource
    private ObjectMapper json;

    private record Validation(Preview preview,
        UpstreamWorkflowDto bound,
        UpstreamProjectDto target) {}

    @Override
    public Document export(String projectId, String format) {
        UpstreamWorkflowDto saved = workflow.configuration(projectId);
        if (saved.revision() == null) throw new PortableException(PortableErrorCode.UNCONFIGURED);
        return document(references.extract(projects.read(projectId), saved),
            format);
    }

    @Override
    public Document inspect(String content, String format) {
        return document(references.inspect(content, format), format);
    }

    @Override
    public JsonNode normalized(String content, String format) {
        return references.inspect(content, format).tree();
    }

    private Document document(Plan plan, String format) {
        return codec.render(plan.tree(), format, plan.slots());
    }

    @Override
    public List<Template> templates(String keyword) {
        return library.templates(blank(keyword));
    }

    @Override
    @Transactional
    public Template publish(Publication publication, String actor) {
        String name = blank(publication.name());
        String description = blank(publication.description());
        if (name.isBlank() ||
            name.length() > 64 ||
            name.chars().anyMatch(Character::isISOControl) ||
            description.length() > 500 ||
            references.sensitive(name) ||
            references.sensitive(description) ||
            publication.previousVersion() < 0 ||
            publication.previousVersion() == Integer.MAX_VALUE) throw new PortableException(PortableErrorCode.INVALID_TEMPLATE);
        Document document = export(publication.projectId(), "JSON");
        if (!document.digest().equals(publication.expectedDigest())) throw changed();
        Template item = new Template(UUID.randomUUID().toString(),
            name,
            description,
            publication.previousVersion() + 1,
            document.source(),
            document.digest(),
            actor,
            System.currentTimeMillis());
        if (library.publish(item, document.content()) != 1) throw changed();
        return item;
    }

    @Override
    public Document template(String id, String format) {
        String content = library.template(id);
        if (content == null) throw new PortableException(PortableErrorCode.NOT_FOUND);
        return document(references.inspect(content, "JSON"), format);
    }

    @Override
    public Preview preview(Request request) {
        return validate(request).preview();
    }

    private Validation validate(Request request) {
        Plan plan = references.inspect(request.content(), request.format());
        String digest = codec.digest(plan.tree());
        if (!blank(request.templateId()).isEmpty() &&
            !template(request.templateId(), "JSON").digest().equals(digest)) throw changed();
        UpstreamProjectDto target = projects.read(request.projectId());
        UpstreamWorkflowDto current = workflow.configuration(target.id());
        Map<String, String> bindings =
            request.bindings() == null ? Map.of() : request.bindings();
        List<String> keys = plan.slots().stream().map(Slot::key).toList();
        List<String> missing = keys
            .stream()
            .filter(key -> blank(bindings.get(key)).isEmpty())
            .toList();
        List<String> issues = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (!keys.containsAll(bindings.keySet())) issues.add("有不属于此声明的绑定，请重新加载文件");
        if (!target.source().equals(plan.tree().path("source").asText())) warnings.add("源与目标项目版本来源不同，请核对检测方式和版本参数");
        UpstreamWorkflowDto validated = null;
        if (missing.isEmpty() && issues.isEmpty()) {
            try {
                List<Step> steps = references.bind(plan, target, bindings);
                validated = validateSteps(target.id(),
                    current.revision(),
                    steps);
                for (Slot slot : plan.slots()) {
                    if ("IMAGE".equals(slot.kind()) &&
                        !library.cached(bindings.get(slot.key()))) warnings.add(slot.node() +
                            " 未找到镜像准备成功的记录，执行前请确认目标 Worker 可以使用该镜像");
                }
            } catch (ServiceException e) {
                issues.add(e.getMessage());
            } catch (IllegalArgumentException e) {
                issues.add(PortableErrorCode.INVALID_BINDINGS.getMessage());
            }
        }
        JsonNode before = json.valueToTree(current.steps());
        JsonNode after;
        if (validated == null) {
            before = current.steps().isEmpty()
                ? before
                : references.extract(target, current).tree().get("steps");
            after = plan.tree().get("steps");
        } else {
            after = json.valueToTree(validated.steps());
        }
        Preview preview = new Preview(issues.isEmpty() && missing.isEmpty(),
            current.revision(),
            digest,
            plan.slots(),
            missing,
            List.copyOf(issues),
            WorkflowDifference.compare(before, after),
            List.copyOf(warnings));
        return new Validation(preview, validated, target);
    }

    private UpstreamWorkflowDto validateSteps(String projectId,
        String revision,
        List<Step> steps) {
        UpstreamWorkflowDto validated = workflow.previewDraft(projectId,
            new UpstreamWorkflowDto(false, null, steps));
        return new UpstreamWorkflowDto(false,
            revision,
            validated.steps(),
            null,
            null,
            List.of(),
            false);
    }

    @Override
    @Transactional
    public Draft save(Request request, String actor) {
        Validation check = validate(request);
        Preview preview = check.preview();
        if (!preview.valid()) throw new PortableException(PortableErrorCode.INVALID_BINDINGS);
        if (!Objects.requireNonNullElse(preview.revision(), "").equals(request.expectedRevision())) throw changed();
        String templateId = blank(request.templateId());
        Draft item = new Draft(UUID.randomUUID().toString(),
            request.projectId(),
            templateId.isEmpty() ? null : templateId,
            preview.revision(),
            preview.digest(),
            actor,
            System.currentTimeMillis());
        try {
            library.save(item,
                json.writeValueAsString(check.bound()),
                codec.digest(json.valueToTree(check.target())));
        } catch (JsonProcessingException e) {
            throw new PortableException(PortableErrorCode.INVALID_BINDINGS, e);
        }
        return item;
    }

    @Override
    public List<Draft> drafts(String projectId) {
        return library.drafts(projects.read(projectId).id());
    }

    @Override
    public UpstreamWorkflowDto draft(String id) {
        Draft item = library.draft(id);
        if (item == null) throw new PortableException(PortableErrorCode.NOT_FOUND);
        UpstreamProjectDto target = projects.read(item.projectId());
        String stored = library.workflow(id,
            codec.digest(json.valueToTree(target)));
        if (stored == null ||
            !Objects.equals(workflow.configuration(target.id()).revision(),
                item.revision())) throw new PortableException(PortableErrorCode.DRAFT_EXPIRED);
        try {
            UpstreamWorkflowDto saved = json.readValue(stored,
                UpstreamWorkflowDto.class);
            return validateSteps(target.id(), item.revision(), saved.steps());
        } catch (JsonProcessingException e) {
            throw new PortableException(PortableErrorCode.DRAFT_EXPIRED, e);
        }
    }

    private PortableException changed() {
        return new PortableException(PortableErrorCode.CHANGED);
    }

    private String blank(String value) {
        return value == null ? "" : value.strip();
    }
}
