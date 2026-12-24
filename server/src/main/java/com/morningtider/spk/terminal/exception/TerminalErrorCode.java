package com.morningtider.spk.terminal.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 仅提供可公开的会话状态，不输出 SSH 异常正文。 */
@Getter
@AllArgsConstructor
public enum TerminalErrorCode implements ServiceCode {
    DENIED("0110001",
        HttpStatus.FORBIDDEN,
        "请用当前管理员密码授权，确认设备身份与环境后重试"),
    CLOSED("0110002", HttpStatus.CONFLICT, "连接已结束或授权失效，请重新连接"),
    INVALID("0110003",
        HttpStatus.BAD_REQUEST,
        "终端窗口大小或输入长度超出限制"),
    CONNECT("0110004",
        HttpStatus.BAD_GATEWAY,
        "无法建立或继续 SSH 终端会话，请核对设备及远端 Shell 权限"),
    BUSY("0110005", HttpStatus.CONFLICT, "这台设备已有交互连接，请先断开");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
