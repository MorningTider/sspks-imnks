package com.morningtider.spk.source.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.source.dto.ExternalCatalogMatchDto;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import com.morningtider.spk.source.exception.ExternalSourceErrorCode;
import com.morningtider.spk.source.exception.ExternalSourceException;
import com.morningtider.spk.source.mapper.ExternalCatalogSnapshotMapper;
import com.morningtider.spk.source.mapper.ExternalCatalogSnapshotMapper.RawCatalog;
import com.morningtider.spk.source.mapper.ExternalCatalogSnapshotMapper.Row;
import com.morningtider.spk.source.service.ExternalCatalogService;
import com.morningtider.spk.source.service.ExternalCatalogSnapshotService;
import com.morningtider.spk.source.service.ExternalSourceConfigService;
import jakarta.annotation.Resource;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 获取经过校验的第三方目录，并使用数据库查询过滤后的页面。 */
@Service
public class ExternalCatalogSnapshotServiceImpl
    implements ExternalCatalogSnapshotService
{

    @Resource
    private ExternalCatalogService catalog;

    @Resource
    private ExternalSourceConfigService configs;

    @Resource
    private ExternalCatalogSnapshotMapper snapshots;

    @Resource
    private TransactionTemplate transactions;

    @Resource
    private ObjectMapper json;

    @Override
    public String saved(String owner,
        String sourceId,
        List<ExternalCatalogTargetDto> targets) {
        if (targets == null || targets.isEmpty()) return upload(owner,
            configs.fetchSnapshot(sourceId));
        List<ExternalCatalogMatchDto> matches = configs.queryMatrix(sourceId,
            targets);
        String id = UUID.randomUUID().toString();
        List<Row> rows = new ArrayList<>();
        for (ExternalCatalogMatchDto match : matches) {
            rows.add(row(id,
                    rows.size(),
                    match.entry(),
                    match.arch(),
                    encodeTargets(match.targets())));
        }
        return store(owner, id, null, rows);
    }

    @Override
    public String temporary(String owner,
        String url,
        String firmware,
        String model) {
        return upload(owner, catalog.fetchSnapshot(url, firmware, null, model));
    }

    @Override
    public String upload(String owner, byte[] bytes) {
        List<ExternalPackageDto> entries = catalog.preview(new ByteArrayInputStream(bytes));
        String id = UUID.randomUUID().toString();
        List<Row> rows = new ArrayList<>();
        for (ExternalPackageDto entry : entries) {
            rows.add(row(id, rows.size(), entry, null, null));
        }
        return store(owner, id, bytes, rows);
    }

    @Override
    @Transactional(readOnly = true)
    public ListPage<Entry> page(String owner,
        String id,
        String keyword,
        int page,
        int size) {
        require(owner, id);
        String query = keyword.strip();
        return ListPage.read(page,
            size,
            snapshots.count(id, query),
            (offset, limit) -> snapshots.page(id, query, offset, limit)).map(row ->
            new Entry(row.ordinal(),
                new ExternalPackageDto(row.packageId(),
                    row.version(),
                    row.displayName(),
                    row.downloadUrl(),
                    row.size(),
                    row.md5()),
                row.arch(),
                decodeTargets(row.targetsJson())));
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] raw(String owner, String id) {
        require(owner, id);
        RawCatalog raw = snapshots.raw(id);
        if (raw == null || raw.bytes() == null) throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID);
        return raw.bytes();
    }

    private void require(String owner, String id) {
        if (!snapshots.available(id, owner, System.currentTimeMillis())) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_SNAPSHOT_EXPIRED);
        }
    }

    private String store(String owner,
        String id,
        byte[] bytes,
        List<Row> rows) {
        transactions.executeWithoutResult(status -> {
            long now = System.currentTimeMillis();
            snapshots.prune(owner, now);
            snapshots.create(id,
                owner,
                now + Duration.ofHours(1).toMillis(),
                bytes);
            for (int start = 0; start < rows.size(); start += 200) {
                snapshots.insertRows(rows.subList(start, Math.min(start + 200, rows.size())));
            }
        });
        return id;
    }

    private Row row(String id,
        int index,
        ExternalPackageDto item,
        String arch,
        String targets) {
        return new Row(id,
            index,
            item.packageId(),
            item.version(),
            item.displayName(),
            item.downloadUrl(),
            item.size(),
            item.md5(),
            arch,
            targets);
    }

    private String encodeTargets(List<ExternalCatalogTargetDto> targets) {
        try {
            return json.writeValueAsString(targets);
        } catch (JsonProcessingException failure) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID,
                failure);
        }
    }

    private List<ExternalCatalogTargetDto> decodeTargets(String raw) {
        if (raw == null) return List.of();
        try {
            return json.readValue(raw,
                new TypeReference<List<ExternalCatalogTargetDto>>() {});
        } catch (JsonProcessingException failure) {
            throw new ExternalSourceException(ExternalSourceErrorCode.EXTERNAL_CATALOG_INVALID,
                failure);
        }
    }
}
