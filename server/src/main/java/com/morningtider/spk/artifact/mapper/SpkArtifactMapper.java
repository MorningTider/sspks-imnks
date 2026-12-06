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
     * 一次查询管理列表所需的安装包来源。
     *
     * @return 去重后的安装包与来源类型
     */
    List<Source> sources(@Param("ids") List<String> ids);

    /** 查询审批队列或全部安装包的记录数。 */
    long countAdmin(@Param("queue") String queue,
        @Param("privateIds") List<String> privateIds,
        @Param("packageId") String packageId);

    /** 查询后台当前页。 */
    List<SpkArtifactDo> pageAdmin(@Param("queue") String queue,
        @Param("privateIds") List<String> privateIds,
        @Param("packageId") String packageId,
        @Param("offset") long offset,
        @Param("limit") int limit);

    record Source(String artifactId, String kind) {}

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
