package com.morningtider.spk.upstream.service;

import com.morningtider.spk.upstream.dto.GitCredentialDto;
import com.morningtider.spk.upstream.dto.GitRepositoryAccessDto;
import java.util.List;

/**
 * 管理上游项目可使用的 Git 凭证。
 */
public interface GitCredentialService {
    /** 版本查询专用凭证的授权来源，与 Git 仓库主机分开。 */
    String GITHUB_API = "https://api.github.com";

    /**
     * 查询凭证元数据。
     *
     * @return 可供管理员选择的凭证
     */
    public List<GitCredentialDto> list();

    /**
     * 创建或更新 Git 凭证。
     *
     * @param id 凭证标识，新建时为空
     * @param draft 凭证元数据
     * @param secret 新秘密，更新时为空则保留原值
     * @return 保存后的凭证元数据
     */
    public GitCredentialDto save(String id,
        GitCredentialDto draft,
        String secret);

    /**
     * 验证仓库来源并解密该凭证。
     *
     * @param id 凭证标识
     * @param repository HTTPS 仓库地址
     * @return 供 Git 请求使用的认证信息
     */
    public GitRepositoryAccessDto resolve(String id, String repository);

    /**
     * 仅供平台调用 GitHub 官方 API，禁止通过源码拉取通道解析此类凭证。
     *
     * @param id 凭证标识
     * @return 解密后的 API 认证信息
     */
    GitRepositoryAccessDto resolveGithubApi(String id);
}
