package com.morningtider.spk.terminal.service;

import com.morningtider.spk.terminal.dto.TerminalDto;
import jakarta.servlet.http.HttpSession;
import java.util.List;

/** 管理员在工作台登录会话中按设备授权的交互式 SSH 终端。 */
public interface TerminalService {
    /** 建立独占设备会话，生产目标需额外确认。 */
    TerminalDto open(HttpSession session,
        String actor,
        String deviceId,
        TerminalDto.Authorization authorization);
    /** 校验会话所有者和即时权限后，调整终端大小并交换一批数据。 */
    TerminalDto exchange(HttpSession session,
        String actor,
        String deviceId,
        String id,
        int cols,
        int rows,
        String input);
    /** 断开当前浏览器自己的连接。 */
    void close(HttpSession session, String actor, String deviceId, String id);
    /** 管理员按审计事件撤销设备交互授权。 */
    void revoke(String deviceId, String auditId, String actor);
    /** 返回该设备最近的终端使用情况。 */
    List<TerminalDto.Audit> history(String deviceId);
}
