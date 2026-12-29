package com.morningtider.spk.source.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.artifact.support.DsmTarget;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.service.ExternalCatalogService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 解析第三方 DSM 目录快照，保留下载与完整性校验所需的声明。
 */
@Service
public class ExternalCatalogServiceImpl implements ExternalCatalogService {

    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PACKAGES = 2000;

    private static final int MAX_TARGETS = 4;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private ExternalCatalogClient externalCatalogClient;

    @Override
    public byte[] fetchSnapshot(String sourceUrl,
        String firmware,
        String token) {
        byte[] body = externalCatalogClient.fetch(catalogUri(sourceUrl, firmware),
            token);
        preview(new ByteArrayInputStream(body));
        return body;
    }

    @Override
    public byte[] fetchPublicDirectory(String sourceUrl,
        ExternalCatalogTargetDto device,
        String language) {
        URI target = UriComponentsBuilder.fromUri(catalogUri(sourceUrl, device))
            .replaceQueryParam("language", language)
            .build(true)
            .toUri();
        return externalCatalogClient.fetch(target);
    }

    @Override
    public void validateSource(String sourceUrl, String firmware) {
        externalCatalogClient.validateCatalogUri(catalogUri(sourceUrl, firmware));
    }

    @Override
    public List<ExternalCatalogMatchDto> queryMatrix(String sourceUrl,
        List<ExternalCatalogTargetDto> targets,
        String token) {
        Map<ExternalCatalogTargetDto, URI> queries = matrixQueries(sourceUrl,
            targets);
        Map<Variant, ExternalPackageDto> entries = new LinkedHashMap<>();
        Map<Variant, Set<ExternalCatalogTargetDto>> matches =
            new LinkedHashMap<>();
        queries.forEach((target, uri) -> {
            byte[] body = externalCatalogClient.fetch(uri, token);
            for (ExternalPackageDto entry : preview(new ByteArrayInputStream(body))) {
                String md5 =
                    entry.md5() == null
                        ? null
                        : entry.md5().toLowerCase(Locale.ROOT);
                Variant variant = new Variant(entry.packageId(),
                    entry.version(),
                    target.arch(),
                    md5,
                    entry.size(),
                    md5 == null ? entry.downloadUrl() : null);
                entries.putIfAbsent(variant, entry);
                matches
                    .computeIfAbsent(variant, key -> new LinkedHashSet<>())
                    .add(target);
                if (entries.size() > MAX_PACKAGES) {
                    throw invalid();
                }
            }
        });
        return entries
            .entrySet()
            .stream()
            .map(row ->
                new ExternalCatalogMatchDto(row.getValue(),
                    row.getKey().arch(),
                    List.copyOf(matches.get(row.getKey()))))
            .toList();
    }

    @Override
    public List<ExternalPackageDto> fetchTarget(String sourceUrl,
        ExternalCatalogTargetDto target,
        String token) {
        if (target == null) {
            throw invalid();
        }
        URI uri = matrixQueries(sourceUrl, List.of(target)).get(target);
        return preview(new ByteArrayInputStream(externalCatalogClient.fetch(uri, token)));
    }

    @Override
    public List<ExternalCatalogTargetDto> validateMatrix(String sourceUrl,
        List<ExternalCatalogTargetDto> targets) {
        return List.copyOf(matrixQueries(sourceUrl, targets).keySet());
    }

    private Map<ExternalCatalogTargetDto, URI> matrixQueries(String sourceUrl,
        List<ExternalCatalogTargetDto> targets) {
        if (targets == null || targets.isEmpty() || targets.size() > MAX_TARGETS) {
            throw invalid();
        }
        Map<ExternalCatalogTargetDto, URI> queries = new LinkedHashMap<>();
        for (ExternalCatalogTargetDto target : targets) {
            if (target == null ||
                DsmTarget.device(target.unique(), target.arch()) == null ||
                !target
                    .unique()
                    .startsWith("synology_" + target.arch() + "_") ||
                target.unique().contains(" ")) {
                throw invalid();
            }
            queries.put(target, catalogUri(sourceUrl, target));
        }
        return queries;
    }

    private record Variant(String packageId,
        String version,
        String arch,
        String md5,
        Long size,
        String url) {}

    private URI catalogUri(String sourceUrl, String firmware) {
        return catalogUri(sourceUrl,
            new ExternalCatalogTargetDto(DsmTarget.DEFAULT.unique(),
                DsmTarget.DEFAULT.arch(),
                firmware));
    }

    private URI catalogUri(String sourceUrl, ExternalCatalogTargetDto target) {
        String firmware = target.firmware();
        if (sourceUrl == null ||
            firmware == null ||
            sourceUrl.length() > 2048 ||
            !firmware.matches("7[.][0-9]{1,3}-[0-9]{1,10}")) {
            throw invalid();
        }
        String[] version = firmware.split("[.-]");
        try {
            UriComponentsBuilder query = UriComponentsBuilder.fromUri(URI.create(sourceUrl))
                .replaceQueryParam("unique",
                    target.unique().replace("+", "%2B"))
                .replaceQueryParam("arch", target.arch())
                .replaceQueryParam("major", version[0])
                .replaceQueryParam("minor", version[1])
                .replaceQueryParam("build", version[2])
                .replaceQueryParam("package_update_channel", "stable");
            if (!query.build(true).getQueryParams().containsKey("language")) {
                query.queryParam("language", "chs");
            }
            return query.build(true).toUri();
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    @Override
    public List<ExternalPackageDto> preview(InputStream input) {
        try {
            byte[] bytes = input.readNBytes(MAX_CATALOG_BYTES + 1);
            if (bytes.length > MAX_CATALOG_BYTES) {
                throw invalid();
            }
            JsonNode root = objectMapper.readTree(bytes);
            JsonNode packages = root == null ? null : root.path("packages");
            if (packages == null ||
                !packages.isArray() ||
                packages.size() > MAX_PACKAGES) {
                throw invalid();
            }

            List<ExternalPackageDto> items = new ArrayList<>(packages.size());
            for (JsonNode entry : packages) {
                items.add(parseEntry(entry));
            }
            return items;
        } catch (IOException | IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private ExternalPackageDto parseEntry(JsonNode entry) {
        String packageId = text(entry, "package", 128);
        String version = text(entry, "version", 255);
        String link = text(entry, "link", 2048);
        String displayName = text(entry, "dname", 255);
        String md5 = text(entry, "md5", 32);
        JsonNode sizeNode = entry.path("size");
        Long size = null;
        if (sizeNode.isIntegralNumber() &&
            sizeNode.canConvertToLong() &&
            sizeNode.longValue() >= 0) {
            size = sizeNode.longValue();
        } else if (sizeNode.isTextual() && sizeNode.textValue().matches("[0-9]{1,19}")) {
            size = Long.valueOf(sizeNode.textValue());
        }
        if (packageId == null ||
            version == null ||
            link == null ||
            (entry.hasNonNull("size") && size == null) ||
            (entry.hasNonNull("md5") &&
                (md5 == null || !md5.matches("[0-9a-fA-F]{32}")))) {
            throw invalid();
        }
        URI url = URI.create(link);
        if (url.getHost() == null ||
            url.getUserInfo() != null ||
            url.getFragment() != null ||
            (!"https".equalsIgnoreCase(url.getScheme()) &&
                !"http".equalsIgnoreCase(url.getScheme()))) {
            throw invalid();
        }
        return new ExternalPackageDto(packageId,
            version,
            displayName == null ? packageId : displayName,
            url.toASCIIString(),
            size,
            md5);
    }

    private String text(JsonNode entry, String field, int maxLength) {
        JsonNode value = entry.path(field);
        return value.isTextual() &&
            !value.textValue().isBlank() &&
            value.textValue().length() <= maxLength
            ? value.textValue()
            : null;
    }

    private ServiceException invalid() {
        return new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID);
    }
}
