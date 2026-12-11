package com.morningtider.spk.mcp.service;

import com.morningtider.spk.mcp.dto.McpAccessTokenDto;
import java.util.List;
import java.util.Optional;

/** 签发、撤销和校验独立的 MCP 项目令牌。 */
public interface McpAccessTokenService {
    /** 返回管理信息，省略凭据摘要。 */
    List<McpAccessTokenDto> list();

    /** 为现有项目签发限定期限的令牌。 */
    McpAccessTokenDto.Issued issue(String name,
        String projectId,
        boolean triggerAllowed,
        int expiresInDays);

    /** 撤销指定令牌，重复撤销等同成功。 */
    void revoke(String id);

    /** 校验 Bearer 请求头并返回尚未过期或撤销的项目授权。 */
    Optional<McpAccessTokenDto> authenticate(String authorization);
}
