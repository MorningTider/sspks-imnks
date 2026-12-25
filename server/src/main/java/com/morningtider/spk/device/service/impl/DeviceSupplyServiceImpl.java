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
import com.morningtider.spk.repository.support.DsmSupplyPolicy;
import com.morningtider.spk.repository.support.DsmSupplyPolicy.Candidate;
import com.morningtider.spk.repository.support.DsmSupplyPolicy.Rollback;
import com.morningtider.spk.signing.exception.SigningException;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 按一次读取的本地制品集模拟所有已知机型。预览与真实回退共用候选排序和下架计划，
 * 不写索引、发布记录或暂停标记，不调用外部源和设备。
 */
@Service
public class DeviceSupplyServiceImpl implements DeviceSupplyService {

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
        String baseline = settings.acceptanceFirmware();
        String blocked =
            choice == null ? mismatch : blocked(published, choice, baseline);
        Rollback plan = null;
        if (blocked == null) {
            plan = DsmSupplyPolicy.rollback(published, choice, baseline);
            blocked = checkSources(plan);
        }
        List<Impact> impacts = new ArrayList<>();
        List<SpkArtifactDto> removed = List.of();
        SpkArtifactDto after = current;
        if (blocked == null) {
            removed = plan.removed().stream().map(Candidate::artifact).toList();
            after = offered(plan.remaining(), firmware, target);
            for (DeviceDto known : inventory) {
                DsmTarget machine = target(known.snapshot());
                if (machine == null) continue;
                String dsm = known.snapshot().dsmVersion();
                SpkArtifactDto before = offered(published, dsm, machine);
                SpkArtifactDto next = offered(plan.remaining(), dsm, machine);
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
            "仅预览平台正式源，不含第三方源。现有回退按 DS920+ 和 DSM " +
                baseline +
                " 筛选高版本并全局下架，相关验收地址随之失效，该套件的自动发布会暂停。" +
                "下方仅列出已有快照且供源会变化的设备。",
            removed,
            impacts);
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
        String baseline) {
        if (publicBase.isBlank()) return "平台尚未配置正式源地址";
        String ineligible = DsmSupplyPolicy.ineligible(choice.artifact());
        if (ineligible != null) return ineligible;
        if (DsmSupplyPolicy.enabled(choice.index().info(), "beta")) return "测试版不能作为正式源回退目标";
        String mismatch = DsmCompatibility.mismatch(choice.index().info(),
            baseline,
            DsmTarget.DEFAULT);
        if (mismatch != null) return "现有回退入口要求兼容 DS920+，" + mismatch;
        SpkArtifactDto current = offered(published,
            baseline,
            DsmTarget.DEFAULT);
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
