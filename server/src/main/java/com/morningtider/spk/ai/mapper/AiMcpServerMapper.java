package com.morningtider.spk.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.ai.entity.AiMcpServerDo;
import org.apache.ibatis.annotations.Mapper;

/** 保存平台 MCP 服务授权。 */
@Mapper
public interface AiMcpServerMapper extends BaseMapper<AiMcpServerDo> {}
