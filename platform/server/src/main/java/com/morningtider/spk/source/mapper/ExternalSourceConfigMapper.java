package com.morningtider.spk.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.source.entity.ExternalSourceConfigDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 读写管理员保存的套件源配置。
 */
@Mapper
public interface ExternalSourceConfigMapper
    extends BaseMapper<ExternalSourceConfigDo> {}
