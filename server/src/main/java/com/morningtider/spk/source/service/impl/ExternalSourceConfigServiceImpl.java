package com.morningtider.spk.source.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.dto.ExternalPackageSelectionDto;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.entity.ExternalDraftRuleDo;
import com.morningtider.spk.source.entity.ExternalSourceConfigDo;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalDraftRuleMapper;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper.SourceRow;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalImportService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 持久化允许访问的第三方套件源。
 */
@Service
public class ExternalSourceConfigServiceImpl
    implements ExternalSourceConfigService
{

    @Resource
    private ExternalSourceConfigMapper mapper;

    @Resource
    private ExternalDraftRuleMapper draftRules;

    @Resource
    private ExternalCatalogService catalogs;

    @Resource
    private ExternalImportService imports;

    @Resource
    private ObjectMapper objectMapper;

    @Value("${SPK_EXTERNAL_SOURCE_MASTER_KEY:}")
    private String masterKey;

    @Override
    public List<ExternalSourceConfigDto> list() {
        return mapper
            .selectList(Wrappers.lambdaQuery(ExternalSourceConfigDo.class).orderByAsc(ExternalSourceConfigDo::getName,
                    ExternalSourceConfigDo::getId))
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<SourceRow> page(int page,
        int pageSize,
        String keyword,
        String status) {
        String query = keyword.strip();
        return ListPage.read(page,
            pageSize,
            mapper.countPage(query, status),
            (offset, limit) -> mapper.page(query, status, offset, limit));
    }

    @Override
    @Transactional
    public ExternalSourceConfigDto save(String id,
        ExternalSourceConfigDto config,
        String token) {
        if (config.name() == null ||
            config.name().isBlank() ||
            config.name().length() > 120 ||
            config.name().chars().anyMatch(Character::isISOControl)) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_INVALID);
        }
        String previousModel = id == null ? null : mapper.model(id);
        String model =
            config.model() == null
                ? previousModel
                : ExternalCatalogTargetDto.configured(config.model(),
                      config.firmware()).unique();
        catalogs.validateSource(config.url(), config.firmware(), model);
        if (token != null &&
            !token.isEmpty() &&
            (token.length() > 4096 || !token.matches("[A-Za-z0-9._~+/-]+=*"))) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_TOKEN_INVALID);
        }
        ExternalSourceConfigDo previous = id == null ? null : find(id);
        ExternalSourceConfigDo record = new ExternalSourceConfigDo();
        record.setId(id == null ? UUID.randomUUID().toString() : id);
        record.setName(config.name().strip());
        record.setUrl(config.url());
        record.setFirmware(config.firmware());
        if (id == null) {
            mapper.insert(record);
        } else if (mapper.updateById(record) == 0) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_MISSING);
        }
        if (model != null) mapper.saveModel(record.getId(), model);
        if (token != null && !token.isEmpty()) {
            mapper.saveToken(record.getId(),
                record.getUrl(),
                encryptor().encrypt(token));
        } else if (previous != null &&
            (token != null || !previous.getUrl().equals(record.getUrl()))) {
            mapper.deleteToken(record.getId());
        }
        if (previous != null && !previous.getUrl().equals(record.getUrl())) {
            draftRules.update(null,
                Wrappers.lambdaUpdate(ExternalDraftRuleDo.class)
                    .eq(ExternalDraftRuleDo::getSourceId, id)
                    .set(ExternalDraftRuleDo::getSourceUrl, ""));
        }
        if (previous != null &&
            (!previous.getUrl().equals(record.getUrl()) ||
                !previous.getFirmware().equals(record.getFirmware()) ||
                !Objects.equals(previousModel, model) ||
                token != null)) {
            if (mapper.findMatrix(id) == null) {
                requirePublicationTargets(id,
                    List.of(ExternalCatalogTargetDto.configured(model,
                            record.getFirmware())));
            }
            mapper.removeFeed(id);
        }
        return toDto(record);
    }

    @Override
    public byte[] fetchSnapshot(String id) {
        ExternalSourceConfigDo source = find(id);
        return catalogs.fetchSnapshot(source.getUrl(),
            source.getFirmware(),
            readToken(source),
            mapper.model(id));
    }

    @Override
    public SpkArtifactDto importAuthenticated(String id,
        ExternalPackageSelectionDto selection,
        boolean redistributionConfirmed) throws Exception {
        if (!redistributionConfirmed) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_REDISTRIBUTION_REQUIRED);
        }
        ExternalSourceConfigDo source = find(id);
        String token = readToken(source);
        if (token == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_TOKEN_MISSING);
        }
        byte[] snapshot = catalogs.fetchSnapshot(source.getUrl(),
            source.getFirmware(),
            token,
            mapper.model(id));
        return imports.importAuthenticated(new ByteArrayInputStream(snapshot),
            selection,
            URI.create(source.getUrl()),
            token);
    }

    @Override
    public SpkArtifactDto importMatrixSelection(String id,
        ExternalMatrixSelectionDto selection,
        boolean redistributionConfirmed) throws Exception {
        if (!redistributionConfirmed) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_REDISTRIBUTION_REQUIRED);
        }
        return importMatrixSelection(find(id),
            selection,
            SpkOriginInput.external(null, false, id));
    }

    @Override
    public SpkArtifactDto importScheduledDraft(String id,
        String sourceUrl,
        ExternalMatrixSelectionDto selection) throws Exception {
        return importWorkflowDraft(id, sourceUrl, selection, null);
    }

    @Override
    public SpkArtifactDto importWorkflowDraft(String id,
        String sourceUrl,
        ExternalMatrixSelectionDto selection,
        String runId) throws Exception {
        ExternalSourceConfigDo source = find(id);
        if (!sourceUrl.equals(source.getUrl())) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_CHANGED);
        }
        return importMatrixSelection(source,
            selection,
            SpkOriginInput.external(runId, runId == null, id));
    }

    private SpkArtifactDto importMatrixSelection(ExternalSourceConfigDo source,
        ExternalMatrixSelectionDto selection,
        SpkOriginInput origin) throws Exception {
        String token = readToken(source);
        if (selection.useDownloadToken() && token == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_TOKEN_MISSING);
        }
        List<ExternalPackageDto> entries = catalogs.fetchTarget(source.getUrl(),
            selection.target(),
            token);
        return imports.importMatrixSelection(entries,
            selection,
            URI.create(source.getUrl()),
            selection.useDownloadToken() ? token : null,
            origin);
    }

    @Override
    public List<ExternalCatalogMatchDto> queryMatrix(String id,
        List<ExternalCatalogTargetDto> targets) {
        ExternalSourceConfigDo source = find(id);
        return catalogs.queryMatrix(source.getUrl(),
            targets,
            readToken(source));
    }

    @Override
    public List<ExternalCatalogTargetDto> loadMatrix(String id) {
        ExternalSourceConfigDo source = find(id);
        String stored = mapper.findMatrix(id);
        if (stored == null) {
            return List.of(ExternalCatalogTargetDto.configured(mapper.model(id),
                    source.getFirmware()));
        }
        try {
            return objectMapper.readValue(stored,
                new TypeReference<List<ExternalCatalogTargetDto>>() {});
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法读取已保存的第三方套件源目标矩阵",
                exception);
        }
    }

    @Override
    @Transactional
    public List<ExternalCatalogTargetDto> saveMatrix(String id,
        List<ExternalCatalogTargetDto> targets) {
        ExternalSourceConfigDo source = find(id);
        List<ExternalCatalogTargetDto> valid = catalogs.validateMatrix(source.getUrl(),
            targets);
        try {
            requirePublicationTargets(id, valid);
            mapper.saveMatrix(id, objectMapper.writeValueAsString(valid));
            return valid;
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("无法保存第三方套件源目标矩阵",
                exception);
        }
    }

    /** 避免移除仍被发布规则引用的目标，导致后续定时查询漏掉该设备。 */
    private void requirePublicationTargets(String id,
        List<ExternalCatalogTargetDto> matrix) {
        if (!matrix.containsAll(draftRules.publicationTargets(id, DsmTarget.DEFAULT))) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_MATRIX_IN_USE);
    }

    private String readToken(ExternalSourceConfigDo source) {
        String ciphertext = mapper.findToken(source.getId(), source.getUrl());
        return ciphertext == null ? null : decrypt(ciphertext);
    }

    private ExternalSourceConfigDo find(String id) {
        ExternalSourceConfigDo source = mapper.selectById(id);
        if (source == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_MISSING);
        }
        return source;
    }

    private String decrypt(String ciphertext) {
        try {
            return encryptor().decrypt(ciphertext);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_TOKEN_KEY_UNAVAILABLE);
        }
    }

    private TextEncryptor encryptor() {
        if (!masterKey.matches("[0-9a-f]{64}")) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_TOKEN_KEY_UNAVAILABLE);
        }
        return Encryptors.delux(masterKey, "49bf9a63db4855b8");
    }

    private ExternalSourceConfigDto toDto(ExternalSourceConfigDo record) {
        return new ExternalSourceConfigDto(record.getId(),
            record.getName(),
            record.getUrl(),
            record.getFirmware(),
            mapper.model(record.getId()));
    }
}
