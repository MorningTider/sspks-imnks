package com.morningtider.spk.source.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.source.dto.ExternalSourceConfigDto;
import com.morningtider.spk.source.entity.ExternalSourceConfigDo;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalSourceConfigMapper;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import jakarta.annotation.Resource;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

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
    private ExternalCatalogService catalogs;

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
    public ExternalSourceConfigDto save(String id,
        ExternalSourceConfigDto config) {
        if (config.name() == null ||
            config.name().isBlank() ||
            config.name().length() > 120 ||
            config.name().chars().anyMatch(Character::isISOControl)) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CONFIG_INVALID);
        }
        catalogs.validateSource(config.url(), config.firmware());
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
        return toDto(record);
    }

    private ExternalSourceConfigDto toDto(ExternalSourceConfigDo record) {
        return new ExternalSourceConfigDto(record.getId(),
            record.getName(),
            record.getUrl(),
            record.getFirmware());
    }
}
