package com.morningtider.spk.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.ai.entity.AiProviderDo;
import org.apache.ibatis.annotations.Mapper;

/**
 * 读写 AI 服务配置。
 */
@Mapper
public interface AiProviderMapper extends BaseMapper<AiProviderDo> {}
