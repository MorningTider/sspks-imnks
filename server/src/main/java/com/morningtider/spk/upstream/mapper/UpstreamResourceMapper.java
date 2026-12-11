package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamResourceDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 分页读取每项资源的当前修订。 */
@Mapper
public interface UpstreamResourceMapper extends BaseMapper<UpstreamResourceDo> {
    /** 读取资源的最新修订。 */
    UpstreamResourceDo latest(@Param("id") String id);

    /** 统计符合筛选条件的资源。 */
    long countCurrent(@Param("keyword") String keyword,
        @Param("type") String type,
        @Param("archived") boolean archived);

    /** 分页查询符合条件的资源。 */
    List<UpstreamResourceDo> current(@Param("keyword") String keyword,
        @Param("type") String type,
        @Param("archived") boolean archived,
        @Param("offset") long offset,
        @Param("limit") int limit);
}
