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
     * 查询已记录的安装包来源。
     *
     * @param id 安装包标识
     * @return 来源类型列表
     */
    List<String> sources(@Param("id") String id);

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
