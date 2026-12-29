package com.morningtider.spk.source.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.artifact.component.PublicationTargets;
import com.morningtider.spk.artifact.dto.PublicationTargetDto;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalDraftRuleDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.entity.ExternalDraftRuleDo;
import com.morningtider.spk.source.entity.ExternalReleaseRuleDo;
import com.morningtider.spk.source.entity.ExternalSourceConfigDo;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalDraftRuleMapper;
import com.morningtider.spk.source.mapper.ExternalReleaseRuleMapper;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper;
import com.morningtider.spk.source.service.ExternalDraftRuleService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import jakarta.annotation.Resource;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 按管理员确认的套件和架构下载最新的数值版本。
 */
@Service
public class ExternalDraftRuleServiceImpl implements ExternalDraftRuleService {

    @Resource
    private ExternalDraftRuleMapper rules;

    @Resource
    private ExternalSourceConfigMapper sources;

    @Resource
    private ExternalSourceConfigService configs;

    @Resource
    private ExternalReleaseRuleMapper releases;

    @Resource
    private PackageStore packages;

    @Resource
    private PublicationTargets targets;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Override
    public List<ExternalDraftRuleDto> list(String sourceId) {
        ExternalSourceConfigDo source = source(sourceId);
        return configuredRules(sourceId)
            .stream()
            .map(rule -> toDto(source, rule))
            .toList();
    }

    @Override
    @Transactional
    public ExternalDraftRuleDto save(String sourceId,
        ExternalDraftRuleDto input,
        boolean redistributionConfirmed) {
        ExternalSourceConfigDo source = source(sourceId);
        if (!redistributionConfirmed) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_REDISTRIBUTION_REQUIRED);
        }
        if (input.packageId() == null ||
            !input.packageId().matches("[A-Za-z0-9_.-]{1,128}") ||
            !SpkArchitecture.validTarget(input.arch()) ||
            (input.publishTarget() == null &&
                input.publishFirmware() != null &&
                (!DsmTarget.DEFAULT.arch().equals(input.arch()) ||
                    !input
                        .publishFirmware()
                        .matches("7[.][0-9]{1,3}-[0-9]{1,10}")))) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_DRAFT_RULE_INVALID);
        }
        ExternalDraftRuleDo rule = new ExternalDraftRuleDo();
        rule.setId(UUID.randomUUID().toString());
        rule.setSourceId(sourceId);
        rule.setSourceUrl(source.getUrl());
        rule.setPackageId(input.packageId());
        rule.setArch(input.arch());
        rule.setUseDownloadToken(input.useDownloadToken());
        rules.save(rule);
        ExternalDraftRuleDo saved = rules.selectOne(Wrappers.lambdaQuery(ExternalDraftRuleDo.class)
                .eq(ExternalDraftRuleDo::getSourceId, sourceId)
                .eq(ExternalDraftRuleDo::getPackageId, input.packageId())
                .eq(ExternalDraftRuleDo::getArch, input.arch()));
        PublicationTargetDto target = input.publishTarget();
        PublicationTargetDto previous = targets.external(saved.getId());
        targets.requireSelection(target, input.publishFirmware(), previous);
        if (target != null &&
            (!target.architecture().equals(input.arch()) ||
                !configs.loadMatrix(sourceId).contains(catalogTarget(target)))) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_DRAFT_RULE_TARGET);
        }
        if (input.publishFirmware() == null) {
            releases.deleteById(saved.getId());
        } else {
            releases.configure(saved.getId(), input.publishFirmware());
            if (target != null) {
                targets.saveExternal(saved.getId(), target);
            }
        }
        return toDto(source, saved);
    }

    @Override
    @Transactional
    public void remove(String sourceId, String id) {
        source(sourceId);
        ExternalDraftRuleDo existing = rules.selectById(id);
        if (existing == null || !sourceId.equals(existing.getSourceId())) {
            return;
        }
        releases.deleteById(id);
        rules.delete(Wrappers.lambdaQuery(ExternalDraftRuleDo.class)
                .eq(ExternalDraftRuleDo::getSourceId, sourceId)
                .eq(ExternalDraftRuleDo::getId, id));
    }

    @Override
    public void stage(String sourceId, List<ExternalCatalogMatchDto> matches) {
        ExternalSourceConfigDo source = source(sourceId);
        ServiceException failure = null;
        for (ExternalDraftRuleDo rule : configuredRules(sourceId)) {
            if (!rule.getSourceUrl().equals(source.getUrl())) {
                continue;
            }
            try {
                stageRule(rule, matches);
            } catch (ServiceException exception) {
                if (ExternalSourceErrorCode.EXTERNAL_SOURCE_RATE_LIMITED.getCode().equals(exception.getErrorCode())) {
                    throw exception;
                }
                failure = exception;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private ExternalCatalogTargetDto catalogTarget(PublicationTargetDto target) {
        return new ExternalCatalogTargetDto(target.model(),
            target.architecture(),
            target.firmware());
    }

    private void stageRule(ExternalDraftRuleDo rule,
        List<ExternalCatalogMatchDto> matches) {
        ExternalReleaseRuleDo release = releases.selectById(rule.getId());
        PublicationTargetDto binding = targets.external(rule.getId());
        ExternalCatalogTargetDto required =
            binding == null ? null : catalogTarget(binding);
        List<ExternalCatalogMatchDto> candidates = new ArrayList<>();
        for (ExternalCatalogMatchDto match : matches) {
            ExternalPackageDto entry = match.entry();
            if (!rule.getPackageId().equals(entry.packageId()) ||
                !rule.getArch().equals(match.arch()) ||
                (required != null && !match.targets().contains(required)) ||
                !entry.version().matches("[0-9]+([._-][0-9]+)*")) {
                continue;
            }
            int order = candidates.isEmpty()
                ? 1
                : compare(entry.version(),
                      candidates.getFirst().entry().version());
            if (order > 0) {
                candidates.clear();
            }
            if (order >= 0) {
                candidates.add(match);
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        ExternalCatalogMatchDto selected = candidates.getFirst();
        ExternalPackageDto entry = selected.entry();
        int order =
            rule.getLastVersion() == null
                ? 1
                : compare(entry.version(), rule.getLastVersion());
        if (order < 0) {
            return;
        }
        if (entry.md5() == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_MD5_REQUIRED);
        }
        if (candidates.size() > 1 ||
            (order == 0 &&
                (!entry.version().equals(rule.getLastVersion()) ||
                    !entry.md5().equalsIgnoreCase(rule.getLastMd5())))) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_DRAFT_VARIANT_CONFLICT);
        }
        ExternalCatalogTargetDto releaseTarget =
            release == null
                ? null
                : selected
                      .targets()
                      .stream()
                      .filter(target ->
                          required != null
                              ? required.equals(target)
                              : DsmTarget.DEFAULT.unique().equals(target.unique()) &&
                                release.getFirmware().equals(target.firmware()))
                      .findFirst()
                      .orElse(null);
        if (order == 0 &&
            (releaseTarget == null || release.getArtifactId() != null)) {
            if (releaseTarget != null) {
                publishCurrent(rule,
                    release,
                    binding,
                    entry.version(),
                    entry.md5());
            }
            return;
        }
        ExternalMatrixSelectionDto selection = new ExternalMatrixSelectionDto(releaseTarget == null
                ? selected.targets().getFirst()
                : releaseTarget,
            entry.packageId(),
            entry.version(),
            entry.md5(),
            entry.size(),
            rule.isUseDownloadToken());
        SpkArtifactDto staged;
        try {
            staged = configs.importScheduledDraft(rule.getSourceId(),
                rule.getSourceUrl(),
                selection);
        } catch (ServiceException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_DRAFT_FAILED,
                exception);
        }
        transactionTemplate.executeWithoutResult(transaction -> {
            if (!Objects.equals(binding, targets.external(rule.getId()))) return;
            int updated = rules.update(null,
                Wrappers.lambdaUpdate(ExternalDraftRuleDo.class)
                    .eq(ExternalDraftRuleDo::getId, rule.getId())
                    .eq(ExternalDraftRuleDo::getSourceUrl, rule.getSourceUrl())
                    .set(ExternalDraftRuleDo::getLastVersion, entry.version())
                    .set(ExternalDraftRuleDo::getLastMd5, entry.md5()));
            if (updated == 1) {
                releases.update(null,
                    Wrappers.lambdaUpdate(ExternalReleaseRuleDo.class)
                        .eq(ExternalReleaseRuleDo::getRuleId, rule.getId())
                        .set(ExternalReleaseRuleDo::getArtifactId,
                            staged.getId()));
            }
        });
    }

    private void publishCurrent(ExternalDraftRuleDo rule,
        ExternalReleaseRuleDo release,
        PublicationTargetDto binding,
        String version,
        String md5) {
        packages.publishVerified(release.getArtifactId(),
            release.getFirmware(),
            binding,
            "external-source-sync",
            () -> {
                ExternalDraftRuleDo current = rules.selectById(rule.getId());
                ExternalReleaseRuleDo policy = releases.selectById(rule.getId());
                return (current != null &&
                    policy != null &&
                    Objects.equals(binding, targets.external(rule.getId())) &&
                    rule.getSourceUrl().equals(current.getSourceUrl()) &&
                    version.equals(current.getLastVersion()) &&
                    md5.equalsIgnoreCase(current.getLastMd5()) &&
                    release.getFirmware().equals(policy.getFirmware()) &&
                    release.getArtifactId().equals(policy.getArtifactId()));
            });
    }

    private int compare(String left, String right) {
        List<BigInteger> a = Arrays.stream(left.split("[._-]"))
            .map(BigInteger::new)
            .toList();
        List<BigInteger> b = Arrays.stream(right.split("[._-]"))
            .map(BigInteger::new)
            .toList();
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            BigInteger first = i < a.size() ? a.get(i) : BigInteger.ZERO;
            BigInteger second = i < b.size() ? b.get(i) : BigInteger.ZERO;
            int order = first.compareTo(second);
            if (order != 0) return order;
        }
        return 0;
    }

    private List<ExternalDraftRuleDo> configuredRules(String sourceId) {
        return rules.selectList(Wrappers.lambdaQuery(ExternalDraftRuleDo.class)
                .eq(ExternalDraftRuleDo::getSourceId, sourceId)
                .orderByAsc(ExternalDraftRuleDo::getPackageId,
                    ExternalDraftRuleDo::getArch));
    }

    private ExternalSourceConfigDo source(String id) {
        ExternalSourceConfigDo source = sources.selectById(id);
        if (source == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_MISSING);
        }
        return source;
    }

    private ExternalDraftRuleDto toDto(ExternalSourceConfigDo source,
        ExternalDraftRuleDo rule) {
        ExternalReleaseRuleDo release = releases.selectById(rule.getId());
        return new ExternalDraftRuleDto(rule.getId(),
            rule.getPackageId(),
            rule.getArch(),
            rule.isUseDownloadToken(),
            rule.getLastVersion(),
            rule.getSourceUrl().equals(source.getUrl()),
            release == null ? null : release.getFirmware(),
            release == null ? null : targets.external(rule.getId()));
    }
}
