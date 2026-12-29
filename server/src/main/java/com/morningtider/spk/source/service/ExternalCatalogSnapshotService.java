package com.morningtider.spk.source.service;

import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.source.dto.ExternalCatalogTargetDto;
import com.morningtider.spk.source.dto.ExternalPackageDto;
import java.util.List;

/** 为第三方目录分页保存短期快照，并保留原始导入索引。 */
public interface ExternalCatalogSnapshotService {
    String saved(String owner,
        String sourceId,
        List<ExternalCatalogTargetDto> targets);

    String temporary(String owner, String url, String firmware, String model);

    String upload(String owner, byte[] bytes);

    ListPage<Entry> page(String owner,
        String id,
        String keyword,
        int page,
        int size);

    byte[] raw(String owner, String id);

    record Entry(int index,
        ExternalPackageDto item,
        String arch,
        List<ExternalCatalogTargetDto> targets) {}
}
