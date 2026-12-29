package com.morningtider.spk.artifact.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.morningtider.spk.artifact.component.BindingParameters;
import com.morningtider.spk.artifact.component.UpgradeDeclarations;
import com.morningtider.spk.artifact.dto.BindingDetail;
import com.morningtider.spk.artifact.dto.BindingDetail.History;
import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.TrustedBindingDto;
import com.morningtider.spk.artifact.entity.TrustedBindingRevisionDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.TrustedBindingMapper;
import com.morningtider.spk.artifact.service.TrustedBindingService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 保留每份受信模板的初始参数，按批准修订生成最小执行差异。
 * 仅在全新迁移时创建首版，启动时核对原始摘要，阻止误装空白基线。
 */
@Service
public class TrustedBindingServiceImpl implements TrustedBindingService {

    @Resource
    private TrustedBindingMapper mapper;

    @Resource
    private UpgradeDeclarations catalog;

    @Resource
    private ObjectMapper json;

    @Resource
    private TransactionTemplate transactions;

    private List<String> installed;
    private String sourceHash;

    /**
     * 同一事务迁入全部安装规则并验证已生效版本，每次启动都检查基线。
     */
    @PostConstruct
    public void initialize() {
        installed = catalog
            .bindings()
            .stream()
            .filter(row -> row.source().equals("BASELINE"))
            .map(TrustedBindingDto::packageId)
            .toList();
        sourceHash =
            catalog.extensionsSha256() + ":" + catalog.contractsSha256();
        transactions.executeWithoutResult(status -> {
            if (mapper.active().isEmpty()) {
                long now = System.currentTimeMillis();
                for (String id : installed) {
                    ObjectNode values = BindingParameters.values(catalog.template(id));
                    TrustedBindingRevisionDo initial =
                        new TrustedBindingRevisionDo(id,
                            1,
                            sourceHash,
                            values.toString(),
                            "安装迁入",
                            now,
                            "安装迁入",
                            now,
                            null);
                    if (mapper.append(initial) != 1) throw broken();
                }
            }
            if (installed.isEmpty() && !mapper.active().isEmpty()) throw broken();
            snapshot();
        });
    }

    @Override
    @Transactional(readOnly = true)
    public List<TrustedBindingDto> list() {
        return catalog
            .bindings()
            .stream()
            .map(item -> {
                if (!installed.contains(item.packageId())) return item;
                List<History> rows = mapper.history(item.packageId());
                return new TrustedBindingDto(item.packageId(),
                    item.rule(),
                    item.phase(),
                    item.platform(),
                    item.source(),
                    item.protocol(),
                    activeRevision(rows),
                    rows.getFirst().revision());
            })
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public BindingDetail read(String id, Long revision) {
        ObjectNode profile = catalog.template(id);
        List<History> rows = mapper.history(id);
        long active = activeRevision(rows);
        long latest = rows.getFirst().revision();
        TrustedBindingRevisionDo row = find(id,
            revision == null ? latest : revision);
        return new BindingDetail(id,
            active,
            latest,
            rows,
            BindingParameters.fields(profile),
            parameters(row));
    }

    @Override
    @Transactional
    public BindingDetail save(String id,
        long revision,
        JsonNode values,
        String actor) {
        return append(id, revision, values, actor, null);
    }

    @Override
    @Transactional
    public BindingDetail restore(String id,
        long from,
        long revision,
        String actor) {
        TrustedBindingRevisionDo original = find(id, from);
        if (original.approvedAt() == null) throw stale();
        return append(id, revision, parameters(original), actor, from);
    }

    @Override
    @Transactional
    public BindingDetail approve(String id, long revision, String actor) {
        // 先用条件更新取得写锁，避免并发审批在读事务升级写事务时发生冲突。参数无效时整体回滚。
        if (mapper.approve(id, revision, actor, System.currentTimeMillis()) != 1) throw stale();
        validate(id, parameters(find(id, revision)));
        return read(id, null);
    }

    @Override
    @Transactional(readOnly = true)
    public ManagedAcceptance snapshot() {
        if (installed.isEmpty()) return null;
        List<TrustedBindingRevisionDo> active = mapper.active();
        if (!installed.equals(active
                    .stream()
                    .map(TrustedBindingRevisionDo::packageId)
                    .toList())) throw broken();
        List<ManagedAcceptance.Rule> changes = new ArrayList<>();
        for (TrustedBindingRevisionDo row : active) {
            ObjectNode base = BindingParameters.values(catalog.template(row.packageId()));
            ObjectNode approved = parameters(row);
            validate(row.packageId(), approved);
            ObjectNode difference = json.createObjectNode();
            approved.properties().forEach(entry -> {
                if (!entry.getValue().equals(base.get(entry.getKey()))) difference.set(entry.getKey(), entry.getValue());
            });
            changes.add(new ManagedAcceptance.Rule(row.packageId(),
                    row.revision(),
                    difference));
        }
        return new ManagedAcceptance(catalog.extensionsSha256(),
            catalog.contractsSha256(),
            List.copyOf(changes));
    }

    @Override
    @Transactional
    public ManagedAcceptance claim(String task) {
        ManagedAcceptance snapshot = snapshot();
        if (snapshot != null) {
            for (ManagedAcceptance.Rule rule : snapshot.rules()) {
                mapper.pin(task, rule.packageId(), rule.revision());
            }
        }
        return snapshot;
    }

    @Override
    public void requireEvidence(SpkArtifactDto candidate,
        ManagedAcceptance.Rule rule) {
        if (rule == null || rule.revision() == 1) return;
        boolean built = catalog
            .bindings()
            .stream()
            .anyMatch(item ->
                    item.packageId().equals(candidate.getPackageId()) &&
                    !"verify".equals(item.phase()));
        if (!mapper.verified(candidate.getId(),
                candidate.getPackageId(),
                candidate.getSha256(),
                rule.revision(),
                built)) {
            throw new ArtifactException(ArtifactErrorCode.BINDING_EVIDENCE);
        }
    }

    @Override
    public void verifyClaim(String task, String id) {
        if (id == null || !installed.contains(id)) return;
        if (!Objects.equals(mapper.pinned(task, id),
                activeRevision(mapper.history(id)))) {
            throw new ArtifactException(ArtifactErrorCode.BINDING_RECHECK);
        }
    }

    private BindingDetail append(String id,
        long revision,
        JsonNode values,
        String actor,
        Long from) {
        if (revision < 1 || revision == Long.MAX_VALUE) throw stale();
        validate(id, values);
        TrustedBindingRevisionDo row = new TrustedBindingRevisionDo(id,
            revision + 1,
            sourceHash,
            values.toString(),
            actor,
            System.currentTimeMillis(),
            null,
            null,
            from);
        if (mapper.append(row) != 1) throw stale();
        return read(id, null);
    }

    private void validate(String id, JsonNode parameters) {
        ObjectNode template = catalog.template(id);
        try {
            if (parameters == null || !parameters.isObject()) throw new IllegalArgumentException();
            catalog.validate(BindingParameters.apply(template, parameters));
        } catch (IllegalArgumentException | ArtifactException failure) {
            throw new ArtifactException(ArtifactErrorCode.BINDING_INVALID,
                failure);
        }
    }

    private TrustedBindingRevisionDo find(String id, long revision) {
        TrustedBindingRevisionDo row = mapper.find(id, revision);
        if (row == null) throw new ArtifactException(ArtifactErrorCode.BINDING_MISSING);
        return row;
    }

    private ObjectNode parameters(TrustedBindingRevisionDo row) {
        if (!sourceHash.equals(row.sourceHash())) throw broken();
        try {
            JsonNode tree = json.readTree(row.parameters());
            if (!(tree instanceof ObjectNode values)) throw broken();
            return values;
        } catch (JsonProcessingException failure) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID,
                failure);
        }
    }

    private long activeRevision(List<History> rows) {
        return rows
            .stream()
            .filter(row -> row.approvedAt() != null)
            .findFirst()
            .orElseThrow(this::broken)
            .revision();
    }

    private ArtifactException broken() {
        return new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID);
    }

    private ArtifactException stale() {
        return new ArtifactException(ArtifactErrorCode.BINDING_STALE);
    }
}
