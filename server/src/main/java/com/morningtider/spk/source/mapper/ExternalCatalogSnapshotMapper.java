package com.morningtider.spk.source.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 按管理员保存和查询有限期的第三方目录快照。 */
@Mapper
public interface ExternalCatalogSnapshotMapper {
    record Row(String snapshotId,
        int ordinal,
        String packageId,
        String version,
        String displayName,
        String downloadUrl,
        Long size,
        String md5,
        String arch,
        String targetsJson) {}

    void prune(@Param("owner") String owner, @Param("now") long now);

    void create(@Param("id") String id,
        @Param("owner") String owner,
        @Param("expires") long expires,
        @Param("raw") byte[] raw);

    void insertRows(@Param("rows") List<Row> rows);

    boolean available(@Param("id") String id,
        @Param("owner") String owner,
        @Param("now") long now);

    record RawCatalog(byte[] bytes) {}

    RawCatalog raw(@Param("id") String id);

    long count(@Param("id") String id, @Param("keyword") String keyword);

    List<Row> page(@Param("id") String id,
        @Param("keyword") String keyword,
        @Param("offset") long offset,
        @Param("limit") int limit);
}
