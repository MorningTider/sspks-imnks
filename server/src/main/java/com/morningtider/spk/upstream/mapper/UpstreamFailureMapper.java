package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamFailureDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 保存项目检测失败记录。
 */
@Mapper
public interface UpstreamFailureMapper extends BaseMapper<UpstreamFailureDo> {}
