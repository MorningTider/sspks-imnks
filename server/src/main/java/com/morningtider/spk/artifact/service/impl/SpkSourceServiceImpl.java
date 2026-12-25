package com.morningtider.spk.artifact.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.component.SpkAcceptanceRelease;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.dto.SpkOriginSnapshot;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy.Rule;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.signing.service.SpkSigningService;
import com.morningtider.spk.upstream.component.WorkflowMatrix;
import jakarta.annotation.Resource;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 白名单按相同作用域取并集，跨作用域取交集。旧制品缺少证据时不能用于受限发布。
 */
@Service
public class SpkSourceServiceImpl implements SpkSourceService {

    private static final Set<String> ALLOWED = Set.of("BUILD",
        "UPSTREAM",
        "EXTERNAL");

    /** 仅在管理员尚未保存过策略时采用。 */
    @Value("${SPK_DEFAULT_WORKFLOW_ONLY:true}")
    private boolean workflowOnly = true;

    @Resource
    @Lazy
    private SpkSigningService signing;

    @Resource
    @Lazy
    private WorkflowMatrix matrix;

    @Resource
    @Lazy
    private SpkAcceptanceRelease acceptanceRelease;

    @Resource
    private SpkSourceMapper sources;

    @Resource
    private ObjectMapper json;

    @Override
    public SpkSourcePolicy current() {
        String data = sources.current();
        if (data == null) {
            return new SpkSourcePolicy(0L,
                !workflowOnly,
                workflowOnly,
                List.of());
        }
        try {
            return json.readValue(data, SpkSourcePolicy.class);
        } catch (JsonProcessingException failure) {
            throw new ArtifactException(ArtifactErrorCode.SPK_POLICY_UNAVAILABLE,
                failure);
        }
    }

    @Override
    @Transactional
    public SpkSourcePolicy save(SpkSourcePolicy policy, String actor) {
        if (policy.version() == null ||
            policy.version() < 0 ||
            policy.allowManualUpload() == null ||
            policy.requireWorkflowBuild() == null ||
            policy.rules() == null ||
            policy.rules().size() > 256 ||
            new HashSet<>(policy.rules()).size() != policy.rules().size()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_POLICY_INVALID);
        }
        for (Rule rule : policy.rules()) {
            if (rule == null ||
                (rule.packageId() == null && rule.projectId() == null) ||
                !validId(rule.packageId()) ||
                !validId(rule.projectId()) ||
                !validId(rule.revision()) ||
                (rule.revision() != null && rule.projectId() == null) ||
                rule.kinds() == null ||
                rule.kinds().isEmpty() ||
                rule.kinds().size() > ALLOWED.size() ||
                rule
                    .kinds()
                    .stream()
                    .anyMatch(kind -> kind == null || !ALLOWED.contains(kind)) ||
                new HashSet<>(rule.kinds()).size() != rule.kinds().size()) {
                throw new ArtifactException(ArtifactErrorCode.SPK_POLICY_INVALID);
            }
        }
        SpkSourcePolicy updated = new SpkSourcePolicy(policy.version() + 1,
            policy.allowManualUpload(),
            policy.requireWorkflowBuild(),
            policy.rules());
        try {
            if (sources.append(policy.version(),
                    json.writeValueAsString(updated),
                    actor,
                    System.currentTimeMillis()) != 1) {
                throw new ArtifactException(ArtifactErrorCode.SPK_POLICY_STALE);
            }
        } catch (JsonProcessingException failure) {
            throw new ArtifactException(ArtifactErrorCode.SPK_POLICY_UNAVAILABLE,
                failure);
        }
        return updated;
    }

    private boolean validId(String id) {
        return id == null || id.matches("[A-Za-z0-9_.-]{1,128}");
    }

    @Override
    public Set<String> reservedPackages() {
        return current()
            .rules()
            .stream()
            .map(Rule::packageId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    }

    @Override
    public List<SpkOriginSnapshot> history(String id) {
        return sources
            .history(id)
            .stream()
            .map(row ->
                new SpkOriginSnapshot(row.isInitial(),
                    row.getKind(),
                    row.getTriggerKind(),
                    row.getProjectId(),
                    row.getRevision(),
                    row.getRunId(),
                    row.getTaskId(),
                    row.getSourceRef(),
                    row.getRecordedAt()))
            .toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(SpkArtifactDto artifact,
        SpkOriginInput input,
        boolean initial) {
        SpkOriginDo row;
        if ("BUILD".equals(input.kind())) {
            row = sources.build(input.taskId());
        } else if (input.runId() != null) {
            row = sources.workflow(input.runId());
        } else {
            row = new SpkOriginDo();
            row.setTriggerKind(input.trigger());
            row.setProjectId(input.projectId());
        }
        if (row == null ||
            (input.projectId() != null &&
                !input.projectId().equals(row.getProjectId()))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_SOURCE_BLOCKED);
        }
        row.setArtifactId(artifact.getId());
        row.setInitial(initial);
        row.setKind(input.kind());
        if (input.reference() != null) row.setSourceRef(input.reference());
        row.setRecordedAt(System.currentTimeMillis());
        SpkSourcePolicy policy = current();
        check(policy, artifact.getPackageId(), row, row.getProjectId());
        if (!initial) {
            // 相同内容再次回传也不能把首次手工上传变成可信构建。
            checkOriginal(policy, artifact, row.getProjectId());
        }
        sources.record(row);
        matrix.bind(row);
        acceptanceRelease.bindBuild(row);
    }

    @Override
    public void requireAllowed(SpkArtifactDto artifact, String runId) {
        requireOriginAllowed(artifact, runId);
        signing.requireValid(artifact);
    }

    @Override
    public void requireOriginAllowed(SpkArtifactDto artifact, String runId) {
        SpkSourcePolicy policy = current();
        if (policy.allowManualUpload() &&
            !policy.requireWorkflowBuild() &&
            policy.rules().isEmpty()) return;
        SpkOriginDo run = runId == null ? null : sources.workflow(runId);
        if (runId != null && run == null) throw new ArtifactException(ArtifactErrorCode.SPK_SOURCE_BLOCKED);
        checkOriginal(policy,
            artifact,
            run == null ? null : run.getProjectId());
    }

    private void checkOriginal(SpkSourcePolicy policy,
        SpkArtifactDto artifact,
        String consumer) {
        SpkOriginDo row = sources.original(artifact.getId());
        check(policy,
            artifact.getPackageId(),
            row,
            row == null ? null : row.getProjectId());
        if (consumer != null &&
            (row == null || !consumer.equals(row.getProjectId()))) {
            check(policy, artifact.getPackageId(), row, consumer);
        }
    }

    private void check(SpkSourcePolicy policy,
        String packageId,
        SpkOriginDo row,
        String projectId) {
        boolean manual =
            row == null ||
            "MANUAL".equals(row.getKind()) ||
            "LOCAL_UPLOAD".equals(row.getTriggerKind());
        boolean workflow =
            row != null && row.getRunId() != null && row.getRevision() != null;
        if ((!policy.allowManualUpload() && manual) ||
            (policy.requireWorkflowBuild() &&
                (!workflow || !"BUILD".equals(row.getKind())))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_SOURCE_BLOCKED);
        }

        boolean packageRestricted = false;
        boolean packageAllowed = false;
        boolean projectRestricted = false;
        boolean projectAllowed = false;
        for (Rule rule : policy.rules()) {
            boolean matches =
                workflow &&
                rule.kinds().contains(row.getKind()) &&
                (rule.projectId() == null ||
                    rule.projectId().equals(row.getProjectId())) &&
                (rule.revision() == null ||
                    rule.revision().equals(row.getRevision()));
            if (packageId.equals(rule.packageId())) {
                packageRestricted = true;
                packageAllowed |= matches;
            } else if (rule.packageId() == null && rule.projectId().equals(projectId)) {
                projectRestricted = true;
                projectAllowed |= matches;
            }
        }
        if ((packageRestricted && !packageAllowed) ||
            (projectRestricted && !projectAllowed)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_SOURCE_BLOCKED);
        }
    }
}
