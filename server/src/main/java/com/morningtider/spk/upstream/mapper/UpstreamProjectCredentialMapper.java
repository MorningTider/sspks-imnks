package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.UpstreamProjectCredentialDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写上游项目绑定的 Git 凭证。
 */
@Mapper
public interface UpstreamProjectCredentialMapper
    extends BaseMapper<UpstreamProjectCredentialDo>
{
    /** 只读 API 凭证，空值表示继承平台设置。 */
    String githubCredential(@Param("project") String project);

    /** 设置项目的 GitHub API 凭证，不影响源码拉取凭证。 */
    void bindGithub(@Param("project") String project, @Param("id") String id);

    /** 恢复继承平台设置。 */
    void unbindGithub(@Param("project") String project);
}
