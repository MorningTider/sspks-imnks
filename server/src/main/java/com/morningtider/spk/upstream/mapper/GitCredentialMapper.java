package com.morningtider.spk.upstream.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.morningtider.spk.upstream.entity.GitCredentialDo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 读写 Git 仓库的访问凭证及适用来源。
 */
@Mapper
public interface GitCredentialMapper extends BaseMapper<GitCredentialDo> {
    /** 获取当前策略引用的 GitHub API 凭证标识，匿名模式返回空。 */
    String githubApiBinding();

    /** 是否有项目指定了该 API 凭证。 */
    boolean boundToGithubProject(@Param("id") String id);

    /**
     * 撤销旧任务用于修复重放的 Git 授权，不影响使用新授权创建的任务。
     *
     * @param id 正在变更的凭据标识
     */
    void revokeRepairs(@Param("id") String id);
}
