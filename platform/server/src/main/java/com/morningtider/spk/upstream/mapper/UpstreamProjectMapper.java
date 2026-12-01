package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 上游项目配置的持久化接口。
 */
@Mapper
public interface UpstreamProjectMapper extends BaseMapper<UpstreamProjectDo> {}
