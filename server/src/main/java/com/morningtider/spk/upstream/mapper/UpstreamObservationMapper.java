package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamObservationDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 保存各上游项目最近一次成功查询的结果。
 */
@Mapper
public interface UpstreamObservationMapper
    extends BaseMapper<UpstreamObservationDo>
{
    String assetSnapshot(@Param("project") String project);

    void saveAssetSnapshot(@Param("project") String project,
        @Param("snapshot") String snapshot);
}
