package com.morningtider.spk.artifact.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.artifact.entity.SpkArtifactDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * SPK 安装包基础持久化接口。
 */
@Mapper
public interface SpkArtifactMapper extends BaseMapper<SpkArtifactDo> {
    /**
     * 按状态和引用检查结果将安装包标记为删除中。
     *
     * @param id 待删除安装包标识
     * @return 成功标记的行数
     */
    int claimDeletion(@Param("id") String id);

    /** 手动删除时阻止操作的状态或引用。 */
    enum DeletionBlocker {
        PUBLISHED,
        STATE,
        CHANNEL,
        SOURCE,
        BUILD,
        ACCEPTANCE,
        WORKFLOW,
    }

    /**
     * 删除未获准时读取具体原因，使用与标记删除相同的判断条件。
     *
     * @param id 安装包标识
     * @return 首个阻止原因，版本已变化时可为空
     */
    DeletionBlocker deletionBlocker(@Param("id") String id);

    /**
     * 查询同一套件、架构已删除的最高发布版本。
     *
     * @param artifact 待删除的安装包
     * @return 历史最高数字版本，尚未记录时为空
     */
    String deletedPublicationVersion(SpkArtifactDo artifact);

    /**
     * 为自动发布保留版本比较依据，不保留已删除的安装包标识或文件。
     *
     * @param artifact 同一套件、架构中已删除的最高发布版本
     */
    void rememberPublicationVersion(SpkArtifactDo artifact);

    /**
     * 清除最后一个可用版本移除后的套件清理策略，避免将来同标识的新包继承开关。
     *
     * @param packageId 套件标识
     */
    void clearUnusedRetention(@Param("packageId") String packageId);

    /**
     * 读取进入清理状态时的来源，区分归档草稿和已发布版本。
     *
     * @param id 安装包标识
     * @return 清理前的状态，缺少清理记录时为空
     */
    String purgeOrigin(@Param("id") String id);

    /** 清除已完成构建与已删除安装包的关联。 */
    void unlinkBuilds(@Param("id") String id);

    /** 清除运行快照中已删除版本的入口。 */
    void unlinkRuns(@Param("id") String id);

    /** 清除归档于节点快照的安装包引用。 */
    void unlinkRunNodes(@Param("id") String id);

    /** 删除该版本的下载统计。 */
    void deleteDownloads(@Param("id") String id);

    /** 删除该版本的上游导入关联。 */
    void deleteUpstreamImports(@Param("id") String id);

    /** 删除该版本的第三方导入关联。 */
    void deleteExternalImports(@Param("id") String id);

    /** 清除第三方源发布规则已处理版本的标记。 */
    void clearExternalReleaseArtifact(@Param("id") String id);

    /** 删除该版本的实机验证记录。 */
    void deleteRuntimeChecks(@Param("id") String id);

    /** 删除该版本的审批或归档记录。 */
    void deletePublicationEvents(@Param("id") String id);
    /**
     * 一次查询管理列表所需的安装包来源。
     *
     * @param ids 当前页面的制品标识，查询全部时为空值
     * @return 各安装包的首次来源，缺少首次记录时附带历史关联
     */
    List<Source> sources(@Param("ids") List<String> ids);

    /**
     * 查询当前有可用记录的套件标识。
     *
     * @return 去重并按名称排列的标识
     */
    List<String> packageIds();

    /** 包含已下架或暂停发布的套件，不允许外部来源替代。 */
    List<String> reservedPackageIds();

    /** 查询符合审批、关键词、版本状态和上传条件的记录数。 */
    long countAdmin(@Param("queue") String queue,
        @Param("privateIds") List<String> privateIds,
        @Param("packageId") String packageId,
        @Param("keyword") String keyword,
        @Param("state") String state,
        @Param("manual") boolean manual,
        @Param("grouped") boolean grouped);

    /** 查询过滤后的安装包、版本或分组列表的一页。 */
    List<SpkArtifactDo> pageAdmin(@Param("queue") String queue,
        @Param("privateIds") List<String> privateIds,
        @Param("packageId") String packageId,
        @Param("keyword") String keyword,
        @Param("state") String state,
        @Param("manual") boolean manual,
        @Param("grouped") boolean grouped,
        @Param("offset") long offset,
        @Param("limit") int limit);

    /** 读取当前页套件的匹配版本数。 */
    List<VersionCount> versionCounts(@Param("queue") String queue,
        @Param("privateIds") List<String> privateIds,
        @Param("packageId") String packageId,
        @Param("keyword") String keyword,
        @Param("state") String state,
        @Param("manual") boolean manual,
        @Param("ids") List<String> ids);

    record VersionCount(String packageId, long versionCount) {}

    record Source(String artifactId,
        String kind,
        boolean manualUpload,
        String taskId,
        String commitSha) {}

    /**
     * 查询该套件公开发布过的历史版本，包含已撤下版本。
     *
     * @param packageId 套件标识
     * @param exceptArtifact 恢复原安装包时排除该记录，可空
     * @return 公开发布版本号
     */
    List<String> publicationVersions(@Param("package") String packageId,
        @Param("exceptArtifact") String exceptArtifact);

    /** 查询历史公开版本及其架构，用于核对同版本的不同产物。 */
    List<PublishedVariant> publicationVariants(@Param("package") String packageId,
        @Param("exceptArtifact") String exceptArtifact);

    /**
     * 与隔离验收按相同顺序读取当前可以下载的基线版本。
     *
     * @param packageId 套件标识
     * @return 仍在架的版本和架构
     */
    List<PublishedVariant> activeVariants(@Param("package") String packageId);

    record PublishedVariant(String version, String arch) {}

    int automaticPublicationHold(@Param("package") String packageId);

    void holdAutomaticPublication(@Param("package") String packageId,
        @Param("actor") String actor,
        @Param("heldAt") String heldAt);

    int clearAutomaticPublicationHold(@Param("package") String packageId);

    /**
     * 记录管理员手动上传的来源。
     *
     * @param id 安装包标识
     */
    void recordManualUpload(@Param("id") String id);

    /**
     * 查询超期且未被引用的草稿。
     *
     * @param before 最晚创建时间
     * @return 按创建时间从早到晚排列的候选记录
     */
    List<SpkArtifactDo> retentionCandidates(@Param("before") String before);

    /**
     * 归档仍符合草稿保留条件的记录。
     *
     * @param id 草稿标识
     * @param before 最晚创建时间
     * @return 更新的记录数
     */
    // prettier-ignore
    int archiveCandidate(@Param("id") String id
            , @Param("before") String before);

    /**
     * 判断归档操作是否仍在恢复期。
     *
     * @param id 安装包标识
     * @param cutoff 恢复期起点
     * @return 符合条件的记录数
     */
    // prettier-ignore
    int recoverable(@Param("id") String id
            , @Param("cutoff") String cutoff);

    /**
     * 领取已超过恢复期且无引用的归档清理。
     *
     * @param id 安装包标识
     * @param cutoff 恢复期起点
     * @return 更新的记录数
     */
    // prettier-ignore
    int claimPurge(@Param("id") String id
            , @Param("cutoff") String cutoff);
}
