package com.morningtider.spk.signing.service;

import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.common.vo.ListPage;
import com.morningtider.spk.signing.dto.SigningDto.Artifact;
import com.morningtider.spk.signing.dto.SigningDto.CertificateFile;
import com.morningtider.spk.signing.dto.SigningDto.Detached;
import com.morningtider.spk.signing.dto.SigningDto.Overview;
import com.morningtider.spk.signing.dto.SigningDto.PackageSummary;
import com.morningtider.spk.signing.dto.SigningDto.Page;

/**
 * SSPKS 独立签发与信任策略。只签名清单，不修改原 SPK 字节。
 */
public interface SpkSigningService {
    /**
     * 首次启用后始终要求签名，密钥缺失或所有证书失效也不降级。
     *
     * @return 是否已开启强制签名
     */
    boolean enabled();

    /**
     * 仅供已校验文件的入库事务调用。
     *
     * @param artifact 入库制品
     */
    void signOnIngest(SpkArtifactDto artifact);

    /**
     * 按数据库中的不可变字段复核签名。
     *
     * @param artifact 入库制品
     */
    void requireValid(SpkArtifactDto artifact);

    /**
     * 额外核对本次读取文件的摘要和大小。
     *
     * @param file 复核过摘要的文件快照
     */
    void requireValid(SpkFileVerification file);

    /**
     * 用于过滤无效签名，文件下载时仍须校验真实文件。
     *
     * @param artifact 入库制品
     * @return 当前签名策略是否接受该制品
     */
    boolean available(SpkArtifactDto artifact);

    /**
     * 证书和当前可管理包的签名状态。
     *
     * @return 证书历史与制品统计
     */
    Overview overview();

    /**
     * 管理员确认后生成主密钥，不创建证书或切换供源策略。
     *
     * @param actor 操作管理员
     * @param confirmed 管理员已明确确认
     * @return 最新签名状态
     */
    Overview generateMasterKey(String actor, boolean confirmed);

    /**
     * 首次启用并生成自签证书。
     *
     * @param actor 操作管理员
     * @param confirmed 管理员已明确确认
     * @param backupConfirmed 已单独备份主密钥
     * @param reviewId 管理员核对过的预检标识
     * @return 初始化后的签名状态
     */
    Overview initialize(String actor,
        boolean confirmed,
        boolean backupConfirmed,
        String reviewId);

    /**
     * 保留旧证书，移除已退役私钥，签发新证书。
     *
     * @param actor 操作管理员
     * @param certificateId 已核对的证书标识
     * @param confirmed 管理员已明确确认
     * @return 轮换后的签名状态
     */
    Overview rotate(String actor, String certificateId, boolean confirmed);

    /**
     * 撤销退役证书，已撤销的签名不可用。
     *
     * @param actor 操作管理员
     * @param certificateId 已核对的证书标识
     * @param reason 撤销原因
     * @param confirmed 管理员已明确确认
     * @return 撤销后的签名状态
     */
    Overview revoke(String actor,
        String certificateId,
        String reason,
        boolean confirmed);

    /**
     * 导出 X.509 证书、公钥和指纹。
     *
     * @param id 制品或证书标识
     * @return 公开证书及指纹
     */
    CertificateFile certificate(String id);

    /**
     * 按签名状态筛选，再按套件标识分组分页。
     *
     * @param status 签名状态筛选条件
     * @param page 页码，从一开始
     * @param size 每页套件数
     * @return 最近入库优先的套件签名摘要
     */
    ListPage<PackageSummary> packages(String status, int page, int size);

    /**
     * 读取单个套件各版本及架构的签名记录，不读取 SPK 文件。
     *
     * @param packageId 完整套件标识
     * @param status 签名状态筛选条件
     * @param page 页码，从一开始
     * @param size 每页制品数
     * @return 按版本从新到旧排列的制品签名记录
     */
    ListPage<Artifact> versions(String packageId,
        String status,
        int page,
        int size);

    /**
     * 按管理范围内当前签名筛选制品。
     *
     * @param status 签名状态筛选条件
     * @param page 页码，从一开始
     * @param size 每页条数
     * @return 制品签名分页
     */
    Page artifacts(String status, int page, int size);

    /**
     * 只检查元数据签名。
     *
     * @param id 制品或证书标识
     * @return 签名状态与可用操作
     */
    Artifact inspect(String id);

    /**
     * 在响应中标明文件核验不通过。
     *
     * @param id 制品或证书标识
     * @return 文件不一致的核验结果
     */
    Artifact mismatch(String id);

    /**
     * 校验文件及其与证书绑定的签名。
     *
     * @param file 复核过摘要的文件快照
     * @return 文件与签名核验结果
     */
    Artifact verify(SpkFileVerification file);

    /**
     * 导出已验证的独立签名清单及其公开证书。
     *
     * @param file 复核过摘要的文件快照
     * @return 独立签名证明
     */
    Detached manifest(SpkFileVerification file);

    /**
     * 经管理员确认文件摘要和目标证书后签发。
     *
     * @param file 复核过摘要的文件快照
     * @param actor 操作管理员
     * @param certificateId 已核对的证书标识
     * @param sha256 独立核对过的完整摘要
     * @param confirmed 管理员已明确确认
     * @return 签发后的核验结果
     */
    Artifact sign(SpkFileVerification file,
        String actor,
        String certificateId,
        String sha256,
        boolean confirmed);
}
