package com.morningtider.spk.upstream.controller;

import com.morningtider.spk.common.util.ResultUtils;
import com.morningtider.spk.common.vo.Result;
import com.morningtider.spk.upstream.dto.GitCredentialDto;
import com.morningtider.spk.upstream.service.GitCredentialService;
import com.morningtider.spk.upstream.service.UpstreamVersionService;
import com.morningtider.spk.upstream.vo.GitCredentialRequest;
import com.morningtider.spk.upstream.vo.GitCredentialVo;
import com.morningtider.spk.upstream.vo.GithubApiProbeVo;
import jakarta.annotation.Resource;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员维护 Git 仓库凭证的接口。
 */
@RestController
@RequestMapping("/api/admin/upstream/git-credentials")
public class GitCredentialController {

    @Resource
    private GitCredentialService credentials;

    @Resource
    private UpstreamVersionService versions;

    /**
     * 测试已启用的 GitHub API 凭证，不改变项目配置和调度。
     *
     * @param id 凭证标识
     * @return 用户名匹配结果和本次查询返回的请求额度
     */
    @PostMapping("/{id}/probe")
    public Result<GithubApiProbeVo> probe(@PathVariable String id) {
        return ResultUtils.success(GithubApiProbeVo.from(versions.probeGithubApi(id)));
    }

    /**
     * 查询凭证列表。
     *
     * @return 凭证元数据
     */
    @GetMapping
    public Result<List<GitCredentialVo>> list() {
        return ResultUtils.success(credentials.list().stream().map(GitCredentialVo::from).toList());
    }

    /**
     * 新建凭证。
     *
     * @param request 凭证及秘密
     * @return 保存后的元数据
     */
    @PostMapping
    public Result<GitCredentialVo> create(@RequestBody GitCredentialRequest request) {
        return save(null, request);
    }

    /**
     * 更新凭证或切换启用状态。
     *
     * @param id 凭证标识
     * @param request 新配置
     * @return 保存后的元数据
     */
    @PutMapping("/{id}")
    public Result<GitCredentialVo> update(@PathVariable String id,
        @RequestBody GitCredentialRequest request) {
        return save(id, request);
    }

    private Result<GitCredentialVo> save(String id,
        GitCredentialRequest request) {
        GitCredentialDto draft = new GitCredentialDto(id,
            request.name(),
            request.origin(),
            request.username(),
            request.enabled());
        return ResultUtils.success(GitCredentialVo.from(credentials.save(id, draft, request.secret())));
    }
}
