package com.morningtider.spk.source.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.source.entity.ExternalImportDo;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 第三方套件来源追踪记录的持久化接口。
 */
@Mapper
public interface ExternalImportMapper extends BaseMapper<ExternalImportDo> {
    /**
     * 查询指定安装包的最近来源记录。
     *
     * @param artifactId 安装包标识
     * @return 最多 100 条来源记录
     */
    List<ExternalImportDo> listByArtifact(@Param("artifactId") String artifactId);
}
