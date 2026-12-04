package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamProjectDo;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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

    @Select("""
        SELECT COALESCE((SELECT policy FROM upstream_deployment_policies WHERE project_id = #{project}),
            'NATIVE_PREFERRED')
        """)
    String deploymentPolicy(@Param("project") String project);

    @Insert("""
        INSERT INTO upstream_deployment_policies (project_id, policy) VALUES (#{project}, #{policy})
        ON CONFLICT (project_id) DO UPDATE SET policy = excluded.policy
        """)
    void saveDeploymentPolicy(@Param("project") String project,
        @Param("policy") String policy);
}
