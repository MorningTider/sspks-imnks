package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 上游项目配置的持久化接口。
 */
@Mapper
public interface UpstreamProjectMapper extends BaseMapper<UpstreamProjectDo> {
    String releaseAssetSuffix(@Param("project") String project);

    void saveReleaseAssetSuffix(@Param("project") String project,
        @Param("suffix") String suffix);

    Boolean includePrereleases(@Param("project") String project);

    void savePrereleasePolicy(@Param("project") String project,
        @Param("enabled") boolean enabled);

    String deploymentPolicy(@Param("project") String project);

    void saveDeploymentPolicy(@Param("project") String project,
        @Param("policy") String policy);
}
