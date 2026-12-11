package com.morningtider.spk.mcp.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.mcp.dto.McpAccessTokenDto;
import com.morningtider.spk.mcp.service.McpAccessTokenService;
import com.morningtider.spk.mcp.vo.McpTokenVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员在平台界面为外部 MCP 客户端签发和撤销令牌。 */
@RestController
@RequestMapping("/api/admin/mcp/tokens")
public class McpTokenAdminController {

    @Resource
    private McpAccessTokenService tokens;

    /** 显示凭据状态及作用域。 */
    @GetMapping
    public Result<List<McpTokenVo>> list() {
        return ResultUtils.success(tokens.list().stream().map(McpTokenVo::from).toList());
    }

    /** 首次签发仅在此响应返回明文。 */
    @PostMapping
    public ResponseEntity<Result<McpTokenVo.Issued>> issue(@RequestBody McpTokenVo.Create request) {
        McpAccessTokenDto.Issued issued = tokens.issue(request.name(),
            request.projectId(),
            request.triggerAllowed(),
            request.expiresInDays());
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ResultUtils.success(new McpTokenVo.Issued(McpTokenVo.from(issued.credential()),
                        issued.token())));
    }

    /** 立即撤销令牌的后续调用权。 */
    @DeleteMapping("/{id}")
    public Result<Void> revoke(@PathVariable String id) {
        tokens.revoke(id);
        return ResultUtils.success();
    }
}
