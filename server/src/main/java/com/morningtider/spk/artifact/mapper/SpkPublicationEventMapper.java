package com.morningtider.spk.artifact.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.entity.SpkPublicationEventDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 发布状态审计记录的持久化接口。
 */
@Mapper
public interface SpkPublicationEventMapper
    extends BaseMapper<SpkPublicationEventDo> {}
