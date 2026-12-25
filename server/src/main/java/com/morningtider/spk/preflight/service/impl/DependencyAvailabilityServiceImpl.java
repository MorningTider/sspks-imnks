package com.morningtider.spk.preflight.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.channel.component.ChannelAccess;
import com.morningtider.spk.channel.mapper.ReleaseChannelMapper;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto;
import com.morningtider.spk.preflight.service.DependencyAvailabilityService;
import com.morningtider.spk.preflight.service.impl.DependencyCatalog.Declarations;
import com.morningtider.spk.preflight.service.impl.DependencyFeedCache.Directory;
import com.morningtider.spk.preflight.service.impl.DependencyPlan.Result;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.source.component.SynologyDownloadCenter;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * 使用原始候选 SPK 和当前真实可见范围计算发布依赖。供源版本不复用上次的发布结论。
 */
@Service
public class DependencyAvailabilityServiceImpl
    implements DependencyAvailabilityService
{

    @Resource
    @Lazy
    private PackageStore store;

    @Resource
    @Lazy
    private DsmRepositoryService repository;

    @Resource
    @Lazy
    private DeviceService devices;

    @Resource
    @Lazy
    private ChannelAccess access;

    @Resource
    private ReleaseChannelMapper subscriptions;

    @Resource
    private DependencyFeedCache feeds;

    @Resource
    private SynologyDownloadCenter synology;

    @Override
    public DependencyAvailabilityDto inspect(String deviceId,
        String artifactId) {
        return inspectTarget(deviceId, artifactId, true);
    }

    @Override
    public DependencyAvailabilityDto inspectCached(String deviceId,
        String artifactId) {
        return inspectTarget(deviceId, artifactId, false);
    }

    @Override
    public DependencyAvailabilityDto evaluate(String artifactId,
        String firmware,
        DsmTarget target) {
        return analyze(null,
            store.verifyFile(artifactId),
            firmware,
            target,
            true);
    }

    @Override
    public DependencyAvailabilityDto evaluateCached(String artifactId,
        String firmware,
        DsmTarget target) {
        return evaluateVerified(store.verifyFile(artifactId), firmware, target);
    }

    @Override
    public DependencyAvailabilityDto evaluateVerified(SpkFileVerification file,
        String firmware,
        DsmTarget target) {
        return analyze(null, file, firmware, target, false);
    }

    private DependencyAvailabilityDto inspectTarget(String deviceId,
        String artifactId,
        boolean refresh) {
        DeviceDto device = devices.get(deviceId);
        DeviceSnapshotDto snapshot = access.requireOnline(device);
        return analyze(device,
            store.verifyFile(artifactId),
            snapshot.dsmVersion(),
            DsmTarget.device(snapshot.model(), snapshot.architecture()),
            refresh);
    }

    private DependencyAvailabilityDto analyze(DeviceDto device,
        SpkFileVerification file,
        String firmware,
        DsmTarget target,
        boolean refresh) {
        String artifactId = file.id();
        SpkArtifactDto item = store.find(artifactId, false);
        Map<String, String> info;
        String ini;
        try {
            info = SpkInspector.inspect(file.file());
            ini = SpkInspector.inspectDsmConfiguration(file.file()).dependencies();
            BasicFileAttributes now = Files.readAttributes(file.file(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            BasicFileAttributes before = file.attributes();
            if (!now.isRegularFile() ||
                now.size() != before.size() ||
                now.size() != item.getSizeBytes() ||
                !now.lastModifiedTime().equals(before.lastModifiedTime()) ||
                !Objects.equals(now.fileKey(), before.fileKey())) {
                throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID);
            }
        } catch (IOException error) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                error);
        }
        if (!item.getPackageId().equals(info.get("package")) ||
            !item.getVersion().equals(info.get("version")) ||
            !item.getSha256().equals(file.sha256())) throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID);
        Declarations root = Declarations.parse(info, ini, firmware);
        Set<String> warnings = new LinkedHashSet<>();
        Directory external = Directory.NONE;
        List<SpkArtifactDto> published = List.of();
        boolean required = root
            .required()
            .stream()
            .anyMatch(rule -> !rule.conflict());
        if (required || !root.recommended().isEmpty()) {
            if (target == null || !DsmCompatibility.supportedMinimum(firmware)) {
                if (required) root = Declarations.error("缺少有效目标机型或 DSM 版本，无法核验依赖");
                else warnings.add("缺少有效目标，暂时无法核实推荐依赖。");
            } else {
                external = feeds.read(firmware, target, refresh);
                published = repository.compatiblePublished(firmware, target);
            }
        }
        DependencyCatalog catalog = new DependencyCatalog(store,
            access,
            subscriptions,
            device,
            firmware,
            published,
            external,
            synology.lookup(target, firmware, refresh),
            warnings);
        Result result = new DependencyPlan(item.getPackageId(),
            item.getVersion(),
            root,
            catalog).resolve();
        warnings.addAll(result.warnings());
        return new DependencyAvailabilityDto(device == null ? null : device.id(),
            artifactId,
            item.getPackageId(),
            item.getVersion(),
            item.getSha256(),
            System.currentTimeMillis(),
            device == null ? null : device.lastSyncAt(),
            result.allowed(),
            external.checked(),
            result.order(),
            List.copyOf(warnings),
            result.items());
    }
}
