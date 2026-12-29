package com.morningtider.spk.repository.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.exception.ArtifactErrorCode;
import com.morningtider.spk.artifact.exception.ArtifactException;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.service.SpkSourceService;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.artifact.support.SpkVersion;
import com.morningtider.spk.build.support.BuildPackageInfo;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.repository.component.DsmArtifactIndex;
import com.morningtider.spk.repository.dto.CatalogCreditDto;
import com.morningtider.spk.repository.dto.DsmCategoryDto;
import com.morningtider.spk.repository.entity.SpkCatalogCreditDo;
import com.morningtider.spk.repository.entity.SpkDsmCategoryDo;
import com.morningtider.spk.repository.mapper.SpkCatalogCreditMapper;
import com.morningtider.spk.repository.mapper.SpkDsmCategoryMapper;
import com.morningtider.spk.repository.service.DsmRepositoryService;
import com.morningtider.spk.repository.support.DsmSupplyPolicy;
import com.morningtider.spk.repository.support.DsmSupplyPolicy.Candidate;
import com.morningtider.spk.repository.support.DsmSupplyPolicy.Rollback;
import com.morningtider.spk.repository.vo.DsmPackageVo;
import com.morningtider.spk.repository.vo.DsmRepositoryVo;
import com.morningtider.spk.source.dto.ExternalFeedResultDto.Selection;
import com.morningtider.spk.source.service.ExternalFeedService;
import com.morningtider.spk.upstream.dto.ProjectPackageMetadata;
import com.morningtider.spk.upstream.support.ProjectPackageMetadataValidator;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

/**
 * 按 DSM 版本筛选已发布套件，从原始 SPK 读取 DSM 兼容范围和依赖字段。
 */
@Service
public class DsmRepositoryServiceImpl implements DsmRepositoryService {

    @Resource
    private SpkSourceService sourcePolicy;

    @Resource
    private PackageStore packages;

    @Resource
    private ExternalFeedService externalFeeds;

    @Resource
    private DsmArtifactIndex artifactIndex;

    @Resource
    private SpkCatalogCreditMapper credits;

    @Resource
    private SpkDsmCategoryMapper categoryMapper;

    @Value("${platform.repository-base-url}")
    private String publicBase;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Override
    public List<SpkArtifactDto> compatiblePublished(String firmware,
        DsmTarget target) {
        return latestByTarget(firmware, target)
            .values()
            .stream()
            .map(Candidate::artifact)
            .toList();
    }

    private Map<String, Candidate> latestByTarget(String firmware,
        DsmTarget target) {
        Map<String, Candidate> latest = new LinkedHashMap<>();
        for (Candidate candidate : publishedCandidates(readCandidates(packages.list(true), firmware, target))) {
            latest.merge(candidate.artifact().getPackageId(),
                candidate,
                (left, right) -> DsmSupplyPolicy.latest(left, right, target));
        }

        return latest;
    }

    /**
     * 每个套件仅返回与目标兼容的最高版本。
     */
    @Override
    public DsmRepositoryVo catalog(String firmware,
        String baseUrl,
        String language,
        DsmTarget target) {
        Map<String, Candidate> latest = latestByTarget(firmware, target);
        Map<String, List<String>> categories = categoriesByPackage(latest.keySet());
        List<DsmRepositoryVo.Entry> result = new ArrayList<>();
        for (Candidate candidate : latest.values()) {
            result.add(toPackage(candidate,
                    baseUrl,
                    language,
                    categories.getOrDefault(candidate.artifact().getPackageId(),
                        List.of())));
        }
        for (Selection selection : externalFeeds
            .resolve(firmware, language, target)
            .selections()) {
            if (!latest.containsKey(selection.item().packageId())) result.add(selection.item());
        }
        return new DsmRepositoryVo(result);
    }

    @Override
    public DsmRepositoryVo acceptanceCatalog(SpkArtifactDto artifact,
        Path file,
        String firmware,
        String baseUrl,
        String language,
        DsmTarget target) {
        try {
            Candidate candidate = compatibleCandidate(artifact,
                file,
                firmware,
                target);
            if (candidate != null) {
                applyCredit(candidate, null);
            }
            return new DsmRepositoryVo(candidate == null
                    ? List.of()
                    : List.of(toPackage(candidate,
                              baseUrl,
                              language,
                              categoriesForPackage(artifact.getPackageId()))));
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                exception);
        }
    }

    @Override
    public List<String> dsmCategories(String id) {
        return categoriesForPackage(packages.find(id, false).getPackageId());
    }

    @Override
    // prettier-ignore
    public void saveDsmCategories(String id, List<String> categories) {
        String packageId = packages.find(id, false).getPackageId();
        List<String> selected = standardCategories(categories);
        if (!selected.containsAll(categories)) {
            throw new ArtifactException(ArtifactErrorCode.SPK_DSM_CATEGORY_INVALID);
        }
        if (selected.isEmpty()) {
            categoryMapper.deleteById(packageId);
            return;
        }
        SpkDsmCategoryDo row = new SpkDsmCategoryDo();
        row.setPackageId(packageId);
        row.setCategories(String.join(",", selected));
        categoryMapper.saveCategories(row);
    }

    private List<String> standardCategories(List<String> categories) {
        return DsmCategoryDto.OPTIONS.stream()
            .map(DsmCategoryDto::id)
            .filter(categories::contains)
            .toList();
    }

    private List<String> categoriesForPackage(String packageId) {
        return categoriesByPackage(Set.of(packageId)).getOrDefault(packageId,
            List.of());
    }

    private Map<String, List<String>> categoriesByPackage(Set<String> packageIds) {
        if (packageIds.isEmpty()) {
            return Map.of();
        }
        List<SpkDsmCategoryDo> rows =
            packageIds.size() <= 100
                ? categoryMapper.selectByIds(packageIds)
                : categoryMapper.selectList(null);
        Map<String, List<String>> categories = new LinkedHashMap<>();
        for (SpkDsmCategoryDo row : rows) {
            categories.put(row.getPackageId(),
                standardCategories(Arrays.asList(row.getCategories().split(","))));
        }
        return categories;
    }

    @Override
    public CatalogCreditDto credit(String id) {
        packages.find(id, false);
        SpkCatalogCreditDo row = credits.selectById(id);
        return row == null
            ? new CatalogCreditDto("", "", "")
            : new CatalogCreditDto(row.getDeveloper(),
                  row.getDeveloperUrl(),
                  row.getPublisher());
    }

    @Override
    public void saveCredit(String id, CatalogCreditDto credit) {
        packages.find(id, false);
        ProjectPackageMetadata checked =
            ProjectPackageMetadataValidator.validate(new ProjectPackageMetadata(credit.developer(),
                    credit.developerUrl(),
                    credit.publisher(),
                    null,
                    null));
        if (checked.developer().isEmpty() &&
            checked.developerUrl().isEmpty() &&
            checked.publisher().isEmpty()) {
            credits.deleteById(id);
            return;
        }
        SpkCatalogCreditDo row = new SpkCatalogCreditDo();
        row.setArtifactId(id);
        row.setDeveloper(checked.developer());
        row.setDeveloperUrl(checked.developerUrl());
        row.setPublisher(checked.publisher());
        credits.saveCredit(row);
    }

    @Override
    public List<SpkArtifactDto> listPublished() {
        return publishedCandidates(readCandidates(packages.list(true), "", null))
            .stream()
            .map(Candidate::artifact)
            .toList();
    }

    @Override
    public List<SpkArtifactDto> listCompatible(String firmware) {
        return listCompatible(firmware, DsmTarget.DEFAULT);
    }

    @Override
    public List<SpkArtifactDto> listCompatible(String firmware,
        DsmTarget target) {
        return publishedCandidates(readCandidates(packages.list(true), firmware, target))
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
        return restore(firmware,
            packageId,
            artifactId,
            expectedVersion,
            actor,
            DsmTarget.DEFAULT,
            null);
    }

    @Override
    public void rollbackForDevice(String firmware,
        String packageId,
        String artifactId,
        String expectedVersion,
        String actor,
        DsmTarget machine,
        List<String> expectedRemoved) {
        if (machine == null ||
            machine.unique() == null ||
            expectedRemoved == null ||
            expectedRemoved.isEmpty()) throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
        restore(firmware,
            packageId,
            artifactId,
            expectedVersion,
            actor,
            machine,
            expectedRemoved);
    }

    private String restore(String firmware,
        String packageId,
        String artifactId,
        String expectedVersion,
        String actor,
        DsmTarget machine,
        List<String> expectedRemoved) {
        SpkArtifactDto target = packages.find(artifactId, false);
        if (!packageId.equals(target.getPackageId()) ||
            DsmSupplyPolicy.ineligible(target) != null) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
        }
        List<SpkArtifactDto> published = packages.publishedVersions(packageId);
        List<Candidate> candidates = readCandidates(published,
            firmware,
            machine);
        Candidate current = candidates
            .stream()
            .reduce((a, b) -> DsmSupplyPolicy.latest(a, b, machine))
            .orElse(null);
        String targetVersion = target.getVersion();
        if (current == null ||
            !expectedVersion.equals(current.artifact().getVersion()) ||
            SpkVersion.compare(current.artifact().getVersion(),
                targetVersion) <= 0) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
        }
        SpkFileVerification verification = packages.verifyForRelease(artifactId);
        DsmArtifactIndex.Entry index;
        try {
            index = artifactIndex.read(verification.file(),
                verification.sha256());
            if (!DsmSupplyPolicy.compatible(index.info(), firmware, machine)) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
            }
        } catch (IOException exception) {
            throw new ArtifactException(ArtifactErrorCode.SPK_REVIEW_FILE_INVALID,
                exception);
        }

        Rollback plan = DsmSupplyPolicy.rollback(candidates,
            new Candidate(target, index),
            firmware,
            machine);
        if (expectedRemoved != null &&
            !expectedRemoved.equals(plan
                    .removed()
                    .stream()
                    .map(item -> item.artifact().getId())
                    .toList())) {
            throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
        }
        String offeredVersion = plan
            .remaining()
            .stream()
            .reduce((a, b) -> DsmSupplyPolicy.latest(a, b, machine))
            .orElseThrow()
            .artifact()
            .getVersion();
        return transactionTemplate.execute(transaction -> {
            if (!published.equals(packages.publishedVersions(packageId))) {
                throw new ArtifactException(ArtifactErrorCode.SPK_ROLLBACK_INVALID);
            }
            for (Candidate candidate : plan.checks()) {
                sourcePolicy.requireAllowed(candidate.artifact(), null);
            }
            packages.publish(verification, actor);
            for (Candidate candidate : plan.removed()) {
                packages.state(candidate.artifact().getId(), "UNLISTED", actor);
            }
            packages.pauseAutomaticPublication(packageId, actor);
            return offeredVersion;
        });
    }

    /** 网页全量目录不应用机型筛选。两种公开目录使用同一份已核验的 INFO 与版本署名。 */
    private List<Candidate> publishedCandidates(List<Candidate> candidates) {
        if (candidates.isEmpty()) return candidates;
        Map<String, SpkCatalogCreditDo> overrides = new LinkedHashMap<>();
        List<String> ids = candidates
            .stream()
            .map(item -> item.artifact().getId())
            .toList();
        for (int i = 0; i < ids.size(); i += 500) {
            for (SpkCatalogCreditDo row : credits.selectByIds(ids.subList(i, Math.min(i + 500, ids.size())))) {
                overrides.put(row.getArtifactId(), row);
            }
        }
        for (Candidate candidate : candidates) {
            applyCredit(candidate, overrides.get(candidate.artifact().getId()));
        }
        return candidates;
    }

    private void applyCredit(Candidate candidate, SpkCatalogCreditDo row) {
        SpkArtifactDto artifact = candidate.artifact();
        Map<String, String> info = candidate.index().info();
        artifact.setMaintainer(row != null && !row.getDeveloper().isBlank()
                ? row.getDeveloper()
                : info.getOrDefault("maintainer", ""));
        artifact.setMaintainerUrl(row != null && !row.getDeveloperUrl().isBlank()
                ? row.getDeveloperUrl()
                : attributionUrl(info, "maintainer_url"));
        boolean hasPublisher = row != null && !row.getPublisher().isBlank();
        artifact.setDistributor(hasPublisher
                ? row.getPublisher()
                : info.getOrDefault("distributor", ""));
        artifact.setDistributorUrl(hasPublisher
                ? BuildPackageInfo.catalogUrl(publicBase,
                      artifact.getPackageId())
                : attributionUrl(info, "distributor_url"));
    }

    private List<Candidate> findCompatible(String firmware,
        List<SpkArtifactDto> published) {
        return readCandidates(published, firmware, DsmTarget.DEFAULT);
    }

    private List<Candidate> readCandidates(List<SpkArtifactDto> published,
        String firmware,
        DsmTarget target) {
        List<Candidate> matches = new ArrayList<>();
        for (SpkArtifactDto artifact : published) {
            try {
                Path file = packages.catalogFile(artifact.getId());
                Candidate candidate =
                    target == null
                        ? new Candidate(artifact,
                              artifactIndex.read(file, artifact.getSha256()))
                        : compatibleCandidate(artifact, file, firmware, target);
                if (candidate != null) {
                    matches.add(candidate);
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

    private Candidate compatibleCandidate(SpkArtifactDto artifact,
        Path file,
        String firmware,
        DsmTarget target) throws IOException {
        if (!SpkVersion.isNumeric(artifact.getVersion())) {
            return null;
        }
        DsmArtifactIndex.Entry index = artifactIndex.read(file,
            artifact.getSha256());
        return DsmSupplyPolicy.compatible(index.info(), firmware, target)
            ? new Candidate(artifact, index)
            : null;
    }

    private Candidate latestVersion(Candidate current, Candidate candidate) {
        return DsmSupplyPolicy.latest(current, candidate, DsmTarget.DEFAULT);
    }

    // prettier-ignore
    private DsmPackageVo toPackage(Candidate candidate
            , String baseUrl
            , String language
            , List<String> categories) {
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
            categories,
            Boolean.TRUE.equals(candidate.index().iconAvailable())
                ? List.of(downloadBase + "/icon.png")
                : List.of(),
            true,
            artifact.getMaintainer(),
            artifact.getMaintainerUrl(),
            artifact.getDistributor(),
            artifact.getDistributorUrl(),
            HtmlUtils.htmlEscape(info.getOrDefault("changelog", "")),
            DsmSupplyPolicy.enabled(info, "qinst"),
            DsmSupplyPolicy.enabled(info, "qstart"),
            DsmSupplyPolicy.enabled(info, "qupgrade"),
            !info.containsKey("startable") || DsmSupplyPolicy.enabled(info, "startable"),
            DsmSupplyPolicy.enabled(info, "silent_install"),
            DsmSupplyPolicy.enabled(info, "silent_uninstall"),
            DsmSupplyPolicy.enabled(info, "silent_upgrade"),
            info.get("auto_upgrade_from"),
            artifact.getPackageId());
    }

    /** 仅向套件中心提供不带认证信息的网页链接，兼容直接上传的第三方包。 */
    private String attributionUrl(Map<String, String> info, String key) {
        String url = info.getOrDefault(key, "").strip();
        return ProjectPackageMetadataValidator.isWebUrl(url) ? url : "";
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
}
