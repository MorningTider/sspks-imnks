package com.morningtider.spk.artifact.mapper;

import com.morningtider.spk.artifact.entity.TrustedImportDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 可信导入状态机。写入条件同时限定申请、前一状态和最新记录。
 */
@Mapper
public interface TrustedImportMapper {
    /** 读取制品最近的申请，按提交顺序倒排。 */
    List<TrustedImportDo> recent(@Param("id") String id,
        @Param("limit") int limit);

    /** 仅在前次申请没有变化且没有正在执行的核验时排队。 */
    int start(@Param("r") TrustedImportDo row,
        @Param("previous") String previous,
        @Param("cutoff") long cutoff);

    /** 超时或被替代的任务不能回写结果。 */
    int finish(@Param("r") TrustedImportDo row, @Param("cutoff") long cutoff);

    /** 对本次验收记录授权。 */
    int approve(@Param("id") String id,
        @Param("actor") String actor,
        @Param("now") long now);

    /** 保留此前的审核和撤销人。 */
    int revoke(@Param("id") String id,
        @Param("actor") String actor,
        @Param("now") long now);
}
