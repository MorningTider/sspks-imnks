package com.morningtider.spk.device.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 设备管理与只读 SSH 连接错误码。
 */
@Getter
@AllArgsConstructor
public enum DeviceErrorCode implements ServiceCode {
    INVALID("0100001",
        HttpStatus.BAD_REQUEST,
        "请检查设备名称、地址、端口、账号、认证方式及时间范围"),
    MISSING("0100002", HttpStatus.NOT_FOUND, "设备不存在"),
    DISABLED("0100003", HttpStatus.CONFLICT, "设备已停用"),
    CHANGED("0100004",
        HttpStatus.CONFLICT,
        "设备状态或配置已更改，请刷新后重试"),
    BUSY("0100005", HttpStatus.CONFLICT, "该设备正在同步，请稍后重试"),
    BAD_SECRET("0100006",
        HttpStatus.BAD_REQUEST,
        "请提供有效密码或无口令 SSH 私钥，更改账号或认证方式需重新输入凭证"),
    KEY("0100007",
        HttpStatus.SERVICE_UNAVAILABLE,
        "设备凭证加密密钥缺失或不匹配，请检查 SPK_DEVICE_MASTER_KEY"),
    UNTRUSTED("0100008", HttpStatus.CONFLICT, "请先核对并确认主机指纹"),
    MISMATCH("0100009",
        HttpStatus.CONFLICT,
        "SSH 主机身份不匹配，已阻止认证。请核对设备地址及指纹"),
    TIMEOUT("0100010", HttpStatus.GATEWAY_TIMEOUT, "SSH 连接或只读采集超时"),
    INVALID_PATH("0100011",
        HttpStatus.BAD_REQUEST,
        "套件 ID 或相对数据路径无效"),
    UNREACHABLE("0100012",
        HttpStatus.BAD_GATEWAY,
        "无法连接 SSH，请检查网络、地址和端口"),
    AUTH("0100013", HttpStatus.BAD_GATEWAY, "SSH 认证失败，请核对账号和凭证"),
    FORBIDDEN("0100014",
        HttpStatus.BAD_GATEWAY,
        "SSH 账号无法读取设备信息或套件清单，请检查读取权限"),
    SNAPSHOT("0100015",
        HttpStatus.BAD_GATEWAY,
        "设备返回的数据不完整或格式无效，请确认目标为 DSM"),
    NO_CREDENTIAL("0100016", HttpStatus.CONFLICT, "请先保存设备凭证"),
    AGENT_BOUND("0100017",
        HttpStatus.CONFLICT,
        "设备已完成 Agent 配对，更换前请先解绑"),
    AGENT_AUTH("0100018", HttpStatus.UNAUTHORIZED, "Agent 凭证无效或已失效"),
    AGENT_REPORT("0100019",
        HttpStatus.BAD_REQUEST,
        "Agent 上报的能力、时间或清单不符合要求"),
    AGENT_STALE("0100020",
        HttpStatus.CONFLICT,
        "没有更新且有效的 Agent 快照，请等待下一次上报"),
    AGENT_IDENTITY("0100021",
        HttpStatus.CONFLICT,
        "Agent 上报的机型与已登记设备不一致"),
    NO_SNAPSHOT("0100022",
        HttpStatus.CONFLICT,
        "请先同步设备机型、架构和 DSM 版本");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
