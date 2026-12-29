package com.morningtider.spk.signing.exception;

import com.morningtider.spk.common.component.ServiceCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 不将底层密钥、临时位置或工具输出带入业务消息。
 */
@Getter
@AllArgsConstructor
public enum SigningErrorCode implements ServiceCode {
    REQUIRED("0200001",
        HttpStatus.CONFLICT,
        "安装包缺少 SSPKS 签名，请先核对摘要并补签"),
    INVALID("0200002",
        HttpStatus.CONFLICT,
        "签名、证书或安装包与签发清单不一致"),
    REVOKED("0200003", HttpStatus.CONFLICT, "签发证书已撤销，安装包已阻断"),
    KEY("0200004", HttpStatus.CONFLICT, "签名主密钥未配置或无法解密当前私钥"),
    ISSUER("0200005",
        HttpStatus.CONFLICT,
        "缺少有效签发证书，请初始化或轮换证书"),
    KEYTOOL("0200006",
        HttpStatus.CONFLICT,
        "生成签发证书失败，请检查 JDK keytool 和本机临时目录"),
    CHANGED("0200007",
        HttpStatus.CONFLICT,
        "签发状态、目标证书或文件摘要发生变化，请刷新后复核"),
    CONFIRM("0200008",
        HttpStatus.BAD_REQUEST,
        "请明确确认操作，撤销时需填写不超过 200 个字符的原因"),
    MISSING("0200009", HttpStatus.NOT_FOUND, "未找到指定证书或制品"),
    PAGE("0200010", HttpStatus.BAD_REQUEST, "请检查签名状态筛选和分页范围"),
    KEY_STORAGE("0200011",
        HttpStatus.CONFLICT,
        "无法安全保存主密钥，请检查数据库所在目录、文件权限和磁盘空间，刷新后再试"),
    BACKUP("0200012",
        HttpStatus.BAD_REQUEST,
        "请确认已单独备份主密钥并核对历史包");

    private final String code;
    private final HttpStatus status;
    private final String message;
}
