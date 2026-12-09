package com.morningtider.spk.artifact.mapper;

import com.morningtider.spk.artifact.dto.SpkUploadFailure;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 按管理员查询条件保存和读取安装包上传失败记录。 */
@Mapper
public interface SpkUploadFailureMapper {
    /** 新增一次失败记录。 */
    void insert(SpkUploadFailure failure);

    /** 统计匹配筛选条件的记录。 */
    long count(@Param("keyword") String keyword,
        @Param("errorCode") String errorCode);

    /** 从数据库读取指定页失败记录。 */
    List<SpkUploadFailure> page(@Param("keyword") String keyword,
        @Param("errorCode") String errorCode,
        @Param("offset") long offset,
        @Param("limit") int limit);
}
