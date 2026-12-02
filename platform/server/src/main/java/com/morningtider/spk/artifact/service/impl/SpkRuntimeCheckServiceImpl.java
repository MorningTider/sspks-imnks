package com.morningtider.spk.artifact.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkRuntimeCheckDto;
import com.morningtider.spk.artifact.entity.SpkRuntimeCheckDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkRuntimeCheckMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkRuntimeCheckService;
import jakarta.annotation.Resource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 按 SHA-256 绑定实机验证记录，追加保存每次结果。
 */
@Service
public class SpkRuntimeCheckServiceImpl implements SpkRuntimeCheckService {

    @Resource
    private PackageStore packages;

    @Resource
    private SpkRuntimeCheckMapper checks;

    @Override
    public List<SpkRuntimeCheckDto> list(String id) {
        packages.find(id, false);
        return checks
            .selectList(Wrappers.lambdaQuery(SpkRuntimeCheckDo.class)
                    .eq(SpkRuntimeCheckDo::getArtifactId, id)
                    .orderByDesc(SpkRuntimeCheckDo::getCheckedAt,
                        SpkRuntimeCheckDo::getId)
                    .last("LIMIT 50"))
            .stream()
            .map(this::toDto)
            .toList();
    }

    @Override
    public SpkRuntimeCheckDto record(String id, SpkRuntimeCheckDto input) {
        if (input.firmware() == null ||
            !input.firmware().matches("7[.][0-9]{1,3}-[0-9]{1,10}") ||
            (!"PASSED".equals(input.result()) &&
                !"FAILED".equals(input.result())) ||
            input.notes() == null ||
            input.notes().isBlank() ||
            input.notes().length() > 1000) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_INVALID);
        }
        SpkArtifactDto artifact = packages.find(id, false);
        if (!artifact.getSha256().equalsIgnoreCase(input.sha256())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_DIGEST_CHANGED);
        }
        packages.verificationFile(id);
        SpkRuntimeCheckDo record = new SpkRuntimeCheckDo();
        record.setId(UUID.randomUUID().toString());
        record.setArtifactId(id);
        record.setSha256(artifact.getSha256());
        record.setFirmware(input.firmware());
        record.setResult(input.result());
        record.setNotes(input.notes().strip());
        record.setActor(input.actor());
        record.setCheckedAt(Instant.now().toString());
        checks.insert(record);
        return toDto(record);
    }

    private SpkRuntimeCheckDto toDto(SpkRuntimeCheckDo row) {
        return new SpkRuntimeCheckDto(row.getSha256(),
            row.getFirmware(),
            row.getResult(),
            row.getNotes(),
            row.getActor(),
            row.getCheckedAt());
    }
}
