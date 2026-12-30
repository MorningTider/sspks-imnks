package com.morningtider.spk.signing.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkArtifactMapper;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.signing.component.ArtifactManifest;
import com.morningtider.spk.signing.component.SigningKeys;
import com.morningtider.spk.signing.component.SigningKeys.Generated;
import com.morningtider.spk.signing.dto.SigningDto.Artifact;
import com.morningtider.spk.signing.dto.SigningDto.Certificate;
import com.morningtider.spk.signing.dto.SigningDto.CertificateFile;
import com.morningtider.spk.signing.dto.SigningDto.Detached;
import com.morningtider.spk.signing.dto.SigningDto.MasterKeySource;
import com.morningtider.spk.signing.dto.SigningDto.Overview;
import com.morningtider.spk.signing.dto.SigningDto.PackageSummary;
import com.morningtider.spk.signing.dto.SigningDto.Page;
import com.morningtider.spk.signing.dto.SigningDto.Preflight;
import com.morningtider.spk.signing.entity.SigningCertificateDo;
import com.morningtider.spk.signing.entity.SigningItemDo;
import com.morningtider.spk.signing.exception.SigningErrorCode;
import com.morningtider.spk.signing.exception.SigningException;
import com.morningtider.spk.signing.mapper.SigningMapper;
import com.morningtider.spk.signing.service.SpkSigningService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 已启用时按制品和证书的当前状态执行签发、验签和阻断。
 * 只使用数据库登记的公钥，管理员不能以自带的证书覆盖信任。
 */
@Service
public class SpkSigningServiceImpl implements SpkSigningService {

    @Resource
    private SigningMapper records;

    @Resource
    private SigningKeys keys;

    @Resource
    private SpkArtifactMapper artifacts;

    @Resource
    private ObjectProvider<SpkSourceService> sources;

    @Resource
    private TransactionTemplate transactions;

    @Override
    public boolean enabled() {
        return records.enabled();
    }

    @Override
    @Transactional
    public Overview generateMasterKey(String actor, boolean confirmed) {
        confirm(actor, confirmed);
        if (enabled()) throw changed();
        keys.generateMasterKey();
        return overview();
    }

    @Override
    public Overview initialize(String actor,
        boolean confirmed,
        boolean backupConfirmed,
        String reviewId) {
        confirm(actor, confirmed);
        if (enabled()) throw changed();
        if (!backupConfirmed || reviewId == null || reviewId.isBlank()) throw new SigningException(SigningErrorCode.BACKUP);
        Generated first = keys.create(actor);
        transactions.executeWithoutResult(tx -> {
            if (enabled() ||
                !reviewId.equals(preflight(records.items(), true).reviewId())) throw changed();
            if (records.initialize(first.certificate().createdAt()) != 1) throw changed();
            if (records.insertCertificate(first.certificate(),
                    first.sealed()) != 1) throw changed();
        });
        return overview();
    }

    @Override
    public Overview rotate(String actor,
        String certificateId,
        boolean confirmed) {
        confirm(actor, confirmed);
        SigningCertificateDo old = records.active();
        if (old == null || !old.id().equals(certificateId)) throw changed();
        Generated next = keys.create(actor);
        transactions.executeWithoutResult(tx -> {
            if (records.retire(certificateId, System.currentTimeMillis()) != 1) throw changed();
            if (records.insertCertificate(next.certificate(), next.sealed()) !=
                1) throw changed();
        });
        return overview();
    }

    @Override
    public Overview revoke(String actor,
        String certificateId,
        String reason,
        boolean confirmed) {
        confirm(actor, confirmed);
        if (reason == null ||
            reason.isBlank() ||
            reason.length() > 200 ||
            reason.chars().anyMatch(Character::isISOControl)) {
            throw new SigningException(SigningErrorCode.CONFIRM);
        }
        if (records.revoke(certificateId,
                System.currentTimeMillis(),
                actor,
                reason.strip()) != 1) throw changed();
        return overview();
    }

    private void confirm(String actor, boolean confirmed) {
        if (!confirmed || actor == null || actor.isBlank()) throw new SigningException(SigningErrorCode.CONFIRM);
    }

    private SigningException changed() {
        return new SigningException(SigningErrorCode.CHANGED);
    }

    @Override
    public CertificateFile certificate(String id) {
        SigningCertificateDo cert = records.certificate(id);
        if (cert == null) throw new SigningException(SigningErrorCode.MISSING);
        return keys.export(cert);
    }

    private SigningItemDo item(String id) {
        SigningItemDo item = records.item(id);
        if (item == null) throw new SigningException(SigningErrorCode.MISSING);
        return item;
    }

    private SigningItemDo matching(SpkArtifactDto artifact) {
        SigningItemDo row = item(artifact.getId());
        if (!Objects.equals(row.packageId(), artifact.getPackageId()) ||
            !Objects.equals(row.version(), artifact.getVersion()) ||
            !Objects.equals(row.arch(), artifact.getArch()) ||
            !Objects.equals(row.sha256(), artifact.getSha256()) ||
            !Objects.equals(row.sizeBytes(), artifact.getSizeBytes())) throw new SigningException(SigningErrorCode.INVALID);
        return row;
    }

    private SigningItemDo matching(SpkFileVerification file) {
        SigningItemDo row = item(file.id());
        try {
            BasicFileAttributes now = Files.readAttributes(file.file(),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            if (!row.sha256().equals(file.sha256()) ||
                !now.isRegularFile() ||
                now.size() != row.sizeBytes() ||
                now.size() != file.attributes().size() ||
                !now
                    .lastModifiedTime()
                    .equals(file.attributes().lastModifiedTime()) ||
                !Objects.equals(now.fileKey(), file.attributes().fileKey())) throw new SigningException(SigningErrorCode.INVALID);
        } catch (IOException failure) {
            throw new SigningException(SigningErrorCode.INVALID, failure);
        }
        return row;
    }

    @Override
    public void requireValid(SpkArtifactDto artifact) {
        if (enabled()) enforce(matching(artifact));
    }

    @Override
    public void requireValid(SpkFileVerification file) {
        if (enabled()) enforce(matching(file));
    }

    @Override
    public boolean available(SpkArtifactDto artifact) {
        try {
            requireValid(artifact);
            return true;
        } catch (SigningException failure) {
            return false;
        }
    }

    private SigningCertificateDo issuer(SigningItemDo row) {
        return row.certificateId() == null
            ? null
            : records.certificate(row.certificateId());
    }

    private void enforce(SigningItemDo row) {
        switch (status(row, issuer(row), new HashMap<>())) {
            case "VALID" -> {
            }
            case "UNSIGNED" -> throw new SigningException(SigningErrorCode.REQUIRED);
            case "REVOKED" -> throw new SigningException(SigningErrorCode.REVOKED);
            default -> throw new SigningException(SigningErrorCode.INVALID);
        }
    }

    private String status(SigningItemDo row,
        SigningCertificateDo cert,
        Map<String, X509Certificate> verified) {
        if (row.certificateId() == null) return "UNSIGNED";
        if (cert == null ||
            !cert.fingerprint().equals(row.fingerprint()) ||
            row.signedAt() < cert.createdAt() ||
            row.signedAt() > cert.expiresAt() ||
            row.signedAt() > System.currentTimeMillis() ||
            (cert.retiredAt() != null && row.signedAt() > cert.retiredAt())) return "INVALID";
        try {
            X509Certificate x509 = verified.computeIfAbsent(cert.id(), id ->
                keys.certificate(cert));
            if (row.signedAt() < x509.getNotBefore().getTime() ||
                !keys.verify(x509,
                    ArtifactManifest.bytes(row),
                    Base64.getDecoder().decode(row.signature()))) return "INVALID";
        } catch (SigningException | IllegalArgumentException invalid) {
            return "INVALID";
        }
        return "REVOKED".equals(cert.status()) ? "REVOKED" : "VALID";
    }

    @Override
    @Transactional
    public void signOnIngest(SpkArtifactDto artifact) {
        if (!enabled()) return;
        SigningItemDo current = matching(artifact);
        if (current.certificateId() != null) {
            enforce(current);
            return;
        }
        issue(current, "SSPKS", records.active());
    }

    private void allowOrigin(SigningItemDo row) {
        SpkArtifactDo artifact = artifacts.selectById(row.artifactId());
        if (artifact == null) throw changed();
        sources
            .getObject()
            .requireOriginAllowed(SpkArtifactDto.from(artifact), null);
    }

    private boolean sourceBlocked(SpkArtifactDo artifact) {
        try {
            sources
                .getObject()
                .requireOriginAllowed(SpkArtifactDto.from(artifact), null);
            return false;
        } catch (ArtifactException failure) {
            if (!ArtifactErrorCode.SPK_SOURCE_BLOCKED.getCode().equals(failure.getErrorCode())) throw failure;
            return true;
        }
    }

    // 与历史补签共用来源检查。预检不在读事务中遍历磁盘，真实字节由逐件核验及补签重新读取。
    private Preflight preflight(List<SigningItemDo> rows, boolean configured) {
        int published = 0;
        int blocked = 0;
        StringBuilder snapshot = new StringBuilder();
        for (SigningItemDo row : rows) {
            SpkArtifactDo artifact = artifacts.selectById(row.artifactId());
            if (artifact == null) throw changed();
            boolean denied = sourceBlocked(artifact);
            if (denied) blocked++;
            if ("PUBLISHED".equals(artifact.getState())) published++;
            snapshot
                .append(row.artifactId())
                .append(':')
                .append(row.sha256())
                .append(':')
                .append(artifact.getState())
                .append(':')
                .append(denied)
                .append('\n');
        }
        return new Preflight(published,
            blocked,
            configured ? keys.reviewId(snapshot.toString()) : null);
    }

    @Override
    @Transactional
    public Artifact sign(SpkFileVerification file,
        String actor,
        String certificateId,
        String sha256,
        boolean confirmed) {
        confirm(actor, confirmed);
        SigningItemDo row = matching(file);
        SigningCertificateDo active = records.active();
        if (active == null ||
            !active.id().equals(certificateId) ||
            !row.sha256().equals(sha256)) throw changed();
        String status = status(row, issuer(row), new HashMap<>());
        if ("INVALID".equals(status)) throw new SigningException(SigningErrorCode.INVALID);
        if (active.id().equals(row.certificateId())) throw changed();
        allowOrigin(row);
        issue(row, actor, active);
        return verify(file);
    }

    private void issue(SigningItemDo row,
        String actor,
        SigningCertificateDo active) {
        long now = System.currentTimeMillis();
        if (active == null ||
            now < active.createdAt() ||
            now > active.expiresAt()) throw new SigningException(SigningErrorCode.ISSUER);
        X509Certificate cert = keys.certificate(active);
        SigningItemDo prepared = row.prepare(active, actor, now);
        byte[] bytes = ArtifactManifest.bytes(prepared);
        byte[] signature = keys.sign(active,
            records.sealed(active.id()),
            bytes);
        if (!keys.verify(cert, bytes, signature)) throw new SigningException(SigningErrorCode.KEY);
        if (records.issue(prepared,
                Base64.getEncoder().encodeToString(signature)) != 1) throw changed();
        enforce(item(row.artifactId()));
    }

    @Override
    @Transactional(readOnly = true)
    public Detached manifest(SpkFileVerification file) {
        SigningItemDo row = matching(file);
        enforce(row);
        CertificateFile cert = certificate(row.certificateId());
        return new Detached(new String(ArtifactManifest.bytes(row), StandardCharsets.UTF_8),
            row.signature(),
            cert.certificatePem(),
            cert.publicKeyPem(),
            cert.fingerprint());
    }

    @Override
    @Transactional(readOnly = true)
    public Artifact inspect(String id) {
        return new Catalog().describe(item(id), "UNKNOWN");
    }

    @Override
    @Transactional(readOnly = true)
    public Artifact mismatch(String id) {
        return new Catalog().describe(item(id), "MISMATCH");
    }

    @Override
    @Transactional(readOnly = true)
    public Artifact verify(SpkFileVerification file) {
        return new Catalog().describe(matching(file), "MATCH");
    }

    @Override
    @Transactional(readOnly = true)
    public Overview overview() {
        Catalog catalog = new Catalog();
        Map<String, Long> totals = new HashMap<>();
        Map<String, Long> usage = new HashMap<>();
        List<SigningItemDo> rows = records.items();
        for (SigningItemDo row : rows) {
            totals.merge(catalog.statusOf(row), 1L, Long::sum);
            if (row.certificateId() != null) usage.merge(row.certificateId(),
                1L,
                Long::sum);
        }
        List<Certificate> certificates = catalog.all
            .stream()
            .map(c ->
                new Certificate(c.id(),
                    c.fingerprint(),
                    c.status(),
                    c.subject(),
                    c.createdAt(),
                    c.expiresAt(),
                    c.retiredAt(),
                    c.revokedAt(),
                    c.creator(),
                    c.revokedBy(),
                    c.reason(),
                    usage.getOrDefault(c.id(), 0L)))
            .toList();
        MasterKeySource source = keys.source();
        boolean configured =
            source != MasterKeySource.INVALID &&
            source != MasterKeySource.MISSING;
        return new Overview(catalog.required,
            configured,
            source,
            catalog.required ? null : preflight(rows, configured),
            keys.keytoolAvailable(),
            catalog.activeId(),
            certificates,
            totals.getOrDefault("UNSIGNED", 0L),
            totals.getOrDefault("INVALID", 0L),
            totals.getOrDefault("REVOKED", 0L),
            totals.getOrDefault("VALID", 0L));
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<PackageSummary> packages(String filter,
        int page,
        int size) {
        validatePage(filter, page, size);
        Catalog catalog = new Catalog();
        Map<String, PackageTotals> groups = new LinkedHashMap<>();
        for (SigningItemDo row : records.items()) {
            String status = catalog.statusOf(row);
            if ("ALL".equals(filter) || filter.equals(status)) {
                groups
                    .computeIfAbsent(row.packageId(), id -> new PackageTotals())
                    .add(row.version(), status);
            }
        }
        return ListPage.read(page, size, groups.size(), (offset, limit) ->
            groups
                .entrySet()
                .stream()
                .skip(offset)
                .limit(limit)
                .map(entry -> entry.getValue().summary(entry.getKey()))
                .toList());
    }

    private static final class PackageTotals {

        private final Set<String> versions = new HashSet<>();
        private final Map<String, Long> counts = new HashMap<>();
        private String latest;

        private void add(String version, String status) {
            if (versions.add(version) &&
                (latest == null || SpkVersion.newestFirst(version, latest) < 0)) {
                latest = version;
            }
            counts.merge(status, 1L, Long::sum);
        }

        private PackageSummary summary(String id) {
            return new PackageSummary(id,
                latest,
                versions.size(),
                counts.getOrDefault("UNSIGNED", 0L),
                counts.getOrDefault("INVALID", 0L),
                counts.getOrDefault("REVOKED", 0L),
                counts.getOrDefault("VALID", 0L));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<Artifact> versions(String packageId,
        String filter,
        int page,
        int size) {
        validatePage(filter, page, size);
        if (packageId == null || packageId.isBlank()) throw new SigningException(SigningErrorCode.PAGE);
        Catalog catalog = new Catalog();
        List<SigningItemDo> matches = records
            .packageItems(packageId)
            .stream()
            .filter(row ->
                    "ALL".equals(filter) || filter.equals(catalog.statusOf(row)))
            .sorted(Comparator.comparing(SigningItemDo::version,
                    SpkVersion::newestFirst))
            .toList();
        return ListPage.read(page, size, matches.size(), (offset, limit) ->
            matches
                .stream()
                .skip(offset)
                .limit(limit)
                .map(row -> catalog.describe(row, "UNKNOWN"))
                .toList());
    }

    private static void validatePage(String filter, int page, int size) {
        if (page < 1 ||
            size < 1 ||
            size > 100 ||
            !Set.of("ALL", "UNSIGNED", "VALID", "REVOKED", "INVALID").contains(filter)) throw new SigningException(SigningErrorCode.PAGE);
    }

    @Override
    @Transactional(readOnly = true)
    public Page artifacts(String filter, int page, int size) {
        validatePage(filter, page, size);
        Catalog catalog = new Catalog();
        long total = 0;
        long offset = (page - 1L) * size;
        List<Artifact> result = new ArrayList<>();
        for (SigningItemDo row : records.items()) {
            Artifact detail = catalog.describe(row, "UNKNOWN");
            if (!"ALL".equals(filter) && !detail.status().equals(filter)) continue;
            if (total++ >= offset && result.size() < size) result.add(detail);
        }
        return new Page(result, total, page, size);
    }

    /** 同一查询中重复使用验过的公钥，撤销状态不跨请求缓存。 */
    private final class Catalog {

        private final List<SigningCertificateDo> all = records.certificates();
        private final Map<String, X509Certificate> verified = new HashMap<>();
        private final Map<String, SigningCertificateDo> byId = new HashMap<>();
        private final boolean required = enabled();
        private final SigningCertificateDo active;

        private Catalog() {
            for (SigningCertificateDo cert : all) byId.put(cert.id(), cert);
            active = all
                .stream()
                .filter(c -> "ACTIVE".equals(c.status()))
                .findFirst()
                .orElse(null);
        }

        private String activeId() {
            return active == null ? null : active.id();
        }

        private String statusOf(SigningItemDo item) {
            return status(item, byId.get(item.certificateId()), verified);
        }

        private Artifact describe(SigningItemDo row, String integrity) {
            SigningCertificateDo cert = byId.get(row.certificateId());
            boolean mismatch = "MISMATCH".equals(integrity);
            String status = mismatch ? "INVALID" : statusOf(row);
            boolean sourceDenied =
                (!required || "UNSIGNED".equals(status)) &&
                sourceBlocked(artifacts.selectById(row.artifactId()));
            boolean canSign =
                !sourceDenied &&
                required &&
                active != null &&
                active.expiresAt() >= System.currentTimeMillis() &&
                keys.configured() &&
                !"INVALID".equals(status) &&
                !active.id().equals(row.certificateId());
            String message = mismatch
                ? "文件内容与入库摘要不一致"
                : switch (status) {
                      case "VALID" -> "MATCH".equals(integrity)
                          ? "签名和文件摘要有效"
                          : "签名有效，未读取文件";
                      case "REVOKED" -> "签发证书已撤销";
                      case "UNSIGNED" -> "未签发";
                      default -> "签名、证书或制品信息不匹配";
                  };
            return new Artifact(row.artifactId(),
                row.sha256(),
                row.certificateId(),
                status,
                row.signedAt(),
                row.signer(),
                message,
                row.fingerprint(),
                required,
                activeId(),
                active == null ? null : active.fingerprint(),
                row.packageId(),
                row.version(),
                row.arch(),
                row.sizeBytes(),
                integrity,
                canSign,
                sourceDenied,
                cert == null ? null : cert.status());
        }
    }
}
