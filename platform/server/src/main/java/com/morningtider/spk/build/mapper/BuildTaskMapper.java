package com.morningtider.spk.build.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.build.entity.BuildTaskDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写构建任务。
 */
@Mapper
public interface BuildTaskMapper extends BaseMapper<BuildTaskDo> {
    /**
     * 查询产出指定安装包的成功任务。
     *
     * @param artifactId 安装包标识
     * @return 最近 50 条成功构建记录
     */
    List<BuildTaskDo> findByArtifact(@Param("artifactId") String artifactId);

    /**
     * 保存成功任务实际执行的配方摘要。
     *
     * @param id 任务标识
     * @param recipeSha256 配方 SHA-256
     */
    // prettier-ignore
    void saveRecipeDigest(@Param("id") String id
            , @Param("recipeSha256") String recipeSha256);
}
