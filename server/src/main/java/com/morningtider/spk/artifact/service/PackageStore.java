package com.morningtider.spk.artifact.service;

import com.morningtider.spk.artifact.dto.PreparedSpk;
import com.morningtider.spk.artifact.dto.PublicationTargetDto;
import com.morningtider.spk.artifact.dto.SpkArtifactDto;
import com.morningtider.spk.artifact.dto.SpkArtifactPageDto;
import com.morningtider.spk.artifact.dto.SpkCompatibilityDto;
import com.morningtider.spk.artifact.dto.SpkDsmPresentationDto;
import com.morningtider.spk.artifact.dto.SpkFileVerification;
import com.morningtider.spk.artifact.dto.SpkOriginInput;
import com.morningtider.spk.artifact.dto.SpkPublicationEventDto;
import com.morningtider.spk.common.component.ServiceException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.springframework.web.multipart.MultipartFile;

/**
 * 安装包存储与发布服务。
 */
public interface PackageStore {
    /**
     * 查询安装包，可限制为公开发布的记录。
     *
     * @param publishedOnly 是否仅查询已发布的安装包
     * @return 按创建时间降序排列的安装包
     */
    List<SpkArtifactDto> list(boolean publishedOnly);

    /** 查询一个套件的全部公开版本。 */
    List<SpkArtifactDto> publishedVersions(String packageId);

    /**
     * 查询含维护者、描述和来源的管理端列表。
     *
     * @return 安装包列表
     */
    List<SpkArtifactDto> listForAdmin();

    /**
     * 提供套件 ID 输入框的联想候选。
     *
     * @return 已入库且有可用版本的套件标识
     */
    List<String> packageIds();

    /** 返回本地管理及禁止公开的套件 ID，防止第三方目录覆盖或重新上架。 */
    Set<String> reservedPackageIds();

    /** 分页查询后台列表或审批队列。 */
    SpkArtifactPageDto pageForAdmin(int page,
        int pageSize,
        String queue,
        boolean grouped,
        String packageId,
        String keyword,
        String state,
        boolean manual);

    /** 查询安装包详情，供后台直接打开构建产物。 */
    SpkArtifactDto adminArtifact(String id);

    /** 查询指定套件的历史安装包。 */
    List<SpkArtifactDto> versionsForAdmin(String packageId);

    /**
     * 校验并暂存上传的安装包。
     *
     * @param file 上传的 SPK 文件
     * @return 新建的草稿或内容相同的已有记录
     * @throws Exception 无法保存安装包或计算摘要时抛出
     * @throws ServiceException 安装包格式无效或同版本同架构的内容冲突时抛出
     */
    default SpkArtifactDto upload(MultipartFile file) throws Exception {
        return upload(file, null);
    }

    /**
     * 记录实际上传人与安装包首次来源。
     *
     * @param file 上传的安装包
     * @param actor 认证账号
     * @return 入库制品
     * @throws Exception 上传失败
     */
    SpkArtifactDto upload(MultipartFile file, String actor) throws Exception;

    /**
     * 在事务外暂存并检查 Worker 回传的 SPK。
     *
     * @param file Worker 上传件
     * @param expectedVersion 任务锁定版本，可为空
     * @return 须由调用方关闭的暂存包
     * @throws Exception 暂存或校验失败时抛出
     */
    PreparedSpk prepare(MultipartFile file,
        String expectedVersion) throws Exception;

    /**
     * 在当前事务中入库已校验的暂存包。
     *
     * @param origin 服务端入库来源
     * @param prepared 已校验的暂存包
     * @return 已保存或内容相同的现有产物
     */
    SpkArtifactDto storePrepared(PreparedSpk prepared, SpkOriginInput origin);

    /**
     * 将已暂存的 SPK 文件写入草稿仓库。
     *
     * @param origin 服务端入库来源
     * @param file 由平台创建的暂存文件
     * @param expectedSha256 声明的 SHA-256 摘要
     * @return 已创建或已存在的安装包记录
     * @throws Exception 暂存、验证或写入失败时抛出
     */
    SpkArtifactDto importFile(Path file,
        String expectedSha256,
        SpkOriginInput origin) throws Exception;

    /**
     * 按标识查询安装包，可限制为公开发布的记录。
     *
     * @param id 安装包记录标识
     * @param published 是否要求记录已发布
     * @return 匹配的安装包记录
     * @throws ServiceException 记录不存在或未满足发布要求时抛出
     */
    SpkArtifactDto find(String id, boolean published);

    /**
     * 查询超过保留期且未被发布历史、构建任务或来源记录引用的草稿。
     *
     * @param minimumAgeDays 草稿保留天数
     * @return 最早的候选草稿，最多 100 条
     */
    List<SpkArtifactDto> retentionCandidates(int minimumAgeDays);

    /**
     * 归档符合保留条件的草稿，保留记录与文件。
     *
     * @param id 草稿标识
     * @param minimumAgeDays 草稿保留天数
     * @param actor 执行操作的管理员账号
     */
    // prettier-ignore
    void archiveCandidate(String id
            , int minimumAgeDays
            , String actor);

    /**
     * 清理已过恢复期的归档文件，或在复查通过后完成已领取的公开版本清理。
     *
     * @param id 安装包标识
     * @param actor 清理操作人
     * @param publishedPurgeAllowed 删除公开版本前复查文件、引用和策略
     */
    void purge(String id,
        String actor,
        Predicate<SpkArtifactDto> publishedPurgeAllowed);

    /**
     * 删除未被使用的未发布、已下架或已撤回版本及其存储文件。
     *
     * @param id 安装包标识
     */
    void deleteUnpublished(String id);

    /**
     * 更新安装包发布状态。
     *
     * @param id 安装包记录标识
     * @param state 目标状态，例如 PUBLISHED 或 WITHDRAWN
     * @param actor 执行操作的管理员账号
     * @throws ServiceException 记录不存在或状态已被其他请求修改时抛出
     */
    void state(String id, String state, String actor);

    /**
     * 手动发布 noarch 套件，并按所选设备的机型和固件检查依赖。
     *
     * @param id 安装包标识
     * @param target 当前设备清单中的目标
     * @param actor 执行操作的管理员
     */
    void publishForTarget(String id, PublicationTargetDto target, String actor);

    /**
     * 依据当前运行审批草稿，受实机验收约束的制品须重新验证本次运行的证据。
     *
     * @param id 制品标识
     * @param actor 审批操作者
     * @param runId 当前流水线运行
     */
    void approveFromWorkflow(String id, String actor, String runId);

    /**
     * 事务内复核预先检查过的制品并按流水线审批。
     *
     * @param verification 本次放行的校验快照
     * @param actor 审批操作者
     * @param runId 当前流水线运行
     */
    void approveFromWorkflow(SpkFileVerification verification,
        String actor,
        String runId);

    /**
     * 仅在同一摘要的最新实机记录通过后自动发布。
     *
     * @param id 安装包标识
     * @param firmware 必须通过的 DS920+ DSM 构建号
     * @param actor 记录到发布历史的执行方
     * @param stillAllowed 提交事务内复查调用方的自动发布策略
     * @return 本次是否发布了安装包
     */
    boolean publishVerified(String id,
        String firmware,
        String actor,
        BooleanSupplier stillAllowed);

    /** 有设备绑定时，仅使用该设备的实机验收与依赖结果。 */
    boolean publishVerified(String id,
        String firmware,
        PublicationTargetDto target,
        String actor,
        BooleanSupplier stillAllowed);

    /**
     * 判断版本是否严格高于该套件公开发布过的可比较版本。
     *
     * @param packageId 套件标识
     * @param version 拟自动发布的 SPK 版本号
     * @return 是否允许推进公开发布版本
     */
    boolean advancesPublishedVersion(String packageId, String version);

    /** 读取并校验 SPK，返回发布提交时用于复查的文件快照。 */
    SpkFileVerification verifyFile(String id);

    /**
     * 放行前核验目标文件和适用的升级基线，调用方应在开启批量写事务前完成。
     *
     * @param id 制品标识
     * @return 可用于审批或发布的快照
     */
    SpkFileVerification verifyForRelease(String id);

    /**
     * 供独立签名管理使用。复核当前文件状态、摘要与大小，不据此交付或发布。
     *
     * @param id 制品标识
     * @return 签发或诊断前的文件快照
     */
    SpkFileVerification verifyUnsignedFile(String id);

    /** 在发布事务中复查已验证的文件并更新发布状态。 */
    void publish(SpkFileVerification verification, String actor);

    /**
     * 从流水线发布已审批套件，事务内检查暂停标记和历史发布版本。
     *
     * @param verification 同一安装包的校验快照
     * @param actor 发布操作者
     * @return 套件已发布时返回真
     */
    default boolean publishReviewed(SpkFileVerification verification,
        String actor) {
        return publishReviewed(verification, actor, null);
    }

    /**
     * 在发布事务中校验实机验收约束与制品文件。
     *
     * @param verification 当前文件快照
     * @param actor 发布操作者
     * @param runId 当前流水线运行
     * @return 套件已发布时返回真
     */
    boolean publishReviewed(SpkFileVerification verification,
        String actor,
        String runId);

    /** 查询套件是否因供源回退而暂停自动发布。 */
    boolean automaticPublicationPaused(String packageId);

    /** 在供源回退事务内暂停该套件的自动发布。 */
    void pauseAutomaticPublication(String packageId, String actor);

    /** 管理员复核后恢复原自动发布策略。 */
    void resumeAutomaticPublication(String packageId);

    /**
     * 获取已发布安装包的文件路径。
     *
     * @param id 已发布安装包的记录标识
     * @return 安装包的存储路径
     * @throws ServiceException 记录不存在或尚未发布时抛出
     */
    Path file(String id);

    /**
     * 仅供 DSM 索引器查询。复核公开状态和当前证书，内容校验由索引器完成。
     * 下载必须使用 file 接口，以便在交付前重新核对文件。
     *
     * @param id 已发布安装包标识
     * @return 索引读取路径
     */
    Path catalogFile(String id);

    /**
     * 校验并返回可供管理员进行实机测试的文件路径。
     *
     * @param id 安装包记录标识
     * @return 已核对 SHA-256 的 SPK 路径
     */
    Path verificationFile(String id);

    /**
     * 读取安装包在 INFO 中声明的兼容范围及说明，包括尚未发布的包。
     *
     * @param id 安装包记录标识
     * @return 套件兼容信息
     */
    SpkCompatibilityDto compatibility(String id);

    /**
     * 校验当前安装包摘要并读取 DSM 套件中心的显示和运行声明。
     *
     * @param id 安装包记录标识
     * @return 已校验产物中的声明
     */
    SpkDsmPresentationDto dsmPresentation(String id);

    /**
     * 设置安装包所属套件的分类。
     *
     * @param id 安装包记录标识
     * @param category 分类名称，空字符串清除分类
     */
    void categorize(String id, String category);

    /**
     * 查询一次安装包发布与撤回的状态变更历史。
     *
     * @param id 安装包记录标识
     * @return 按时间排序的状态变更历史
     */
    List<SpkPublicationEventDto> publicationHistory(String id);
}
