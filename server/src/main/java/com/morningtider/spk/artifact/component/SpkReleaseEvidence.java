package com.morningtider.spk.artifact.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy.ReleaseRule;
import com.morningtider.spk.artifact.dto.StableEvidence;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper.PublishedVariant;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.verification.dto.VerificationDto.Check;
import com.morningtider.spk.verification.dto.VerificationDto.Findings;
import com.morningtider.spk.verification.entity.VerificationReportDo;
import com.morningtider.spk.verification.mapper.VerificationMapper;
import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 在公开发布事务内按套件复核验收覆盖范围。只消费平台既有记录，不发起设备操作。
 */
@Component
public class SpkReleaseEvidence {

    private static final List<String> CHECKS = List.of("archive",
        "install",
        "process",
        "upgrade",
        "restart",
        "business",
        "backup");

    @Resource
    private SpkSourceService policies;

    @Resource
    private SpkSourceMapper sources;

    @Resource
    private SpkArtifactMapper artifacts;

    @Resource
    private VerificationMapper reports;

    @Resource
    private SpkAcceptanceRelease devices;

    @Resource
    private ObjectMapper json;

    /**
     * 查看该制品按最近实机验收或首次入库运行取得的证据。
     *
     * @param artifact 制品
     * @return 供人工核对的覆盖范围，不等于授权发布
     */
    public StableEvidence preview(SpkArtifactDto artifact) {
        return inspect(artifact,
            sources.latestAcceptance(artifact.getId()),
            rule(artifact),
            true);
    }

    /**
     * 手动、自动、矩阵和重新发布都在状态写入前重新判断。
     *
     * @param artifact 当前制品
     * @param runId 申请发布的运行，手动入口为空
     * @throws ArtifactException 未取得当前版本的适用证据
     */
    public void require(SpkArtifactDto artifact, String runId) {
        ReleaseRule rule = rule(artifact);
        if (rule != null &&
            !inspect(artifact, runId, rule, false).missing().isEmpty()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_STABLE_EVIDENCE);
        }
    }

    /**
     * 同名重发只使用本次运行可用的真实验收报告。额外的选测项缺测不覆盖已通过的运行检查。
     *
     * @param artifact 本次拟发布的制品
     * @param runId 发起发布的流水线运行
     * @return 报告是否匹配制品且完成全部运行检查
     */
    public boolean runtimePassed(SpkArtifactDto artifact, String runId) {
        if (runId == null || runId.isBlank()) return false;
        VerificationReportDo row = reports.releaseReport(runId,
            artifact.getId());
        if (row == null ||
            !("PASSED".equals(row.getStatus()) ||
                "UNCOVERED".equals(row.getStatus()))) return false;
        Findings report = report(artifact, runId, row);
        return report != null && runtimePassed(report, passedChecks(report));
    }

    private Set<String> passedChecks(Findings report) {
        Set<String> passed = new HashSet<>();
        if (report != null) {
            for (Check check : report.checks()) {
                if ("PASSED".equals(check.status())) passed.add(check.id());
            }
        }
        return passed;
    }

    private boolean runtimePassed(Findings report, Set<String> passed) {
        return (("CROSS".equals(report.scope()) ||
                "REPLAY".equals(report.scope())) &&
            passed.containsAll(List.of("archive", "process", "upgrade", "restart")));
    }

    private ReleaseRule rule(SpkArtifactDto artifact) {
        return policies
            .current()
            .releaseRules()
            .stream()
            .filter(rule -> artifact.getPackageId().equals(rule.packageId()))
            .findFirst()
            .orElse(null);
    }

    private StableEvidence inspect(SpkArtifactDto artifact,
        String runId,
        ReleaseRule rule,
        boolean preview) {
        String run = runId;
        if (run == null) {
            SpkOriginDo original = sources.original(artifact.getId());
            if (original != null) run = original.getRunId();
        }
        VerificationReportDo row =
            run == null ? null : reports.releaseReport(run, artifact.getId());
        Findings report = report(artifact, run, row);
        Set<String> passed = passedChecks(report);
        String baseline = artifacts
            .activeVariants(artifact.getPackageId())
            .stream()
            .filter(v -> SpkArchitecture.overlaps(artifact.getArch(), v.arch()))
            .map(PublishedVariant::version)
            .filter(SpkVersion::isNumeric)
            .filter(version ->
                    SpkVersion.isNumeric(artifact.getVersion()) &&
                    SpkVersion.compare(version, artifact.getVersion()) < 0)
            .max(SpkVersion::compare)
            .orElse(null);
        boolean device =
            (preview || (rule != null && rule.device())) &&
            devices.devicePassed(artifact.getId(), runId, preview);
        List<String> missing = new ArrayList<>();
        if (rule != null) {
            if (report == null) missing.add("report");
            else {
                if (!runtimePassed(report, passed)) missing.add("runtime");
                if ("FIRST_OR_CROSS".equals(rule.mode()) &&
                    baseline == null &&
                    artifacts
                        .publicationVariants(artifact.getPackageId(),
                            artifact.getId())
                        .stream()
                        .noneMatch(v ->
                            SpkArchitecture.overlaps(artifact.getArch(),
                                v.arch()))) {
                    if (!passed.contains("install")) missing.add("install");
                } else if (!"REPLAY_OR_CROSS".equals(rule.mode()) &&
                    (!"CROSS".equals(report.scope()) ||
                        baseline == null ||
                        !baseline.equals(report.previousVersion()))) {
                    missing.add("cross");
                }
                if (rule.business() && !passed.contains("business")) missing.add("business");
                if (rule.backup() && !passed.contains("backup")) missing.add("backup");
            }
            if (rule.device() && !device) missing.add("device");
        }
        return new StableEvidence(rule == null ? null : rule.mode(),
            baseline,
            report == null ? null : report.scope(),
            report == null ? null : report.previousVersion(),
            row == null
                ? "MISSING"
                : report == null &&
                    !"FAILED".equals(row.getStatus()) &&
                    !"RUNNING".equals(row.getStatus())
                  ? "INVALID"
                  : row.getStatus(),
            CHECKS.stream().filter(passed::contains).toList(),
            List.copyOf(missing),
            device);
    }

    private Findings report(SpkArtifactDto artifact,
        String run,
        VerificationReportDo row) {
        if (row == null ||
            row.getReportJson() == null ||
            reports.blocked(run, List.of(artifact.getId()), false)) return null;
        try {
            Findings report = json.readValue(row.getReportJson(),
                Findings.class);
            if (report == null ||
                report.schemaVersion() != 1 ||
                !artifact.getSha256().equalsIgnoreCase(report.sha256()) ||
                !artifact.getPackageId().equals(report.packageId()) ||
                !artifact.getVersion().equals(report.version()) ||
                !row.getStatus().equals(report.status()) ||
                report.checks() == null) return null;
            Set<String> ids = new HashSet<>();
            for (Check check : report.checks()) {
                if (check == null ||
                    check.id() == null ||
                    !ids.add(check.id()) ||
                    !("PASSED".equals(check.status()) ||
                        "UNCOVERED".equals(check.status()))) return null;
            }
            return report;
        } catch (JsonProcessingException invalid) {
            return null;
        }
    }
}
