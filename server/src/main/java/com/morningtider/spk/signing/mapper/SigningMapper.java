package com.morningtider.spk.signing.mapper;

import com.morningtider.spk.signing.entity.SigningCertificateDo;
import com.morningtider.spk.signing.entity.SigningItemDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 存取证书的公共信息和按制品绑定的签名。
 */
@Mapper
public interface SigningMapper {
    /**
     * 已创建策略或证书时均强制签名。
     *
     * @return 是否强制签名
     */
    boolean enabled();

    /**
     * 初始化只写一次。
     *
     * @param now 操作时间戳
     * @return 写入行数
     */
    int initialize(@Param("now") long now);

    /**
     * 获取当前证书。
     *
     * @return 活动证书或空
     */
    SigningCertificateDo active();

    /**
     * 读取指定证书公共信息。
     *
     * @param id 制品或证书标识
     * @return 指定的证书或空
     */
    SigningCertificateDo certificate(@Param("id") String id);

    /**
     * 列出历史证书。
     *
     * @return 按签发时间倒序排列的证书
     */
    List<SigningCertificateDo> certificates();

    /**
     * 仅读取活动私钥的密文。
     *
     * @param id 制品或证书标识
     * @return 活动证书的私钥密文或空
     */
    SigningCertificateDo.Sealed ciphertext(@Param("id") String id);

    /**
     * 提取 SQLite 二进制内容。
     *
     * @param id 制品或证书标识
     * @return 密文字节或空
     */
    default byte[] sealed(String id) {
        SigningCertificateDo.Sealed value = ciphertext(id);
        return value == null ? null : value.bytes();
    }

    /**
     * 新的活动证书和加密材料。
     *
     * @param certificate 新证书公共信息
     * @param sealed 加密后的私钥
     * @return 写入行数
     */
    int insertCertificate(@Param("c") SigningCertificateDo certificate,
        @Param("sealed") byte[] sealed);

    /**
     * 退役时删除私钥密文。
     *
     * @param id 制品或证书标识
     * @param now 操作时间戳
     * @return 更新行数
     */
    int retire(@Param("id") String id, @Param("now") long now);

    /**
     * 仅能撤销已退役的证书。
     *
     * @param id 制品或证书标识
     * @param now 操作时间戳
     * @param actor 操作管理员
     * @param reason 撤销原因
     * @return 更新行数
     */
    int revoke(@Param("id") String id,
        @Param("now") long now,
        @Param("actor") String actor,
        @Param("reason") String reason);

    /**
     * 获取制品和当前签名。
     *
     * @param id 制品或证书标识
     * @return 单个制品及最新签名
     */
    SigningItemDo item(@Param("id") String id);

    /**
     * 读取可管理制品。
     *
     * @return 制品及最新签名列表
     */
    List<SigningItemDo> items();

    /**
     * 按完整套件标识读取可管理的各架构制品。
     *
     * @param packageId 完整套件标识
     * @return 制品及最新签名列表
     */
    List<SigningItemDo> packageItems(@Param("packageId") String packageId);

    /**
     * 在活动证书及制品均未变化时写入新签名。
     *
     * @param item 制品与待签清单字段
     * @param signature 独立签名的 Base64 编码
     * @return 写入行数
     */
    int issue(@Param("item") SigningItemDo item,
        @Param("signature") String signature);
}
