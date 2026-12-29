package com.morningtider.spk.artifact.component;

import com.fasterxml.jackson.databind.JsonNode;
import com.morningtider.spk.artifact.dto.ManagedAcceptance;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import com.morningtider.spk.artifact.entity.SpkOriginDo;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.mapper.SpkSourceMapper;
import com.morningtider.spk.artifact.service.SpkArtifactDoService;
import com.morningtider.spk.artifact.service.TrustedBindingService;
import com.morningtider.spk.artifact.support.SpkArchitecture;
import com.morningtider.spk.artifact.support.SpkVersion;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.stereotype.Component;

/**
 * 根据部署时保留的受信声明核对升级材料。制品本身不能添加、关闭或放宽项目的验收要求。
 */
@Component
public class SpkUpgradeRelease {

    @Resource
    private SpkArtifactDoService artifacts;

    @Resource
    private SpkSourceMapper sources;

    @Resource
    private UpgradeDeclarations declarations;

    @Resource
    private TrustedBindingService bindingService;

    private record CacheKey(Identity identity, Contract contract) {}

    private final LinkedHashMap<CacheKey, Evidence> verified =
        new LinkedHashMap<>();

    private ManagedAcceptance.Rule approved(String id) {
        if (declarations
                .bindings()
                .stream()
                .noneMatch(row ->
                        row.packageId().equals(id) &&
                        "BASELINE".equals(row.source()))) return null;
        ManagedAcceptance snapshot = bindingService.snapshot();
        return snapshot
            .rules()
            .stream()
            .filter(row -> row.packageId().equals(id))
            .findFirst()
            .orElseThrow(() ->
                new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_CONTRACT_INVALID));
    }

    /**
     * 放行前对照首次入库的源码提交，重新取全部适用的公开基线。中间版本不能遮蔽更早的迁移路径。
     *
     * @param candidate 待审批或发布的制品
     * @param storage 安装包仓库目录
     * @return 供写事务复核的本次验收快照，未声明项目返回空值
     * @throws ArtifactException 文件、来源或升级证据无法核实时拒绝放行
     */
    public Check require(SpkArtifactDto candidate, Path storage) {
        String id = candidate.getPackageId();
        ManagedAcceptance.Rule active = approved(id);
        bindingService.requireEvidence(candidate, active);
        if (!declarations.hasContract(id)) return active == null
            ? null
            : new Check("", Map.of(), active.revision());
        Contract contract = declarations.contract(id,
            active == null ? null : active.values());
        String commit = sourceCommit(candidate);
        List<SpkArtifactDto> previousVersions = baselines(candidate);
        Check check = snapshot(candidate,
            storage,
            commit,
            previousVersions,
            active);
        Evidence current = inspect(candidate, contract, storage, false);
        if (!commit.equals(current.commit())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_SOURCE_INVALID);
        }
        Map<String, Run> expected = new HashMap<>();
        for (SpkArtifactDto old : previousVersions) {
            Evidence previous = inspect(old, contract, storage, true);
            int count = previous.ledger().size();
            if (count > current.ledger().size() ||
                !current.ledger().subList(0, count).equals(previous.ledger())) {
                throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_HISTORY_CHANGED);
            }
            Run run = new Run(old.getVersion(),
                previous.commit(),
                previous.files(),
                count,
                current.ledger().size(),
                count < current.ledger().size());
            expected.merge(previous.migration(), run, (first, second) ->
                SpkVersion.compare(first.version(), second.version()) > 0
                    ? first
                    : second);
        }
        // 存在跨库升级时还须覆盖同一目标指纹的最近一次公开包，证明正常覆盖升级路径也有效。
        boolean changed = expected
            .keySet()
            .stream()
            .anyMatch(hash -> !hash.equals(current.migration()));
        if ((changed || !current.allowed().isEmpty()) &&
            !expected.equals(current.allowed())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_RECEIPT_INVALID);
        }
        return check;
    }

    /**
     * 在写事务内重新获取来源、在架版本、摘要和文件属性，避免持有写锁解压全部历史包。
     *
     * @param candidate 当前候选制品
     * @param storage 安装包仓库
     * @param check 事务前完成整包核验的快照
     */
    public void recheck(SpkArtifactDto candidate, Path storage, Check check) {
        ManagedAcceptance.Rule active = approved(candidate.getPackageId());
        if (active != null &&
            (check == null || active.revision() != check.revision())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_STALE);
        }
        bindingService.requireEvidence(candidate, active);
        if (!declarations.hasContract(candidate.getPackageId())) return;
        if (check == null ||
            !check.equals(snapshot(candidate,
                    storage,
                    sourceCommit(candidate),
                    baselines(candidate),
                    active))) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_STALE);
        }
    }

    private String sourceCommit(SpkArtifactDto candidate) {
        SpkOriginDo origin = sources.original(candidate.getId());
        if (origin == null ||
            !"BUILD".equals(origin.getKind()) ||
            origin.getSourceRef() == null ||
            !origin.getSourceRef().matches("[0-9a-f]{40}")) {
            throw new ArtifactException(ArtifactErrorCode.SPK_UPGRADE_SOURCE_INVALID);
        }
        return origin.getSourceRef();
    }

    private List<SpkArtifactDto> baselines(SpkArtifactDto candidate) {
        return artifacts
            .lambdaQuery()
            .eq(SpkArtifactDo::getPackageId, candidate.getPackageId())
            .eq(SpkArtifactDo::getState, "PUBLISHED")
            .list()
            .stream()
            .filter(old ->
                    SpkArchitecture.overlaps(old.getArch(),
                        candidate.getArch()) &&
                    SpkVersion.isNumeric(old.getVersion()) &&
                    SpkVersion.compare(old.getVersion(),
                        candidate.getVersion()) < 0)
            .map(SpkArtifactDto::from)
            .toList();
    }

    private Check snapshot(SpkArtifactDto candidate,
        Path storage,
        String commit,
        List<SpkArtifactDto> baselines,
        ManagedAcceptance.Rule rule) {
        Map<String, Stamp> files = new HashMap<>();
        files.put(candidate.getId(), stamp(candidate, storage, false));
        for (SpkArtifactDto old : baselines) {
            files.put(old.getId(), stamp(old, storage, true));
        }
        return new Check(commit,
            Map.copyOf(files),
            rule == null ? 0L : rule.revision());
    }

    private Stamp stamp(SpkArtifactDto artifact,
        Path storage,
        boolean baseline) {
        if (!SpkVersion.isNumeric(artifact.getVersion()) ||
            !artifact.getId().matches("[a-zA-Z0-9_-]{1,36}")) {
            throw invalid(baseline, null);
        }
        Path path = storage.resolve(artifact.getId() + ".spk");
        try {
            BasicFileAttributes attrs = Files.readAttributes(path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() ||
                attrs.size() != artifact.getSizeBytes() ||
                attrs.size() > UpgradeArchive.MAX_BYTES) {
                throw invalid(baseline, null);
            }
            return new Stamp(identity(artifact, baseline),
                attrs.size(),
                attrs.fileKey(),
                attrs.lastModifiedTime());
        } catch (IOException invalid) {
            throw invalid(baseline, invalid);
        }
    }

    /** 单次放行的验收凭据。仅限进程内传递，不能从请求体反序列化。 */
    public record Check(String commit,
        Map<String, Stamp> files,
        long revision) {}

    private record Stamp(Identity identity,
        long bytes,
        Object fileKey,
        FileTime modified) {}

    private Identity identity(SpkArtifactDto artifact, boolean baseline) {
        return new Identity(artifact.getPackageId(),
            artifact.getVersion(),
            artifact.getArch(),
            artifact.getSha256(),
            baseline);
    }

    private Evidence inspect(SpkArtifactDto artifact,
        Contract contract,
        Path storage,
        boolean baseline) {
        Identity key = identity(artifact, baseline);
        CacheKey cacheKey = new CacheKey(key, contract);
        Path path = storage.resolve(artifact.getId() + ".spk");
        try (InputStream input = Files.newInputStream(path,
                LinkOption.NOFOLLOW_LINKS)) {
            // 只缓存逐字节核验过的解析结果。命中时仍须验证整包摘要，不能仅凭文件时间或旧版记录放行。
            Evidence known;
            synchronized (verified) {
                known = verified.get(cacheKey);
            }
            if (known != null) {
                if (!key.sha().equals(DigestUtils.sha256Hex(input))) throw invalid(baseline, null);
                return known;
            }
            Evidence result = new UpgradeArchive(contract, key).read(input);
            synchronized (verified) {
                verified.put(cacheKey, result);
                if (verified.size() > 128) verified.pollFirstEntry();
            }
            return result;
        } catch (IOException | IllegalArgumentException invalid) {
            throw invalid(baseline, invalid);
        }
    }

    private ArtifactException invalid(boolean baseline, Throwable cause) {
        return new ArtifactException(baseline
                ? ArtifactErrorCode.SPK_UPGRADE_BASE_INVALID
                : ArtifactErrorCode.SPK_UPGRADE_PAYLOAD_INVALID,
            cause);
    }

    record Contract(String verifier,
        String migrations,
        String metadata,
        String policy,
        String receipt,
        String inventory,
        String kind,
        List<String> checks,
        Map<String, JsonNode> requirements,
        String dependency,
        String platform,
        Journal journal) {}

    /** 受信迁移日志的相对路径、条目数组字段、各列键及迁移脚本扩展名。 */
    record Journal(String path,
        String entries,
        String name,
        String time,
        String index,
        String suffix) {}

    record Identity(String packageId,
        String version,
        String arch,
        String sha,
        boolean baseline) {}

    record Migration(long index, String tag, long timestamp, String sql) {}

    record Run(String version,
        String commit,
        String files,
        int previousCount,
        int targetCount,
        boolean interrupted) {}

    record Evidence(String migration,
        String commit,
        List<Migration> ledger,
        Map<String, Run> allowed,
        String files) {}
}
