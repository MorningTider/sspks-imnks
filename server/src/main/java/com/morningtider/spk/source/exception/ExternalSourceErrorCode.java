package com.morningtider.spk.source.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 第三方套件源模块的业务错误码。
 */
@Getter
@AllArgsConstructor
public enum ExternalSourceErrorCode implements ServiceCode {
    EXTERNAL_CATALOG_INVALID("0060001",
        HttpStatus.BAD_REQUEST,
        "第三方套件目录格式无效或超出预览限制"),
    EXTERNAL_PACKAGE_MD5_REQUIRED("0060002",
        HttpStatus.BAD_REQUEST,
        "目录条目缺少 MD5 校验值"),
    EXTERNAL_PACKAGE_MISMATCH("0060003",
        HttpStatus.BAD_REQUEST,
        "SPK 内容与目录声明不一致"),
    EXTERNAL_HOST_NOT_ALLOWED("0060004",
        HttpStatus.BAD_REQUEST,
        "套件源主机不在允许范围内"),
    EXTERNAL_CATALOG_UNAVAILABLE("0060005",
        HttpStatus.BAD_GATEWAY,
        "无法读取远程套件目录"),
    EXTERNAL_PACKAGE_UNAVAILABLE("0060006",
        HttpStatus.BAD_GATEWAY,
        "无法从远程来源下载 SPK"),
    EXTERNAL_REDISTRIBUTION_REQUIRED("0060007",
        HttpStatus.BAD_REQUEST,
        "请确认拥有套件再分发权限"),
    EXTERNAL_CONFIG_INVALID("0060008",
        HttpStatus.BAD_REQUEST,
        "套件源名称无效"),
    EXTERNAL_CONFIG_MISSING("0060009",
        HttpStatus.NOT_FOUND,
        "套件源配置不存在"),
    EXTERNAL_TOKEN_INVALID("0060010",
        HttpStatus.BAD_REQUEST,
        "目录 Bearer Token 格式无效"),
    EXTERNAL_TOKEN_KEY_UNAVAILABLE("0060011",
        HttpStatus.SERVICE_UNAVAILABLE,
        "第三方套件源凭证密钥不可用"),
    EXTERNAL_CATALOG_AUTH_REJECTED("0060012",
        HttpStatus.BAD_GATEWAY,
        "第三方目录拒绝访问，请检查目录凭证"),
    EXTERNAL_PACKAGE_AUTH_REJECTED("0060013",
        HttpStatus.BAD_GATEWAY,
        "第三方文件服务拒绝访问"),
    EXTERNAL_CATALOG_CHANGED("0060014",
        HttpStatus.CONFLICT,
        "套件目录已变更，请重新读取后再导入"),
    EXTERNAL_PACKAGE_TOKEN_SCOPE("0060015",
        HttpStatus.BAD_REQUEST,
        "安装包地址与套件源不同源，无法使用目录令牌下载"),
    EXTERNAL_PACKAGE_TOKEN_MISSING("0060016",
        HttpStatus.BAD_REQUEST,
        "请先为套件源保存目录令牌"),
    EXTERNAL_SOURCE_RATE_LIMITED("0060017",
        HttpStatus.TOO_MANY_REQUESTS,
        "第三方套件源请求过于频繁，请稍后重试"),
    EXTERNAL_SYNC_INTERVAL_INVALID("0060018",
        HttpStatus.BAD_REQUEST,
        "发现间隔须为 0 或 5 至 10080 分钟"),
    EXTERNAL_DRAFT_RULE_INVALID("0060019",
        HttpStatus.BAD_REQUEST,
        "自动草稿规则的套件或架构无效"),
    EXTERNAL_DRAFT_VARIANT_CONFLICT("0060020",
        HttpStatus.CONFLICT,
        "源中有相同版本但校验信息不同的安装包，请人工处理"),
    EXTERNAL_DRAFT_FAILED("0060021",
        HttpStatus.BAD_GATEWAY,
        "自动下载草稿失败"),
    EXTERNAL_CATALOG_SNAPSHOT_EXPIRED("0060022",
        HttpStatus.NOT_FOUND,
        "目录快照已过期，请刷新套件");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
