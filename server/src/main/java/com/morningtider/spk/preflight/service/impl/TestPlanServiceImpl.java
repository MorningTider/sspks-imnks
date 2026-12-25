package com.morningtider.spk.preflight.service.impl;

import com.morningtider.spk.acceptance.exception.AcceptanceErrorCode;
import com.morningtider.spk.acceptance.exception.AcceptanceException;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.device.dto.DeviceDto;
import com.morningtider.spk.device.dto.DevicePackageDto;
import com.morningtider.spk.device.dto.DeviceSnapshotDto;
import com.morningtider.spk.device.service.DeviceService;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto;
import com.morningtider.spk.preflight.dto.DependencyAvailabilityDto.Item;
import com.morningtider.spk.preflight.dto.TestPlanDto;
import com.morningtider.spk.preflight.dto.TestPlanDto.File;
import com.morningtider.spk.preflight.dto.TestPlanDto.Step;
import com.morningtider.spk.preflight.service.DependencyAvailabilityService;
import com.morningtider.spk.preflight.service.TestPlanService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 锁定解算器选择的精确制品。未验证的第三方目录项或无匹配历史文件时不能导出。
 */
@Service
public class TestPlanServiceImpl implements TestPlanService {

    @Resource
    private DeviceService devices;

    @Resource
    private DependencyAvailabilityService availability;

    @Resource
    private PackageStore store;

    @Resource
    private SpkSourceMapper origins;

    @Resource
    private SpkSourceService sources;

    @Override
    public TestPlanDto prepare(String deviceId, String artifactId) {
        DeviceDto device = devices.get(deviceId);
        if (!"TEST".equals(device.environment()) ||
            !device.freshForAcceptance(System.currentTimeMillis())) throw new AcceptanceException(AcceptanceErrorCode.DEVICE);
        DeviceSnapshotDto snapshot = device.snapshot();
        DependencyAvailabilityDto report = availability.inspect(deviceId,
            artifactId);
        if (!report.canPublish() ||
            !Objects.equals(report.sampledAt(), device.lastSyncAt())) throw invalid();
        Map<String, String> required = new LinkedHashMap<>();
        List<Step> steps = new ArrayList<>();
        for (Item item : report.items()) {
            if ("REQUIRED".equals(item.kind()) &&
                "INSTALLED".equals(item.selectedSource())) required.put(item.packageId(), item.selectedVersion());
        }
        for (String key : report.installationOrder()) {
            Item item = report
                .items()
                .stream()
                .filter(i ->
                        "REQUIRED".equals(i.kind()) &&
                        key.equals(i.packageId() + " " + i.selectedVersion()) &&
                        i.selectedArtifactId() != null)
                .findFirst()
                .orElseThrow(TestPlanServiceImpl::invalid);
            steps.add(step(snapshot,
                    item.packageId(),
                    item.selectedVersion(),
                    item.selectedArtifactId()));
        }
        Step app = step(snapshot,
            report.packageId(),
            report.version(),
            artifactId);
        if (!app.target().sha256().equals(report.sha256())) throw invalid();
        steps.add(app);
        DeviceDto current = devices.get(deviceId);
        if (!current.equals(device) ||
            !current.freshForAcceptance(System.currentTimeMillis())) throw new AcceptanceException(AcceptanceErrorCode.STALE);
        return new TestPlanDto(UUID.randomUUID().toString(),
            deviceId,
            "TEST",
            snapshot.model(),
            snapshot.dsmVersion(),
            device.lastSyncAt(),
            System.currentTimeMillis() + 1800000L,
            required,
            steps);
    }

    private Step step(DeviceSnapshotDto snapshot,
        String id,
        String version,
        String artifactId) {
        File target = file(snapshot,
            store.find(artifactId, false),
            id,
            version);
        DevicePackageDto installed = snapshot
            .packages()
            .stream()
            .filter(pkg -> id.equals(pkg.packageId()))
            .findFirst()
            .orElse(null);
        if (installed == null) return new Step(id, target, null);
        if (!SpkVersion.isNumeric(installed.version()) ||
            SpkVersion.compare(version, installed.version()) <= 0) throw invalid();
        List<SpkArtifactDto> old = store
            .versionsForAdmin(id)
            .stream()
            .filter(item ->
                    installed.version().equals(item.getVersion()) &&
                    allowed(item) &&
                    compatible(snapshot, item))
            .toList();
        if (old.size() != 1) throw invalid();
        return new Step(id,
            target,
            file(snapshot, old.getFirst(), id, installed.version()));
    }

    private File file(DeviceSnapshotDto snapshot,
        SpkArtifactDto item,
        String id,
        String version) {
        SpkOriginDo origin = origins.original(item.getId());
        if (!allowed(item) ||
            !id.equals(item.getPackageId()) ||
            !version.equals(item.getVersion()) ||
            !SpkVersion.isNumeric(version) ||
            origin == null ||
            !"BUILD".equals(origin.getKind()) ||
            !StringUtils.hasText(origin.getRunId()) ||
            !StringUtils.hasText(origin.getBuildRevisionId())) throw invalid();
        sources.requireAllowed(item, null);
        if (!compatible(snapshot, item)) throw invalid();
        return new File(item.getId(), version, item.getSha256());
    }

    private boolean compatible(DeviceSnapshotDto snapshot,
        SpkArtifactDto item) {
        SpkFileVerification verified = store.verifyFile(item.getId());
        try {
            Map<String, String> info = SpkInspector.inspect(verified.file());
            return (item.getSha256().equals(verified.sha256()) &&
                item.getPackageId().equals(info.get("package")) &&
                item.getVersion().equals(info.get("version")) &&
                !StringUtils.hasText(info.get("install_replace_packages")) &&
                DsmCompatibility.matches(info,
                    snapshot.dsmVersion(),
                    DsmTarget.device(snapshot.model(), snapshot.architecture())));
        } catch (IOException e) {
            throw new AcceptanceException(AcceptanceErrorCode.ARTIFACT, e);
        }
    }

    private static boolean allowed(SpkArtifactDto item) {
        return Set.of("APPROVED", "PUBLISHED").contains(item.getState());
    }

    private static AcceptanceException invalid() {
        return new AcceptanceException(AcceptanceErrorCode.PLAN);
    }
}
