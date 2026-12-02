package com.morningtider.spk.source.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.common.component.ServiceException;
import com.morningtider.spk.source.component.ExternalCatalogClient;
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
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 解析第三方 DSM 目录快照，保留下载与完整性校验所需的声明。
 */
@Service
public class ExternalCatalogServiceImpl implements ExternalCatalogService {

    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PACKAGES = 2000;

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
    public void validateSource(String sourceUrl, String firmware) {
        externalCatalogClient.validateCatalogUri(catalogUri(sourceUrl, firmware));
    }

    private URI catalogUri(String sourceUrl, String firmware) {
        if (sourceUrl == null ||
            firmware == null ||
            sourceUrl.length() > 2048 ||
            !firmware.matches("7[.][0-9]{1,3}-[0-9]{1,10}")) {
            throw invalid();
        }
        String[] version = firmware.split("[.-]");
        try {
            UriComponentsBuilder query = UriComponentsBuilder.fromUri(URI.create(sourceUrl))
                .replaceQueryParam("unique", "synology_geminilake_920%2B")
                .replaceQueryParam("arch", "geminilake")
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
        Long size =
            sizeNode.isIntegralNumber() &&
            sizeNode.canConvertToLong() &&
            sizeNode.longValue() >= 0
                ? sizeNode.longValue()
                : null;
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
