package com.morningtider.spk.repository.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.vo.DsmPackageVo;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

/**
 * 按 DSM 版本筛选已发布套件，从原始 SPK 读取 DSM 兼容范围和依赖字段。
 */
@Service
public class DsmRepositoryServiceImpl implements DsmRepositoryService {

    private static final String MODEL = "synology_geminilake_920+";
    private static final String DSM_VERSION =
        "[0-9]+[.][0-9]+(?:[.][0-9]+)?-[0-9]+";
    private static final String PACKAGE_VERSION = "[0-9]+(?:[._-][0-9]+)+";

    @Resource
    private PackageStore packages;

    @Resource
    private DsmArtifactIndex artifactIndex;

    @Resource
    private TransactionTemplate transactionTemplate;

    /**
     * 每个套件仅返回与目标兼容的最高版本。
     */
    @Override
    public DsmRepositoryVo catalog(String firmware,
        String baseUrl,
        String language) {
        Map<String, Candidate> latest = new LinkedHashMap<>();
        for (Candidate candidate : findCompatible(firmware,
            packages.list(true))) {
            latest.merge(candidate.artifact().getPackageId(),
                candidate,
                this::latestVersion);
        }

        List<DsmPackageVo> result = new ArrayList<>();
        for (Candidate candidate : latest.values()) {
            result.add(toPackage(candidate, baseUrl, language));
        }
        return new DsmRepositoryVo(result);
    }

    @Override
    public List<SpkArtifactDto> listCompatible(String firmware) {
        return findCompatible(firmware, packages.list(true))
            .stream()
            .map(Candidate::artifact)
            .toList();
    }

    @Override
    public String offeredVersion(String firmware, String packageId) {
        return findCompatible(firmware, packages.publishedVersions(packageId))
            .stream()
            .reduce(this::latestVersion)
            .map(candidate -> candidate.artifact().getVersion())
            .orElse(null);
    }

    @Override
    public String rollback(String firmware,
        String packageId,
        String artifactId,
        String expectedVersion,
        String actor) {
        SpkArtifactDto target = packages.find(artifactId, false);
        if (!packageId.equals(target.getPackageId()) ||
            target.isPublicReleaseBlocked() ||
            !List.of("APPROVED", "UNLISTED", "PUBLISHED").contains(target.getState()) ||
            !target.getVersion().matches(PACKAGE_VERSION)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
        }
        List<SpkArtifactDto> published = packages.publishedVersions(packageId);
        List<Candidate> candidates = findCompatible(firmware, published);
        Candidate current = candidates
            .stream()
            .reduce(this::latestVersion)
            .orElse(null);
        List<BigInteger> targetVersion = packageParts(target.getVersion());
        if (current == null ||
            !expectedVersion.equals(current.artifact().getVersion()) ||
            compare(packageParts(current.artifact().getVersion()),
                targetVersion) <= 0) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
        }
        SpkFileVerification verification = packages.verifyFile(artifactId);
        DsmArtifactIndex.Entry index;
        try {
            index = artifactIndex.read(verification.file(),
                verification.sha256());
            if (!compatible(index.info(), dsmParts(firmware))) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
            }
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                exception);
        }

        List<Candidate> remaining = new ArrayList<>();
        remaining.add(new Candidate(target, index));
        for (Candidate candidate : candidates) {
            if (!artifactId.equals(candidate.artifact().getId()) &&
                compare(packageParts(candidate.artifact().getVersion()),
                    targetVersion) <= 0) {
                remaining.add(candidate);
            }
        }
        Comparator<Candidate> catalogOrder = Comparator.comparing((Candidate candidate) -> candidate.artifact().getCreatedAt(),
            Comparator.reverseOrder()).thenComparing(candidate -> candidate.artifact().getId(),
            Comparator.reverseOrder());
        String offeredVersion = remaining
            .stream()
            .sorted(catalogOrder)
            .reduce(this::latestVersion)
            .orElseThrow()
            .artifact()
            .getVersion();
        return transactionTemplate.execute(transaction -> {
            if (!published.equals(packages.publishedVersions(packageId))) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
            }
            packages.publish(verification, actor);
            for (Candidate candidate : candidates) {
                SpkArtifactDto artifact = candidate.artifact();
                if (compare(packageParts(artifact.getVersion()),
                        targetVersion) > 0) {
                    packages.state(artifact.getId(), "UNLISTED", actor);
                }
            }
            packages.pauseAutomaticPublication(packageId, actor);
            return offeredVersion;
        });
    }

    private List<Candidate> findCompatible(String firmware,
        List<SpkArtifactDto> published) {
        List<BigInteger> target = firmware.isBlank()
            ? List.of()
            : dsmParts(firmware);
        List<Candidate> matches = new ArrayList<>();
        for (SpkArtifactDto artifact : published) {
            if (!artifact.getVersion().matches(PACKAGE_VERSION)) {
                continue;
            }
            try {
                Path file = packages.file(artifact.getId());
                DsmArtifactIndex.Entry index = artifactIndex.read(file,
                    artifact.getSha256());
                if (compatible(index.info(), target)) {
                    matches.add(new Candidate(artifact, index));
                }
            } catch (ServiceException exception) {
                if (exception.getStatus().value() != 404) {
                    throw exception;
                }
                // 套件可能已被管理员撤回。
            } catch (IOException exception) {
                // 无法核验兼容声明时跳过该安装包。
            }
        }
        return matches;
    }

    private boolean compatible(Map<String, String> info,
        List<BigInteger> target) {
        String min = info.getOrDefault("os_min_ver", "").strip();
        String max = info.getOrDefault("os_max_ver", "").strip();
        String models = info.getOrDefault("model", "");
        String excluded = info.getOrDefault("exclude_model", "");
        return (!enabled(info, "beta") &&
            Arrays.stream(info.getOrDefault("exclude_arch", "").strip().split("\\s+")).noneMatch(arch ->
                    "geminilake".equalsIgnoreCase(arch) ||
                    "x86_64".equalsIgnoreCase(arch)) &&
            min.matches(DSM_VERSION) &&
            compare(dsmParts(min), dsmParts("7.0-40000")) >= 0 &&
            (target.isEmpty() || compare(target, dsmParts(min)) >= 0) &&
            (max.isBlank() ||
                (max.matches(DSM_VERSION) &&
                    compare(dsmParts(max), dsmParts(min)) >= 0 &&
                    (target.isEmpty() ||
                        compare(target, dsmParts(max)) <= 0))) &&
            (models.isBlank() || containsModel(models)) &&
            !containsModel(excluded));
    }

    private boolean containsModel(String models) {
        return Arrays.stream(models.strip().split("\\s+")).anyMatch(MODEL::equalsIgnoreCase);
    }

    private Candidate latestVersion(Candidate current, Candidate candidate) {
        int order = compare(packageParts(candidate.artifact().getVersion()),
            packageParts(current.artifact().getVersion()));
        if (order == 0) {
            order = Integer.compare(architecturePriority(candidate.index().info()),
                architecturePriority(current.index().info()));
        }
        return order > 0 ? candidate : current;
    }

    /**
     * 同版本优先使用目标芯片专用包，其次选通用 x86-64 包。
     */
    private int architecturePriority(Map<String, String> info) {
        List<String> architectures = Arrays.asList(info.getOrDefault("arch", "").split("\\s+"));
        if (architectures.contains("geminilake")) return 2;
        return architectures.contains("x86_64") ? 1 : 0;
    }

    private List<BigInteger> dsmParts(String version) {
        String[] parts = version.split("[.-]");
        return List.of(new BigInteger(parts[0]),
            new BigInteger(parts[1]),
            new BigInteger(parts[parts.length - 1]));
    }

    private List<BigInteger> packageParts(String version) {
        return Arrays.stream(version.split("[._-]"))
            .map(BigInteger::new)
            .toList();
    }

    private int compare(List<BigInteger> left, List<BigInteger> right) {
        for (int index = 0;
            index < Math.max(left.size(), right.size());
            index++) {
            BigInteger leftPart =
                index < left.size() ? left.get(index) : BigInteger.ZERO;
            BigInteger rightPart =
                index < right.size() ? right.get(index) : BigInteger.ZERO;
            int order = leftPart.compareTo(rightPart);
            if (order != 0) return order;
        }
        return 0;
    }

    private DsmPackageVo toPackage(Candidate candidate,
        String baseUrl,
        String language) {
        SpkArtifactDto artifact = candidate.artifact();
        Map<String, String> info = candidate.index().info();
        String downloadBase =
            baseUrl.replaceFirst("/+$", "") + "/downloads/" + artifact.getId();
        return new DsmPackageVo(artifact.getVersion(),
            localized(info, "displayname", language, artifact.getDisplayName()),
            localized(info,
                "description",
                language,
                info.getOrDefault("description", "")),
            downloadBase + ".spk",
            artifact.getSizeBytes(),
            candidate.index().md5(),
            info.get("install_dep_packages"),
            info.get("start_dep_services"),
            info.get("install_conflict_packages"),
            Boolean.TRUE.equals(candidate.index().iconAvailable())
                ? List.of(downloadBase + "/icon.png")
                : List.of(),
            true,
            info.getOrDefault("maintainer", ""),
            HtmlUtils.htmlEscape(info.getOrDefault("changelog", "")),
            enabled(info, "qinst"),
            enabled(info, "qstart"),
            enabled(info, "qupgrade"),
            !info.containsKey("startable") || enabled(info, "startable"),
            enabled(info, "silent_install"),
            enabled(info, "silent_uninstall"),
            enabled(info, "silent_upgrade"),
            info.get("auto_upgrade_from"),
            artifact.getPackageId());
    }

    /**
     * 识别 SPK INFO 中的布尔值。
     */
    private boolean enabled(Map<String, String> info, String key) {
        String value = info
            .getOrDefault(key, "")
            .strip()
            .toLowerCase(Locale.ROOT);
        return "yes".equals(value) || "true".equals(value) || "1".equals(value);
    }

    /**
     * 只查找 DSM 三字母语言对应的元数据，空译文使用默认值。
     */
    // prettier-ignore
    private String localized(Map<String, String> info
            , String field
            , String language
            , String fallback) {
        if (!language.matches("[a-zA-Z]{3}")) {
            return fallback;
        }
        String translated = info.get(field + "_" + language.toLowerCase(Locale.ROOT));
        return translated == null || translated.isBlank() ? fallback : translated;
    }

    /**
     * 同一套件的兼容版本候选及已校验的索引。
     */
    private record Candidate(SpkArtifactDto artifact,
        DsmArtifactIndex.Entry index) {}
}
