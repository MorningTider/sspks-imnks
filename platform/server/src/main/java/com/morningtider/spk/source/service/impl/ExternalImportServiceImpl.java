package com.morningtider.spk.source.service.impl;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.service.PackageStore;
import com.morningtider.spk.artifact.support.SpkInspector;
import com.morningtider.spk.source.dto.ExternalImportDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    private PackageStore packageStore;

    @Resource
    private ExternalImportMapper externalImportMapper;

    @Override
    public SpkArtifactDto importPackage(InputStream catalog,
        int index,
        InputStream spk) throws Exception {
        List<ExternalPackageDto> entries = externalCatalogService.preview(catalog);
        if (index < 0 || index >= entries.size()) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID);
        }
        ExternalPackageDto selected = entries.get(index);
        if (selected.md5() == null) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_PACKAGE_MD5_REQUIRED);
        }
        Path temporary = Files.createTempFile("external-spk-", ".tmp");
        try {
            return verifyAndStore(temporary, selected, spk);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private SpkArtifactDto verifyAndStore(Path temporary,
        ExternalPackageDto selected,
        InputStream spk) throws Exception {
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        long size;
        try (DigestInputStream source = new DigestInputStream(new DigestInputStream(spk, md5),
                sha256);
            OutputStream target = Files.newOutputStream(temporary)) {
            size = source.transferTo(target);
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
            HexFormat.of().formatHex(sha256.digest()));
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
