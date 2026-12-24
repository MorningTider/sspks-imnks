package com.morningtider.spk.artifact.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkRuntimeCheckDto;
import com.morningtider.spk.artifact.dto.SpkRuntimeCheckInputDto;
import com.morningtider.spk.artifact.entity.SpkRuntimeCheckDo;
import com.morningtider.spk.artifact.entity.SpkRuntimeCheckTargetDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkRuntimeCheckMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkRuntimeCheckService;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 按 SHA-256 绑定实机验证记录，追加保存每次结果。
 */
@Service
public class SpkRuntimeCheckServiceImpl implements SpkRuntimeCheckService {

    @Resource
    private PackageStore packages;

    @Resource
    private SpkRuntimeCheckMapper checks;

    @Resource
    private DeviceService devices;

    @Resource
    private TransactionTemplate transactions;

    @Override
    public List<SpkRuntimeCheckDto> list(String id) {
        packages.find(id, false);
        return checks.recent(id).stream().map(this::toDto).toList();
    }

    @Override
    public SpkRuntimeCheckDto record(String id, SpkRuntimeCheckInputDto input) {
        boolean bound = input.deviceId() != null;
        if (bound != (input.sampledAt() != null) ||
            (bound && input.deviceId().isBlank()) ||
            input.firmware() == null ||
            !input
                .firmware()
                .matches(bound
                        ? "[0-9]{1,3}[.][0-9]{1,3}-[0-9]{1,10}"
                        : "7[.][0-9]{1,3}-[0-9]{1,10}") ||
            (!"PASSED".equals(input.result()) &&
                !"FAILED".equals(input.result()) &&
                !"INCOMPLETE".equals(input.result())) ||
            input.notes() == null ||
            input.notes().isBlank() ||
            input.notes().length() > 1000) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_INVALID);
        }
        SpkArtifactDto artifact = packages.find(id, false);
        if (!artifact.getSha256().equalsIgnoreCase(input.sha256())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_DIGEST_CHANGED);
        }
        Path file = packages.verificationFile(id);
        Map<String, String> info =
            bound && "PASSED".equals(input.result()) ? readInfo(file) : null;
        SpkRuntimeCheckDo record = new SpkRuntimeCheckDo();
        record.setId(UUID.randomUUID().toString());
        record.setArtifactId(id);
        record.setSha256(artifact.getSha256());
        record.setFirmware(input.firmware());
        record.setResult(input.result());
        record.setNotes(input.notes().strip());
        record.setActor(input.actor());
        record.setCheckedAt(Instant.now().toString());
        // 文件校验在事务外完成。先取得 SQLite 写锁再读取设备，避免采样在登记过程中被替换。
        transactions.executeWithoutResult(status -> {
            checks.insert(record);
            if (bound) {
                record.setTarget(target(input, artifact, info));
                if (checks.insertTarget(record) != 1) {
                    throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_STALE);
                }
            }
        });
        return toDto(record);
    }

    private Map<String, String> readInfo(Path file) {
        try {
            return SpkInspector.inspect(file);
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                exception);
        }
    }

    private SpkRuntimeCheckTargetDo target(SpkRuntimeCheckInputDto input,
        SpkArtifactDto artifact,
        Map<String, String> info) {
        DeviceDto device = devices.get(input.deviceId());
        DeviceSnapshotDto snapshot = device.snapshot();
        long now = System.currentTimeMillis();
        if (!input.deviceId().equals(device.id()) ||
            !device.freshForAcceptance(now) ||
            !input.sampledAt().equals(device.lastSyncAt()) ||
            !input.firmware().equals(snapshot.dsmVersion()) ||
            snapshot.packages() == null) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_STALE);
        }
        DsmTarget target = DsmTarget.device(snapshot.model(),
            snapshot.architecture());
        // 引入 Agent 之前的 SSH 快照没有 source 字段。
        String channel = snapshot.source() == null ? "SSH" : snapshot.source();
        if (target == null || !List.of("SSH", "AGENT").contains(channel)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_STALE);
        }
        DevicePackageDto installed = snapshot
            .packages()
            .stream()
            .filter(item -> artifact.getPackageId().equals(item.packageId()))
            .findFirst()
            .orElse(null);
        if ("PASSED".equals(input.result()) &&
            (installed == null ||
                !"RUNNING".equals(installed.status()) ||
                !artifact.getVersion().equals(installed.version()) ||
                !artifact.getPackageId().equals(info.get("package")) ||
                !artifact.getVersion().equals(info.get("version")) ||
                !DsmCompatibility.matches(info, input.firmware(), target))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_RUNTIME_CHECK_MISMATCH);
        }
        SpkRuntimeCheckTargetDo evidence = new SpkRuntimeCheckTargetDo();
        evidence.setDeviceId(device.id());
        evidence.setModel(snapshot.model());
        evidence.setArchitecture(snapshot.architecture());
        evidence.setSampledAt(device.lastSyncAt());
        evidence.setChannel(channel);
        if (installed != null) {
            evidence.setInstalledVersion(installed.version());
            evidence.setPackageStatus(installed.status());
        }
        return evidence;
    }

    private SpkRuntimeCheckDto toDto(SpkRuntimeCheckDo row) {
        SpkRuntimeCheckTargetDo target = row.getTarget();
        return new SpkRuntimeCheckDto(row.getSha256(),
            row.getFirmware(),
            row.getResult(),
            row.getNotes(),
            row.getActor(),
            row.getCheckedAt(),
            target == null ? null : target.getDeviceId(),
            target == null ? null : target.getModel(),
            target == null ? null : target.getArchitecture(),
            target == null ? null : target.getSampledAt(),
            target == null ? null : target.getInstalledVersion(),
            target == null ? null : target.getPackageStatus(),
            target == null ? null : target.getChannel());
    }
}
