package com.morningtider.spk.mcp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.mcp.entity.McpAccessTokenDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 持久化 MCP 访问凭据及其撤销状态。 */
@Mapper
public interface McpAccessTokenMapper extends BaseMapper<McpAccessTokenDo> {
    /** 原子撤销首次匹配的有效凭据。 */
    int revoke(@Param("id") String id, @Param("now") long now);
}
