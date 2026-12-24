package com.morningtider.spk.source.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.source.component.ExternalCatalogClient;
import com.morningtider.spk.source.dto.ExternalImportDto;
import com.morningtider.spk.source.dto.ExternalMatrixSelectionDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.dto.ExternalPackageSelectionDto;
import com.morningtider.spk.source.entity.ExternalImportDo;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalImportMapper;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalImportService;
import jakarta.annotation.Resource;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 导入前核对目录大小、摘要以及 SPK 元数据。
 */
@Service
public class ExternalImportServiceImpl implements ExternalImportService {

    @Resource
    private ExternalCatalogService externalCatalogService;

    @Resource
    private ExternalCatalogClient externalCatalogClient;

    @Resource
    private PackageStore packageStore;

    @Resource
    private ExternalImportMapper externalImportMapper;

    @Override
    public SpkArtifactDto importPackage(InputStream catalog,
        int index,
        InputStream spk) throws Exception {
        ExternalPackageDto selected = select(catalog, index);
        Path temporary = Files.createTempFile("external-spk-", ".tmp");
        try {
            Files.copy(spk, temporary, StandardCopyOption.REPLACE_EXISTING);
            return verifyAndStore(temporary,
                selected,
                new SpkOriginInput("EXTERNAL",
                    "LOCAL_UPLOAD",
                    null,
                    null,
                    null,
                    URI.create(selected.downloadUrl()).getHost()));
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public SpkArtifactDto importRemote(InputStream catalog,
        int index,
        boolean redistributionConfirmed) throws Exception {
        if (!redistributionConfirmed) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_REDISTRIBUTION_REQUIRED);
        }
        ExternalPackageDto selected = select(catalog, index);
        URI download = URI.create(selected.downloadUrl());
        return downloadAndStore(selected,
            download,
            null,
            SpkOriginInput.external(null, false, download.getHost()));
    }

    @Override
    public SpkArtifactDto importAuthenticated(InputStream catalog,
        ExternalPackageSelectionDto selection,
        URI source,
        String token) throws Exception {
        ExternalPackageDto selected = select(catalog, selection.index());
        if (!selected.packageId().equals(selection.packageId()) ||
            !selected.version().equals(selection.version()) ||
            !selected.md5().equalsIgnoreCase(selection.md5())) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_CHANGED);
        }
        return downloadFromSource(selected,
            source,
            token,
            SpkOriginInput.external(null, false, source.getHost()));
    }

    @Override
    public SpkArtifactDto importMatrixSelection(List<ExternalPackageDto> entries,
        ExternalMatrixSelectionDto selection,
        URI source,
        String token,
        SpkOriginInput origin) throws Exception {
        ExternalPackageDto selected = entries
            .stream()
            .filter(entry ->
                    entry.packageId().equals(selection.packageId()) &&
                    entry.version().equals(selection.version()) &&
                    entry.md5() != null &&
                    entry.md5().equalsIgnoreCase(selection.md5()) &&
                    Objects.equals(entry.size(), selection.size()))
            .findFirst()
            .orElseThrow(() ->
                new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_CHANGED));
        return downloadFromSource(selected, source, token, origin);
    }

    private SpkArtifactDto downloadFromSource(ExternalPackageDto selected,
        URI source,
        String token,
        SpkOriginInput origin) throws Exception {
        URI download = URI.create(selected.downloadUrl());
        if (token != null &&
            (!"https".equalsIgnoreCase(download.getScheme()) ||
                !source.getHost().equalsIgnoreCase(download.getHost()) ||
                (source.getPort() == -1 ? 443 : source.getPort()) !=
                    (download.getPort() == -1 ? 443 : download.getPort()))) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_TOKEN_SCOPE);
        }
        return downloadAndStore(selected, download, token, origin);
    }

    private SpkArtifactDto downloadAndStore(ExternalPackageDto selected,
        URI download,
        String token,
        SpkOriginInput origin) throws Exception {
        Path temporary = Files.createTempFile("external-spk-", ".tmp");
        try {
            externalCatalogClient.download(download,
                temporary,
                selected.size(),
                token);
            return verifyAndStore(temporary, selected, origin);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private ExternalPackageDto select(InputStream catalog, int index) {
        List<ExternalPackageDto> entries = externalCatalogService.preview(catalog);
        if (index < 0 || index >= entries.size()) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID);
        }
        ExternalPackageDto selected = entries.get(index);
        if (selected.md5() == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_MD5_REQUIRED);
        }
        return selected;
    }

    private SpkArtifactDto verifyAndStore(Path temporary,
        ExternalPackageDto selected,
        SpkOriginInput origin) throws Exception {
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        long size;
        try (DigestInputStream source = new DigestInputStream(new DigestInputStream(Files.newInputStream(temporary), md5),
                sha256)) {
            size = source.transferTo(OutputStream.nullOutputStream());
        }
        if ((selected.size() != null && selected.size() != size) ||
            !selected
                .md5()
                .equalsIgnoreCase(HexFormat.of().formatHex(md5.digest()))) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_MISMATCH);
        }
        Map<String, String> metadata;
        try {
            metadata = SpkInspector.inspect(temporary);
        } catch (IOException exception) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_MISMATCH,
                exception);
        }
        if (!selected.packageId().equals(metadata.get("package")) ||
            !selected.version().equals(metadata.get("version"))) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_MISMATCH);
        }
        SpkArtifactDto artifact = packageStore.importFile(temporary,
            HexFormat.of().formatHex(sha256.digest()),
            origin);
        recordSource(selected, artifact);
        return artifact;
    }

    @Override
    public List<ExternalImportDto> listSources(String artifactId) {
        return externalImportMapper
            .listByArtifact(artifactId)
            .stream()
            .map(source ->
                new ExternalImportDto(source.getSourceUrl(),
                    source.getMd5(),
                    source.getSha256(),
                    source.getImportedAt()))
            .toList();
    }

    private void recordSource(ExternalPackageDto selected,
        SpkArtifactDto artifact) {
        String sourceUrl = selected.downloadUrl().split("[?]", 2)[0];
        String identity = artifact.getId() + "\n" + sourceUrl;
        ExternalImportDo source = new ExternalImportDo();
        source.setId(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString());
        source.setArtifactId(artifact.getId());
        source.setSourceUrl(sourceUrl);
        source.setMd5(selected.md5().toLowerCase(Locale.ROOT));
        source.setSha256(artifact.getSha256());
        source.setImportedAt(Instant.now().toEpochMilli());
        try {
            externalImportMapper.insert(source);
        } catch (DataAccessException exception) {
            if (externalImportMapper.selectById(source.getId()) == null) {
                throw exception;
            }
        }
    }
}
