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
     * 查询超期且未被引用的草稿。
     *
     * @param before 最晚创建时间
     * @return 按创建时间从早到晚排列的候选记录
     */
    List<SpkArtifactDo> retentionCandidates(@Param("before") String before);
}
