package com.morningtider.spk.device.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.dto.DeviceSupplyDto;
import com.morningtider.spk.device.dto.DeviceSupplyDto.Impact;
import com.morningtider.spk.device.exception.DeviceErrorCode;
import com.morningtider.spk.device.exception.DeviceException;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.device.service.DeviceSupplyService;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.support.DsmSupplyPolicy;
import com.morningtider.spk.repository.support.DsmSupplyPolicy.Candidate;
import com.morningtider.spk.repository.support.DsmSupplyPolicy.Rollback;
import com.morningtider.spk.signing.exception.SigningException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 按一次读取的本地制品集模拟所有已知机型。预览与真实回退共用候选排序和下架计划，
 * 设备目标回退在写入事务中重算影响范围，复用全局回退的审批检查。
 */
@Service
public class DeviceSupplyServiceImpl implements DeviceSupplyService {

    @Resource
    private DsmRepositoryService repository;

    @Resource
    private DeviceService devices;

    @Resource
    private PackageStore store;

    @Resource
    private DsmArtifactIndex index;

    @Resource
    private PlatformSettingsService settings;

    @Resource
    private SpkSourceService sources;

    @Value("${platform.repository-base-url}")
    private String publicBase;

    @Override
    public DeviceSupplyDto preview(String deviceId, String artifactId) {
        return preview(deviceId, artifactId, false);
    }

    @Override
    public DeviceSupplyDto devicePreview(String deviceId, String artifactId) {
        return preview(deviceId, artifactId, true);
    }

    @Override
    @Transactional
    public void rollback(String deviceId,
        String artifactId,
        String confirmation,
        String actor) {
        DeviceSupplyDto plan = devicePreview(deviceId, artifactId);
        if (!plan.canRollback() ||
            plan.confirmation() == null ||
            !plan.confirmation().equals(confirmation) ||
            !plan.device().freshForAcceptance(System.currentTimeMillis())) {
            throw new DeviceException(DeviceErrorCode.SUPPLY_CHANGED);
        }
        DeviceSnapshotDto snapshot = plan.device().snapshot();
        repository.rollbackForDevice(snapshot.dsmVersion(),
            plan.selected().getPackageId(),
            artifactId,
            plan.current().getVersion(),
            actor,
            target(snapshot),
            plan.affected().stream().map(SpkArtifactDto::getId).toList());
    }

    private DeviceSupplyDto preview(String deviceId,
        String artifactId,
        boolean deviceTarget) {
        List<DeviceDto> inventory = devices.list();
        DeviceDto device = inventory
            .stream()
            .filter(item -> deviceId.equals(item.id()))
            .findFirst()
            .orElseThrow(() -> new DeviceException(DeviceErrorCode.MISSING));
        DsmTarget target = target(device.snapshot());
        if (target == null) throw new DeviceException(DeviceErrorCode.NO_SNAPSHOT);
        String firmware = device.snapshot().dsmVersion();
        SpkArtifactDto selected = store.find(artifactId, false);
        List<Candidate> published = published(selected.getPackageId());
        SpkArtifactDto current = offered(published, firmware, target);
        Candidate choice = verified(selected);
        String mismatch =
            choice == null
                ? "目标文件不可用或摘要校验失败，无法确认兼容性"
                : DsmCompatibility.mismatch(choice.index().info(),
                      firmware,
                      target);
        String baseline = deviceTarget
            ? firmware
            : settings.acceptanceFirmware();
        DsmTarget machine = deviceTarget ? target : DsmTarget.DEFAULT;
        String model = deviceTarget ? machine.unique() : DsmTarget.LEGACY_MODEL;
        String blocked =
            choice == null
                ? mismatch
                : blocked(published, choice, baseline, machine, model);
        if (deviceTarget &&
            !device.freshForAcceptance(System.currentTimeMillis())) blocked =
            "设备已停用或快照过期，请先刷新供源状态并核对最近五分钟的在线清单";
        Rollback plan = null;
        if (blocked == null) {
            plan = DsmSupplyPolicy.rollback(published,
                choice,
                baseline,
                machine);
            blocked = checkSources(plan);
        }
        List<Impact> impacts = new ArrayList<>();
        List<SpkArtifactDto> removed = List.of();
        SpkArtifactDto after = current;
        if (blocked == null) {
            removed = plan.removed().stream().map(Candidate::artifact).toList();
            after = offered(plan.remaining(), firmware, target);
            for (DeviceDto known : inventory) {
                DsmTarget other = target(known.snapshot());
                if (other == null) continue;
                String dsm = known.snapshot().dsmVersion();
                SpkArtifactDto before = offered(published, dsm, other);
                SpkArtifactDto next = offered(plan.remaining(), dsm, other);
                if (!Objects.equals(before, next)) impacts.add(new Impact(known, before, next));
            }
        }
        String reason =
            blocked == null
                ? localReason(mismatch, selected, current, after)
                : blocked;
        return new DeviceSupplyDto(device,
            current,
            selected,
            after,
            mismatch == null,
            mismatch == null ? "机型、架构及 DSM 版本符合套件声明" : mismatch,
            reason == null,
            blocked == null,
            reason == null ? "全局切换后，该设备将看到所选历史制品" : reason,
            "仅预览平台正式源，不含第三方源。本次按 " +
                model +
                " 和 DSM " +
                baseline +
                " 筛选高版本并全局下架，相关验收地址随之失效，该套件的自动发布会暂停。" +
                "下方仅列出已有快照且供源会变化的设备。",
            removed,
            impacts,
            deviceTarget && reason == null
                ? confirmation(device, current, selected, removed, impacts)
                : null);
    }

    // 仅用于检测预览后的变化。授权取决于管理员身份、设备清单和发布审批，不能凭标识放行。
    private String confirmation(DeviceDto device,
        SpkArtifactDto current,
        SpkArtifactDto selected,
        List<SpkArtifactDto> removed,
        List<Impact> impacts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            append(digest,
                device.id(),
                device.revision(),
                device.lastSyncAt(),
                device.snapshot().model(),
                device.snapshot().architecture(),
                device.snapshot().dsmVersion());
            artifact(digest, current);
            artifact(digest, selected);
            append(digest, removed.size());
            for (SpkArtifactDto item : removed) artifact(digest, item);
            for (Impact impact : impacts) {
                DeviceDto known = impact.device();
                append(digest,
                    known.id(),
                    known.revision(),
                    known.name(),
                    known.snapshot().model(),
                    known.snapshot().architecture(),
                    known.snapshot().dsmVersion());
                artifact(digest, impact.current());
                artifact(digest, impact.after());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private void artifact(MessageDigest digest, SpkArtifactDto value) {
        if (value == null) append(digest, "empty");
        else append(digest,
            "artifact",
            value.getId(),
            value.getSha256(),
            value.getVersion(),
            value.getState());
    }

    private void append(MessageDigest digest, Object... values) {
        for (Object value : values) {
            byte[] bytes = String.valueOf(value).getBytes(StandardCharsets.UTF_8);
            digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) ':');
            digest.update(bytes);
        }
    }

    private DsmTarget target(DeviceSnapshotDto snapshot) {
        if (snapshot == null ||
            snapshot.dsmVersion() == null ||
            snapshot.dsmVersion().isBlank()) return null;
        return DsmTarget.device(snapshot.model(), snapshot.architecture());
    }

    private List<Candidate> published(String packageId) {
        if (publicBase.isBlank()) return List.of();
        List<Candidate> available = new ArrayList<>();
        for (SpkArtifactDto artifact : store.publishedVersions(packageId)) {
            if (!SpkVersion.isNumeric(artifact.getVersion())) continue;
            try {
                available.add(new Candidate(artifact,
                        index.read(store.catalogFile(artifact.getId()),
                            artifact.getSha256(),
                            false)));
            } catch (ArtifactException failure) {
                if (failure.getStatus().value() != 404) throw failure;
            } catch (IOException ignored) {
                // 与正式源一致，跳过无法核实的历史文件。
            }
        }
        return available;
    }

    private Candidate verified(SpkArtifactDto selected) {
        try {
            SpkFileVerification file = store.verifyFile(selected.getId());
            return new Candidate(selected,
                index.read(file.file(), file.sha256(), false));
        } catch (IOException | SigningException ignored) {
            return null;
        } catch (ArtifactException error) {
            if (ArtifactErrorCode.SPK_STATE_CONFLICT.getCode().equals(error.getErrorCode()) ||
                ArtifactErrorCode.SPK_REVIEW_FILE_INVALID.getCode().equals(error.getErrorCode())) return null;
            throw error;
        }
    }

    private SpkArtifactDto offered(List<Candidate> candidates,
        String firmware,
        DsmTarget target) {
        return candidates
            .stream()
            .filter(item ->
                DsmSupplyPolicy.compatible(item.index().info(),
                    firmware,
                    target))
            .reduce((left, right) ->
                DsmSupplyPolicy.latest(left, right, target))
            .map(Candidate::artifact)
            .orElse(null);
    }

    private String blocked(List<Candidate> published,
        Candidate choice,
        String baseline,
        DsmTarget machine,
        String model) {
        if (publicBase.isBlank()) return "平台尚未配置正式源地址";
        String ineligible = DsmSupplyPolicy.ineligible(choice.artifact());
        if (ineligible != null) return ineligible;
        if (DsmSupplyPolicy.enabled(choice.index().info(), "beta")) return "测试版不能作为正式源回退目标";
        String mismatch = DsmCompatibility.mismatch(choice.index().info(),
            baseline,
            machine);
        if (mismatch != null) return ("本次回退要求兼容 " + model + "，" + mismatch);
        SpkArtifactDto current = offered(published, baseline, machine);
        if (current == null) return "现有回退入口未找到兼容的已发布版本";
        if (SpkVersion.compare(current.getVersion(),
                choice.artifact().getVersion()) <= 0) {
            return ("所选版本必须低于回退入口当前供源版本 " + current.getVersion());
        }
        return null;
    }

    private String checkSources(Rollback plan) {
        try {
            for (Candidate candidate : plan.checks()) {
                sources.requireAllowed(candidate.artifact(), null);
            }
            return null;
        } catch (SigningException blocked) {
            return blocked.getMessage();
        } catch (ArtifactException error) {
            if (ArtifactErrorCode.SPK_SOURCE_BLOCKED.getCode().equals(error.getErrorCode())) {
                return "所选制品或同版本候选不符合当前发布来源策略";
            }
            throw error;
        }
    }

    private String localReason(String mismatch,
        SpkArtifactDto selected,
        SpkArtifactDto current,
        SpkArtifactDto after) {
        if (mismatch != null) return "全局操作可执行，但所选制品不兼容该设备";
        if (after == null || !selected.getId().equals(after.getId())) {
            return "全局操作可执行，但该设备仍会选用其他制品";
        }
        if (current == null) return "该设备尚无供源版本，切换后将首次提供所选制品";
        if (SpkVersion.compare(current.getVersion(), selected.getVersion()) <= 0) {
            return "切换后该设备的供源版本不会降低";
        }
        return null;
    }
}
