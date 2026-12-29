package com.morningtider.spk.signing.vo;

/**
 * 每次策略变更和签发均单独确认。所有接口均不接收私钥。
 */
public final class SigningVo {

    private SigningVo() {}

    /** 只请求服务端自行生成，不接受调用方传入的密钥或路径。 */
    public record Generate(boolean confirmed) {}

    /** 首次开启后，历史包必须补签才能供源。 */
    public record Initialize(boolean confirmed,
        boolean backupConfirmed,
        String reviewId) {}

    /** 管理员核对操作的证书标识。 */
    public record Change(String certificateId,
        boolean confirmed,
        String reason) {}

    /** 管理员核对制品完整摘要和活动证书标识。 */
    public record Issue(String certificateId,
        String sha256,
        boolean confirmed) {}
}
