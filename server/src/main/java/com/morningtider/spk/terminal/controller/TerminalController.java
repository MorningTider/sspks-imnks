package com.morningtider.spk.terminal.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.terminal.dto.TerminalDto;
import com.morningtider.spk.terminal.service.TerminalService;
import com.morningtider.spk.terminal.vo.TerminalVo;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 成员仅开放明示授权的交互接口。所有交互操作沿用工作台会话与 CSRF 校验，令牌不进入 URL。 */
@RestController
public class TerminalController {

    private static final String ADMIN =
        "/api/admin/devices/{deviceId}/terminal";
    private static final String MEMBER =
        "/api/account/device-space/{deviceId}/terminal";

    @Resource
    private TerminalService terminals;

    /**
     * 申请本次设备 Shell 授权。
     *
     * @param deviceId 目标设备标识
     * @param request 目标确认与工作台重新认证
     * @param session 当前登录会话
     * @param actor 当前登录人
     * @return 已建立的连接
     */
    @PostMapping({ ADMIN + "/open", MEMBER + "/open" })
    public Result<TerminalVo> open(@PathVariable String deviceId,
        @RequestBody TerminalVo.Open request,
        HttpSession session,
        Principal actor) {
        TerminalDto.Authorization authorization = new TerminalDto.Authorization(request.password(),
            request.host(),
            request.username(),
            request.port(),
            request.environment(),
            request.fingerprint(),
            request.productionConfirmed());
        return ResultUtils.success(view(terminals.open(session,
                    actor.getName(),
                    deviceId,
                    authorization)));
    }

    /**
     * 读取输出并按需写入输入或调整窗口大小。
     *
     * @param deviceId 目标设备标识
     * @param request 连接和输入
     * @param session 当前登录会话
     * @param actor 当前登录人
     * @return 本轮字节与结束状态
     */
    @PostMapping({ ADMIN + "/exchange", MEMBER + "/exchange" })
    public Result<TerminalVo> exchange(@PathVariable String deviceId,
        @RequestBody TerminalVo.Input request,
        HttpSession session,
        Principal actor) {
        return ResultUtils.success(view(terminals.exchange(session,
                    actor.getName(),
                    deviceId,
                    request.id(),
                    request.cols(),
                    request.rows(),
                    request.input())));
    }

    /**
     * 主动关闭本次浏览器会话。
     *
     * @param deviceId 目标设备标识
     * @param request 本人持有的连接标识
     * @param session 当前登录会话
     * @param actor 当前登录人
     * @return 断开结果
     */
    @PostMapping({ ADMIN + "/close", MEMBER + "/close" })
    public Result<Void> close(@PathVariable String deviceId,
        @RequestBody TerminalVo.Close request,
        HttpSession session,
        Principal actor) {
        terminals.close(session, actor.getName(), deviceId, request.id());
        return ResultUtils.success(null);
    }

    /**
     * 终止指定设备的授权会话。
     *
     * @param deviceId 设备标识
     * @param auditId 审计事件标识
     * @param actor 当前管理员
     * @return 终止结果
     */
    @PostMapping(ADMIN + "/revoke/{auditId}")
    public Result<Void> revoke(@PathVariable String deviceId,
        @PathVariable String auditId,
        Principal actor) {
        terminals.revoke(deviceId, auditId, actor.getName());
        return ResultUtils.success(null);
    }

    /**
     * 读取最近会话记录。
     *
     * @param deviceId 设备标识
     * @return 授权及断开摘要
     */
    @GetMapping(ADMIN + "/history")
    public Result<List<TerminalVo.Audit>> history(@PathVariable String deviceId) {
        return ResultUtils.success(terminals
                .history(deviceId)
                .stream()
                .map(entry ->
                    new TerminalVo.Audit(entry.id(),
                        entry.actor(),
                        entry.target(),
                        entry.environment(),
                        entry.startedAt(),
                        entry.endedAt(),
                        entry.outcome()))
                .toList());
    }

    private TerminalVo view(TerminalDto dto) {
        return new TerminalVo(dto.id(), dto.host(), dto.output(), dto.ended());
    }
}
