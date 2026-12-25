package com.morningtider.spk.channel.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 私有渠道和分批发布业务错误。
 */
@Getter
@AllArgsConstructor
public enum ChannelErrorCode implements ServiceCode {
    INVALID("0140001",
        HttpStatus.BAD_REQUEST,
        "请选择有效的设备、分组、套件和渠道操作"),
    STALE("0140002",
        HttpStatus.CONFLICT,
        "订阅、目标设备或制品已变化，请重新预览"),
    BLOCKED("0140003",
        HttpStatus.CONFLICT,
        "存在无法应用的设备或制品，请处理预览中的问题"),
    DENIED("0140004", HttpStatus.NOT_FOUND, "订阅或安装包不可用"),
    NOT_READY("0140005", HttpStatus.CONFLICT, "请先配置套件源地址"),
    INELIGIBLE("0140006",
        HttpStatus.CONFLICT,
        "开发和测试须选择已审批或已发布的制品，稳定渠道须选择已发布的制品"),
    MISMATCH("0140007",
        HttpStatus.CONFLICT,
        "制品与目标套件或已记录的原始摘要不一致"),
    INCOMPATIBLE("0140008",
        HttpStatus.CONFLICT,
        "制品与设备机型、架构或 DSM 版本不兼容"),
    OFFLINE("0140009",
        HttpStatus.CONFLICT,
        "请先启用设备并成功同步 DSM 机型、架构和版本"),
    PRIVATE("0140010", HttpStatus.CONFLICT, "受保护的套件不能通过渠道订阅分发"),
    GUARD("0140012",
        HttpStatus.BAD_REQUEST,
        "灰度异常阈值应在 1 和本批设备数之间，最多 512 台"),
    CERTIFICATE("0140013",
        HttpStatus.BAD_REQUEST,
        "绑定需使用 HTTPS 订阅入口及单台设备独有的 TLS 客户端证书指纹"),
    UNSERIALIZABLE("0140011",
        HttpStatus.INTERNAL_SERVER_ERROR,
        "无法生成发布预览");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
