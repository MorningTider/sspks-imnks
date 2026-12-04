package com.morningtider.spk.source.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.service.PlatformEventService;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.dto.ExternalSourceSyncDto;
import com.morningtider.spk.source.entity.ExternalSourceSyncDo;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper;
import com.morningtider.spk.source.mapper.ExternalSourceSyncMapper;
import com.morningtider.spk.source.service.ExternalDraftRuleService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import com.morningtider.spk.source.service.ExternalSourceSyncService;
import jakarta.annotation.Resource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 查询已保存矩阵并记录套件变化，保留最近一次成功的比较基准。
 */
@Slf4j
@Service
public class ExternalSourceSyncServiceImpl
    implements ExternalSourceSyncService
{

    @Resource
    private ExternalSourceConfigMapper sources;

    @Resource
    private ExternalSourceConfigService configs;

    @Resource
    private ExternalDraftRuleService drafts;

    @Resource
    private ExternalSourceSyncMapper schedules;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private PlatformEventService platformEvents;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Override
    public ExternalSourceSyncDto state(String id) {
        requireSource(id);
        ExternalSourceSyncDo state = schedules.find(id);
        if (state == null) {
            return new ExternalSourceSyncDto(0, null, null, null, null, 0, 0);
        }
        return new ExternalSourceSyncDto(state.getIntervalMinutes(),
            state.getIntervalMinutes() == 0 ? null : state.getNextCheck(),
            state.getCheckedAt(),
            state.getOutcome(),
            state.getErrorCode(),
            state.getVariantCount(),
            state.getRemovedCount());
    }

    @Override
    public ExternalSourceSyncDto configure(String id, int minutes) {
        requireSource(id);
        if (minutes != 0 && (minutes < 5 || minutes > 10080)) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_SYNC_INTERVAL_INVALID);
        }
        schedules.configure(id, minutes, Instant.now().toEpochMilli());
        return state(id);
    }

    @Override
    public void runDue(long now) {
        for (ExternalSourceSyncDo due : schedules.due(now)) {
            String id = due.getSourceId();
            String claim = UUID.randomUUID().toString();
            if (schedules.claim(id, claim, now) != 1) {
                continue;
            }
            ExternalSourceSyncDo state = schedules.find(id);
            String previousOutcome = state.getOutcome();
            String previousError = state.getErrorCode();
            try {
                List<ExternalCatalogMatchDto> matches = configs.queryMatrix(id,
                    configs.loadMatrix(id));
                update(state, fingerprints(matches));
                drafts.stage(id, matches);
            } catch (ServiceException exception) {
                state.setOutcome("FAILED");
                state.setErrorCode(exception.getErrorCode());
                log.warn("第三方源 {} 定时发现失败，错误码 {}",
                    id,
                    exception.getErrorCode());
            }
            state.setCheckedAt(Instant.now().toEpochMilli());
            transactionTemplate.executeWithoutResult(transaction -> {
                if (schedules.finish(state, claim) == 1 &&
                    ("CHANGED".equals(state.getOutcome()) ||
                        (!"UNCHANGED".equals(state.getOutcome()) &&
                            !Objects.equals(previousOutcome,
                                state.getOutcome())) ||
                        !Objects.equals(previousError, state.getErrorCode()))) {
                    String outcome =
                        "FAILED".equals(previousOutcome) &&
                        "UNCHANGED".equals(state.getOutcome())
                            ? "RECOVERED"
                            : state.getOutcome();
                    platformEvents.record("EXTERNAL",
                        id,
                        outcome,
                        state.getErrorCode());
                }
            });
        }
    }

    private void requireSource(String id) {
        if (sources.selectById(id) == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_MISSING);
        }
    }

    private void update(ExternalSourceSyncDo state, Set<String> current) {
        String previous = state.getFingerprints();
        state.setOutcome(previous == null ? "FIRST" : "UNCHANGED");
        state.setRemovedCount(0);
        String snapshot = String.join("\n", current);
        if (previous != null && !previous.equals(snapshot)) {
            state.setOutcome("CHANGED");
            state.setRemovedCount((int) Arrays.stream(previous.split("\n"))
                    .filter(key -> !key.isEmpty() && !current.contains(key))
                    .count());
        }
        state.setFingerprints(snapshot);
        state.setVariantCount(current.size());
        state.setErrorCode(null);
    }

    private Set<String> fingerprints(List<ExternalCatalogMatchDto> variants) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            Set<String> keys = new TreeSet<>();
            for (ExternalCatalogMatchDto variant : variants) {
                ExternalPackageDto entry = variant.entry();
                Object[] identity = {
                    entry.packageId(),
                    entry.version(),
                    variant.arch(),
                    entry.size(),
                    entry.md5() == null
                        ? null
                        : entry.md5().toLowerCase(Locale.ROOT),
                    entry.md5() == null
                        ? entry.downloadUrl().split("[?]", 2)[0]
                        : null,
                };
                keys.add(HexFormat.of().formatHex(digest.digest(objectMapper.writeValueAsBytes(identity))));
            }
            return keys;
        } catch (NoSuchAlgorithmException | JsonProcessingException exception) {
            throw new IllegalStateException("无法计算第三方目录摘要",
                exception);
        }
    }
}
