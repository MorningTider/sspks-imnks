package com.morningtider.spk.artifact.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.dto.SpkLegacyEvidence;
import com.morningtider.spk.artifact.dto.SpkSourcePolicy;
import com.morningtider.spk.artifact.dto.TrustedImportDto;
import com.morningtider.spk.artifact.dto.TrustedImportDto.Request;
import com.morningtider.spk.artifact.dto.TrustedImportDto.Review;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.entity.TrustedImportDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.artifact.mapper.TrustedImportMapper;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.service.TrustedImportService;
import com.morningtider.spk.artifact.support.DsmCompatibility;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.DsmTarget.Profile;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.platform.service.PlatformSettingsService;
import com.morningtider.spk.preflight.service.DependencyAvailabilityService;
import com.morningtider.spk.verification.dto.VerificationDto.Check;
import com.morningtider.spk.verification.dto.VerificationDto.Findings;
import com.morningtider.spk.verification.dto.VerificationDto.Target;
import com.morningtider.spk.verification.service.VerificationService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * 可信导入仅补充首次手工上传制品的来源资格。独立证据、验收和人工授权绑定同一制品与策略修订。
 */
@Service
public class TrustedImportServiceImpl implements TrustedImportService {

    private static final long LEASE = Duration.ofMinutes(20).toMillis();
    private static final List<String> SCOPES = List.of("REPLAY", "CROSS");

    @Resource
    @Lazy
    private PackageStore packages;

    @Resource
    @Lazy
    private SpkSourceService sources;

    @Resource
    private SpkSourceMapper origins;

    @Resource
    private TrustedImportMapper records;

    @Resource
    @Lazy
    private VerificationService verification;

    @Resource
    @Lazy
    private PlatformSettingsService settings;

    @Resource
    @Lazy
    private DependencyAvailabilityService dependencies;

    @Resource
    private ObjectMapper json;

    @Override
    public TrustedImportDto read(String id) {
        SpkArtifactDto item = packages.find(id, false);
        SpkSourcePolicy policy = sources.current();
        List<TrustedImportDo> rows = records.recent(id, 20);
        String reason = restriction(item, policy, !rows.isEmpty());
        List<Profile> targets = policy.allowTrustedImports()
            ? settings.targetProfiles()
            : List.of();
        List<Review> history = rows
            .stream()
            .map(row -> review(row, item, policy, targets))
            .toList();
        return new TrustedImportDto(policy.allowTrustedImports(),
            reason == null,
            reason,
            targets,
            history.isEmpty() ? null : history.getFirst(),
            history);
    }

    private Review review(TrustedImportDo row,
        SpkArtifactDto item,
        SpkSourcePolicy policy,
        List<Profile> targets) {
        String status = row.getStatus();
        String message = row.getMessage();
        if (("RUNNING".equals(status) && row.getCreatedAt() <= cutoff()) ||
            (("VERIFIED".equals(status) || "APPROVED".equals(status)) &&
                !matches(row, item, policy)) ||
            ("VERIFIED".equals(status) && !targets.contains(profile(row)))) {
            status = "STALE";
            message = "核验已超时，或策略、制品、目标已变更，请重新核验";
        }
        try {
            List<Check> checks = json.readValue(row.getChecksJson(),
                new TypeReference<List<Check>>() {});
            return new Review(row.getId(),
                row.getSource(),
                row.getSha256(),
                row.getModel(),
                row.getArch(),
                row.getFirmware(),
                row.getActor(),
                row.getCreatedAt(),
                status,
                message,
                row.getReviewer(),
                row.getReviewedAt(),
                row.getRevokedBy(),
                row.getRevokedAt(),
                row.getScope(),
                checks);
        } catch (JsonProcessingException error) {
            throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_CHANGED,
                error);
        }
    }

    private long cutoff() {
        return System.currentTimeMillis() - LEASE;
    }

    private Profile profile(TrustedImportDo row) {
        return new Profile(row.getModel(), row.getArch(), row.getFirmware());
    }

    private boolean manual(SpkArtifactDto item) {
        SpkOriginDo origin = origins.original(item.getId());
        if (origin == null) {
            // 旧库必须有独立的手工上传标记，不能凭来源缺失推定手工上传。
            SpkLegacyEvidence evidence = packages
                .adminArtifact(item.getId())
                .getLegacyEvidence();
            return (evidence != null &&
                evidence.manualUpload() &&
                evidence.taskId() == null);
        }
        return ("MANUAL".equals(origin.getKind()) &&
            "MANUAL".equals(origin.getTriggerKind()) &&
            origin.getProjectId() == null &&
            origin.getRunId() == null &&
            origin.getRevision() == null &&
            origin.getBuildRevisionId() == null &&
            origin.getTaskId() == null);
    }

    private boolean permitted(SpkArtifactDto item, SpkSourcePolicy policy) {
        return (policy.allowTrustedImports() &&
            policy
                .rules()
                .stream()
                .noneMatch(rule ->
                    item.getPackageId().equals(rule.packageId())) &&
            manual(item));
    }

    private String restriction(SpkArtifactDto item,
        SpkSourcePolicy policy,
        boolean prior) {
        if (!policy.allowTrustedImports()) return "安装包来源策略未启用逐包可信导入";
        if (!permitted(item, policy)) return "仅接受有手工上传凭据且未被项目白名单限定的安装包";
        if ("PUBLISHED".equals(item.getState())) return "已发布版本须先下架，不能直接变更来源资格";
        if ("DRAFT".equals(item.getState()) ||
            (prior &&
                List.of("APPROVED", "UNLISTED", "WITHDRAWN").contains(item.getState()))) return null;
        return "首次申请仅限手工上传的草稿";
    }

    private boolean matches(TrustedImportDo row,
        SpkArtifactDto item,
        SpkSourcePolicy policy) {
        return (row.getPolicyVersion() == policy.version() &&
            row.getArtifactId().equals(item.getId()) &&
            row.getPackageId().equals(item.getPackageId()) &&
            row.getVersion().equals(item.getVersion()) &&
            row.getArtifactArch().equals(item.getArch()) &&
            row.getSha256().equals(item.getSha256()) &&
            row.getFingerprint().equals(verification.importPolicyFingerprint()));
    }

    @Override
    public boolean authorized(SpkArtifactDto item, SpkSourcePolicy policy) {
        List<TrustedImportDo> rows = records.recent(item.getId(), 1);
        if (rows.isEmpty()) return false;
        TrustedImportDo row = rows.getFirst();
        return ("APPROVED".equals(row.getStatus()) &&
            SCOPES.contains(row.getScope()) &&
            matches(row, item, policy) &&
            permitted(item, policy));
    }

    private void validateEvidence(Request input, SpkArtifactDto item) {
        if (!input.confirmed() ||
            input.source() == null ||
            input.source().length() > 1024 ||
            input.sha256() == null ||
            !input.sha256().matches("[0-9a-fA-F]{64}")) {
            throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_INPUT);
        }
        // 仅保存人工核对的出处，服务端不向用户提供的地址发送请求。
        try {
            URI uri = new URI(input.source());
            if (!"https".equalsIgnoreCase(uri.getScheme()) ||
                uri.getHost() == null ||
                uri.getUserInfo() != null ||
                uri.getQuery() != null ||
                uri.getFragment() != null ||
                uri.getPort() == 0 ||
                uri.getPort() > 65535) {
                throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_INPUT);
            }
        } catch (URISyntaxException error) {
            throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_INPUT);
        }
        if (!item.getSha256().equalsIgnoreCase(input.sha256())) {
            throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_DIGEST);
        }
    }

    @Override
    public TrustedImportDto verify(String id, Request input, String actor) {
        SpkArtifactDto item = packages.find(id, false);
        SpkSourcePolicy policy = sources.current();
        List<TrustedImportDo> rows = records.recent(id, 1);
        if (restriction(item, policy, !rows.isEmpty()) != null) throw new ArtifactException(ArtifactErrorCode.SPK_SOURCE_BLOCKED);
        validateEvidence(input, item);
        List<Profile> targets = settings.targetProfiles();
        if (!targets.contains(new Profile(input.model(), input.arch(), input.firmware()))) {
            throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_TARGET);
        }
        String previous = null;
        if (!rows.isEmpty()) {
            Review last = review(rows.getFirst(), item, policy, targets);
            if ("RUNNING".equals(last.status())) throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_BUSY);
            if (!List.of("STALE", "REVOKED", "FAILED").contains(last.status())) throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_CHANGED);
            previous = last.id();
        }
        TrustedImportDo row = new TrustedImportDo();
        row.setId(UUID.randomUUID().toString());
        row.setArtifactId(id);
        row.setPackageId(item.getPackageId());
        row.setVersion(item.getVersion());
        row.setArtifactArch(item.getArch());
        row.setSha256(item.getSha256());
        row.setSource(input.source());
        row.setModel(input.model());
        row.setArch(input.arch());
        row.setFirmware(input.firmware());
        row.setPolicyVersion(policy.version());
        row.setFingerprint(verification.importPolicyFingerprint());
        row.setActor(actor);
        row.setCreatedAt(System.currentTimeMillis());
        if (records.start(row, previous, cutoff()) != 1) throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_BUSY);
        // 先由数据库占用全局核验名额，验收期间不占用数据库连接。
        Thread.startVirtualThread(() -> execute(row));
        return read(id);
    }

    private SpkFileVerification preflight(TrustedImportDo row) {
        SpkArtifactDto item = packages.find(row.getArtifactId(), false);
        SpkSourcePolicy policy = sources.current();
        if (!matches(row, item, policy) ||
            restriction(item, policy, true) != null) {
            throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_CHANGED);
        }
        SpkFileVerification file = packages.verifyUnsignedFile(item.getId());
        if (!file.sha256().equals(row.getSha256())) throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_DIGEST);
        DsmTarget target = DsmTarget.device(row.getModel(), row.getArch());
        try {
            Map<String, String> info = SpkInspector.inspect(file.file());
            if (!item.getArch().equals(info.get("arch"))) throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID);
            if (target == null ||
                !settings.targetProfiles().contains(profile(row)) ||
                !DsmCompatibility.matches(info, row.getFirmware(), target)) {
                throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_TARGET);
            }
        } catch (IOException error) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                error);
        }
        if (!dependencies
                .evaluateVerified(file, row.getFirmware(), target)
                .canPublish()) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REQUIRED_DEPENDENCY);
        }
        return file;
    }

    private void execute(TrustedImportDo row) {
        row.setStatus("FAILED");
        row.setChecksJson("[]");
        try {
            SpkFileVerification file = preflight(row);
            Findings report = verification.verifyImport(new Target(file.file(),
                    file.id(),
                    file.sha256(),
                    row.getPackageId(),
                    row.getVersion()));
            row.setChecksJson(json.writeValueAsString(report.checks()));
            row.setScope(report.scope());
            if (!row.getPackageId().equals(report.packageId()) ||
                !row.getVersion().equals(report.version()) ||
                !row.getSha256().equals(report.sha256()) ||
                !"PASSED".equals(report.status()) ||
                !SCOPES.contains(report.scope()) ||
                report.checks().isEmpty() ||
                report
                    .checks()
                    .stream()
                    .anyMatch(check -> !"PASSED".equals(check.status()))) {
                row.setMessage("隔离验收未完整通过，请核对制品信息、运行和升级验证结果");
            } else {
                preflight(row);
                row.setStatus("VERIFIED");
                row.setMessage("来源、摘要、兼容性、依赖和隔离验收已核验，等待管理员确认");
            }
        } catch (ServiceException error) {
            row.setMessage(error.getMessage());
        } catch (RuntimeException | JsonProcessingException error) {
            row.setMessage("隔离验收未能完成，请检查验收工具及报告后重试");
        }
        records.finish(row, cutoff());
    }

    private TrustedImportDo latest(String id, String reviewId, String status) {
        List<TrustedImportDo> rows = records.recent(id, 1);
        if (rows.isEmpty() ||
            !rows.getFirst().getId().equals(reviewId) ||
            !rows.getFirst().getStatus().equals(status)) throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_CHANGED);
        return rows.getFirst();
    }

    @Override
    public TrustedImportDto approve(String id, String reviewId, String actor) {
        TrustedImportDo row = latest(id, reviewId, "VERIFIED");
        preflight(row);
        if (records.approve(reviewId, actor, System.currentTimeMillis()) != 1) throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_CHANGED);
        return read(id);
    }

    @Override
    public TrustedImportDto revoke(String id, String reviewId, String actor) {
        latest(id, reviewId, "APPROVED");
        if (records.revoke(reviewId, actor, System.currentTimeMillis()) != 1) throw new ArtifactException(ArtifactErrorCode.TRUSTED_IMPORT_CHANGED);
        return read(id);
    }
}
